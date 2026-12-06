# Backups

Everything the server owns is in its data directory: `items.db` (SQLite, WAL mode), `blobs/` (the
files) and `token`. A plain `rsync` of the live directory could catch the database mid-write, so
backups go through a snapshot.

## How it works

1. **On the server**, `web-app/server/snapshot.py` runs hourly from a systemd timer
   (`scratchpad-snapshot.timer`, installed by both the installer and `deploy.sh`). It writes an
   export directory containing:

   | Path | |
   |---|---|
   | `items.db` | consistent snapshot (SQLite online backup API), integrity-checked, replaced atomically |
   | `blobs/` | hardlinks to the live files, so no extra disk space |
   | `token` | a copy of the access token |

2. **On your backup computer**, `web-app/tools/backup.sh HOST` pulls that export over ssh with
   rsync, verifies it, and keeps it. It needs key-based ssh to the server, `rsync` and `python3`,
   and no root anywhere.

The export is at `/var/lib/scratchpad/export` with the installer and `~/scratchpad-data/export`
with `deploy.sh`; `backup.sh` finds either. With the installer, `--backup-user` is added to the
`scratchpad` group so it can read the export (it takes effect at their next login).

Because the snapshot is hourly, the newest changes of the last hour may be missing from a backup.

## Running a backup

```sh
web-app/tools/backup.sh -v myserver
```

From cron, nightly (silent on success):

```
30 3 * * *  /path/to/backup.sh myserver
```

| Option | Variable | Default | |
|---|---|---|---|
| `-d DEST` | `SP_BACKUP_DEST` | `~/backup/scratchpad` | backup directory |
| `-k KEEP` | `SP_BACKUP_KEEP` | `30` | database snapshots kept |
| `-r DIR` | `SP_REMOTE_EXPORT` | found automatically | export directory on the server |
| `-v` | | | say what is happening |
| | `SP_BACKUP_MAX_AGE_MIN` | `180` | fail if the server's snapshot is older than this |

## What you get

| Path | |
|---|---|
| `blobs/` | every file ever seen. Never pruned, so a deleted photo can still be restored |
| `db/items-DATE.db` | dated database snapshots, the newest 30 are kept |
| `token` | the access token, so a restore keeps the apps paired |
| `last-backup.txt` | time of the last successful run |

## Verification and failures

Before a pull counts, the database must pass `integrity_check` and every file it refers to must be
in `blobs/`. The script fails (message on stderr, non-zero exit, which cron mails to you) when:

* the database or a blob is bad or missing
* the server's snapshot is older than three hours, meaning the timer has stopped (check
  `systemctl list-timers scratchpad-snapshot.timer`)
* another backup is already running
* ssh or rsync fails

Check `last-backup.txt` now and then, or monitor it.

## Restoring

Stop the server, put the files back, start it again. On the installer layout run the copies as
`sudo -u scratchpad` with `DATA=/var/lib/scratchpad/data`; with `deploy.sh` it is `~/scratchpad-data`.

```sh
systemctl stop scratchpad                        # or: systemctl --user stop scratchpad
rm -f DATA/items.db-wal DATA/items.db-shm
cp -a backup/scratchpad/blobs  DATA/blobs        # merge into an existing blobs/ if present
cp backup/scratchpad/db/items-<newest>.db  DATA/items.db
cp backup/scratchpad/token  DATA/token           # keeps the apps paired
systemctl start scratchpad
```

Make sure the files are owned by the service user. A restore returns the data to the state of
the snapshot, so changes made after it are lost.

## Also back up

The Android release keystore and `.env` (see [android-app.md](android-app.md)). They are not on the
server and cannot be recreated.
