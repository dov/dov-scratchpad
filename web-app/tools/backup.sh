#!/bin/bash
# Pulls a backup of a Dov Scratchpad server over ssh. Run it on the backup computer, e.g. from cron:
#     30 3 * * *  /path/to/backup.sh frogbox
# Needs: ssh access to the server (key login), rsync, python3. Nothing else is installed on the
# server beyond the snapshot timer that deploy.sh / the installer set up.
#
# It pulls the server's export directory (a consistent database snapshot, the blob files, the
# token) into DEST:
#     DEST/blobs/            every file ever seen; never deleted, so a deleted photo is recoverable
#     DEST/db/items-*.db     dated database snapshots, newest KEEP are kept
#     DEST/token             the access token
#     DEST/last-backup.txt   time of the last successful run
# and then verifies it. Silent on success unless -v; prints to stderr and exits non-zero on failure
# (cron mails that). To restore, see the README.
set -euo pipefail

DEST=${SP_BACKUP_DEST:-$HOME/backup/scratchpad}
KEEP=${SP_BACKUP_KEEP:-30}
MAX_AGE_MIN=${SP_BACKUP_MAX_AGE_MIN:-180}   # fail if the server's snapshot is older than this
REMOTE_EXPORT=${SP_REMOTE_EXPORT:-}         # default: found automatically
VERBOSE=0

usage() {
    cat <<EOF
Usage: $0 [-v] [-d DEST] [-k KEEP] [-r REMOTE_EXPORT_DIR] HOST
  HOST   ssh host of the server (anything 'ssh HOST' accepts)
  -d     backup directory         (default $DEST)
  -k     database snapshots kept  (default $KEEP)
  -r     export directory on the server (default: ~/scratchpad-data/export or /var/lib/scratchpad/export)
  -v     say what is happening
EOF
}
while getopts "vd:k:r:h" o; do
    case $o in
        v) VERBOSE=1;; d) DEST=$OPTARG;; k) KEEP=$OPTARG;; r) REMOTE_EXPORT=$OPTARG;;
        h) usage; exit 0;; *) usage >&2; exit 2;;
    esac
done
shift $((OPTIND - 1))
[ $# -eq 1 ] || { usage >&2; exit 2; }
HOST=$1
[[ $KEEP =~ ^[0-9]+$ ]] && [ "$KEEP" -ge 1 ] || { echo "-k must be a positive number" >&2; exit 2; }

log() { [ "$VERBOSE" = 1 ] && echo "$(date '+%F %T') $*" || true; }
fail() { echo "scratchpad backup of $HOST FAILED: $*" >&2; exit 1; }
SSH=(ssh -o BatchMode=yes -o ConnectTimeout=20)
RSYNC=(rsync -a --timeout=300 -e "ssh -o BatchMode=yes -o ConnectTimeout=20")

mkdir -p "$DEST/blobs" "$DEST/db"
chmod 700 "$DEST"
exec 9>"$DEST/.lock"
flock -n 9 || fail "another backup is running"

# --- where is the export on the server, and how old is its snapshot?
if [ -z "$REMOTE_EXPORT" ]; then
    # shellcheck disable=SC2016  # $HOME and $d are meant to expand on the server
    REMOTE_EXPORT=$("${SSH[@]}" "$HOST" 'for d in "$HOME/scratchpad-data/export" /var/lib/scratchpad/export; do
        [ -f "$d/items.db" ] && { echo "$d"; exit 0; }; done; exit 1') \
        || fail "no export directory on the server (is the snapshot timer running? see the README)"
fi
log "export directory: $HOST:$REMOTE_EXPORT"
# Age is computed on the server, so clock differences between the machines do not matter.
AGE=$("${SSH[@]}" "$HOST" "echo \$(( \$(date +%s) - \$(stat -c %Y '$REMOTE_EXPORT/items.db') ))") \
    || fail "cannot read $REMOTE_EXPORT/items.db"
[ "$AGE" -le $((MAX_AGE_MIN * 60)) ] \
    || fail "the server's snapshot is $((AGE / 60)) minutes old (limit $MAX_AGE_MIN); is scratchpad-snapshot.timer running?"

# --- 1. blobs: immutable and named by their hash, so only fetch what is missing
log "pulling blobs"
"${RSYNC[@]}" --ignore-existing "$HOST:$REMOTE_EXPORT/blobs/" "$DEST/blobs/" || fail "rsync of blobs failed"

# --- 2. the database snapshot (after the blobs, so every blob it names is already here)
STAMP=$(date +%Y-%m-%d_%H%M%S)
PART="$DEST/db/.items-$STAMP.part"
trap 'rm -f "$PART"' EXIT
log "pulling database"
"${RSYNC[@]}" "$HOST:$REMOTE_EXPORT/items.db" "$PART" || fail "rsync of items.db failed"

# --- 3. verify before it counts as a backup
RESULT=$(python3 -I - "$PART" "$DEST/blobs" 2>&1 <<'PY'
import os, sqlite3, sys
db_path, blobs = sys.argv[1:3]
db = sqlite3.connect("file:%s?mode=ro" % db_path, uri=True)
if db.execute("PRAGMA integrity_check").fetchone()[0] != "ok":
    sys.exit("database failed integrity_check")
rows = db.execute("SELECT sha256 FROM items WHERE deleted=0 AND sha256 IS NOT NULL").fetchall()
missing = [r[0] for r in rows if not os.path.exists(os.path.join(blobs, r[0][:2], r[0]))]
n = db.execute("SELECT COUNT(*) FROM items WHERE deleted=0").fetchone()[0]
if missing:
    sys.exit("%d of %d files are missing from the backup, e.g. %s" % (len(missing), len(rows), missing[0]))
print("%d items, %d files" % (n, len(rows)))
PY
) || fail "verification: $RESULT"
mv "$PART" "$DEST/db/items-$STAMP.db"

# --- 4. the token (small, and needed to restore without re-pairing the apps)
if "${RSYNC[@]}" "$HOST:$REMOTE_EXPORT/token" "$DEST/token.new" 2>/dev/null; then
    chmod 600 "$DEST/token.new"; mv "$DEST/token.new" "$DEST/token"
fi

# --- 5. keep the newest $KEEP database snapshots
# shellcheck disable=SC2012
ls -1 "$DEST"/db/items-*.db | sort | head -n -"$KEEP" | while read -r old; do rm -f "$old"; done

date '+%F %T' > "$DEST/last-backup.txt"
log "ok: $RESULT; $(ls -1 "$DEST"/db/items-*.db | wc -l) snapshots, $(du -sh "$DEST" | cut -f1) in $DEST"
