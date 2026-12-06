#!/bin/bash
# Installs the Dov Scratchpad server on a fresh Ubuntu/Debian box: Python server as a hardened systemd
# service, nginx as the HTTPS front end, a Let's Encrypt certificate, and an hourly backup snapshot.
#
#   sudo ./scratchpad-install.sh --domain notes.example.org --email you@example.org
#
# Before you run it: point an A (and AAAA) record for the domain at this machine, and open ports
# 22, 80 and 443. Safe to run again: it then upgrades the code and keeps your data, token and
# nginx site. Build the single-file version of this script with web-app/tools/make-installer.sh.
set -euo pipefail

DOMAIN=""; EMAIL=""; PORT=3150; MAX_MB=100; TLS=1; BACKUP_USER=""
BASE=/var/lib/scratchpad          # holds data/ (private) and export/ (readable by the backup group)
APP=/opt/scratchpad
SVC=scratchpad

usage() {
    cat <<EOF
Usage: sudo $0 --domain NAME [options]
  --domain NAME        public host name (required unless --no-tls)
  --email ADDR         address for Let's Encrypt expiry notices (recommended)
  --backup-user USER   login that may read the backup export over ssh (default: the sudo user)
  --port N             local port of the Python server (default $PORT)
  --max-mb N           largest file the server accepts (default $MAX_MB)
  --no-tls             plain HTTP on port 80 only, for a LAN or an existing TLS proxy.
                       The Android app refuses cleartext, so this is for testing.
EOF
}
die() { echo "error: $*" >&2; exit 1; }
say() { printf '\n==> %s\n' "$*"; }

while [ $# -gt 0 ]; do
    case $1 in
        --domain) DOMAIN=${2:?}; shift 2;;
        --email) EMAIL=${2:?}; shift 2;;
        --backup-user) BACKUP_USER=${2:?}; shift 2;;
        --port) PORT=${2:?}; shift 2;;
        --max-mb) MAX_MB=${2:?}; shift 2;;
        --no-tls) TLS=0; shift;;
        -h|--help) usage; exit 0;;
        *) usage >&2; die "unknown option $1";;
    esac
done
[ "$(id -u)" = 0 ] || die "run with sudo"
[ -n "$DOMAIN" ] || [ "$TLS" = 0 ] || { usage >&2; die "--domain is required"; }
[[ $DOMAIN =~ ^[A-Za-z0-9.-]*$ ]] || die "bad domain name"
[[ $PORT =~ ^[0-9]+$ && $MAX_MB =~ ^[0-9]+$ ]] || die "--port and --max-mb must be numbers"
command -v apt-get >/dev/null || die "this installer needs apt (Ubuntu or Debian)"
[ -z "$BACKUP_USER" ] && [ -n "${SUDO_USER:-}" ] && [ "$SUDO_USER" != root ] && BACKUP_USER=$SUDO_USER
[ -z "$BACKUP_USER" ] || id "$BACKUP_USER" >/dev/null 2>&1 || die "no such user: $BACKUP_USER"

# --- find the code: appended to this file (built by make-installer.sh), or next to it in a checkout
WORK=$(mktemp -d); trap 'rm -rf "$WORK"' EXIT
SELF=$(readlink -f "$0")
if grep -q '^#__PAYLOAD__$' "$SELF"; then
    sed '1,/^#__PAYLOAD__$/d' "$SELF" | base64 -d | tar xz -C "$WORK"
    SRC=$WORK
else
    SRC=$(dirname "$SELF")/..
fi
[ -f "$SRC/server/server.py" ] && [ -f "$SRC/static/index.html" ] || die "server code not found"

say "Installing packages"
export DEBIAN_FRONTEND=noninteractive
PKGS="python3 rsync nginx"
[ "$TLS" = 1 ] && PKGS="$PKGS certbot python3-certbot-nginx"
apt-get update -qq
# shellcheck disable=SC2086
apt-get install -y -qq $PKGS >/dev/null

say "Installing the server to $APP"
id "$SVC" >/dev/null 2>&1 || useradd --system --user-group --home-dir "$BASE" --no-create-home \
    --shell /usr/sbin/nologin "$SVC"
install -d -m 755 "$APP"
rsync -a --delete --exclude __pycache__ "$SRC/server" "$SRC/static" "$APP/"
install -d -o "$SVC" -g "$SVC" -m 750 "$BASE"
install -d -o "$SVC" -g "$SVC" -m 700 "$BASE/data"
install -d -o "$SVC" -g "$SVC" -m 750 "$BASE/export"
if [ -n "$BACKUP_USER" ]; then
    usermod -aG "$SVC" "$BACKUP_USER"
    echo "$BACKUP_USER may read $BASE/export (takes effect at their next login)"
fi

say "Writing the systemd units"
# One writable mount (ProtectSystem=strict) so the export can hardlink blobs from data/.
HARDEN="NoNewPrivileges=yes
ProtectSystem=strict
ProtectHome=yes
PrivateTmp=yes
PrivateDevices=yes
ProtectKernelTunables=yes
ProtectControlGroups=yes
RestrictSUIDSGID=yes
ReadWritePaths=$BASE
UMask=0027"
cat > /etc/systemd/system/$SVC.service <<EOF
[Unit]
Description=Dov Scratchpad server
After=network.target

[Service]
User=$SVC
Group=$SVC
ExecStart=/usr/bin/python3 $APP/server/server.py
Environment=SP_DATA=$BASE/data
Environment=SP_PORT=$PORT
Environment=SP_MAX_MB=$MAX_MB
Restart=on-failure
RestartSec=3
$HARDEN

[Install]
WantedBy=multi-user.target
EOF
cat > /etc/systemd/system/$SVC-snapshot.service <<EOF
[Unit]
Description=Dov Scratchpad backup snapshot
After=$SVC.service

[Service]
Type=oneshot
User=$SVC
Group=$SVC
ExecStart=/usr/bin/python3 $APP/server/snapshot.py
Environment=SP_DATA=$BASE/data
Environment=SP_EXPORT=$BASE/export
$HARDEN
EOF
cat > /etc/systemd/system/$SVC-snapshot.timer <<EOF
[Unit]
Description=Hourly Dov Scratchpad backup snapshot

[Timer]
OnBootSec=2min
OnCalendar=hourly
Persistent=true

[Install]
WantedBy=timers.target
EOF
systemctl daemon-reload
systemctl enable $SVC.service $SVC-snapshot.timer >/dev/null 2>&1
systemctl restart $SVC.service
systemctl start $SVC-snapshot.timer

say "Configuring nginx"
SITE=/etc/nginx/sites-available/$SVC.conf
if [ -f "$SITE" ]; then
    echo "keeping the existing $SITE (delete it and re-run to regenerate)"
else
    cat > "$SITE" <<EOF
# Dov Scratchpad (written by the installer; certbot adds the HTTPS parts)
server {
    listen 80;
    listen [::]:80;
    server_name ${DOMAIN:-_};

    client_max_body_size $((MAX_MB + 10))m;
    location / {
        proxy_pass http://127.0.0.1:$PORT;
        proxy_http_version 1.1;
        proxy_set_header Connection "";
        proxy_set_header Host \$host;
        proxy_set_header X-Forwarded-Proto \$scheme;
        proxy_buffering off;            # Server-Sent Events and video streaming
        proxy_request_buffering off;    # stream big uploads straight through
        proxy_read_timeout 1h;
    }
}
EOF
fi
ln -sf "$SITE" /etc/nginx/sites-enabled/$SVC.conf
if [ "$TLS" = 0 ]; then rm -f /etc/nginx/sites-enabled/default; fi
nginx -t || { rm -f /etc/nginx/sites-enabled/$SVC.conf; die "nginx config test failed; site disabled"; }
systemctl enable --now nginx >/dev/null 2>&1
systemctl reload nginx

if command -v ufw >/dev/null && ufw status | grep -q '^Status: active'; then
    say "Opening the firewall for nginx"
    ufw allow 'Nginx Full' >/dev/null
fi

TLS_OK=1
if [ "$TLS" = 1 ]; then
    say "Getting a certificate for $DOMAIN"
    CB=(certbot --nginx -d "$DOMAIN" --non-interactive --agree-tos --redirect)
    if [ -n "$EMAIL" ]; then CB+=(-m "$EMAIL"); else CB+=(--register-unsafely-without-email); fi
    "${CB[@]}" || TLS_OK=0
fi

say "Checking the server"
TOKEN=""
for _ in $(seq 1 15); do
    [ -r "$BASE/data/token" ] && TOKEN=$(cat "$BASE/data/token") || true
    if [ -n "$TOKEN" ] && curl -fs -o /dev/null -H "Authorization: Bearer $TOKEN" \
            "http://127.0.0.1:$PORT/api/changes?since=0"; then break; fi
    sleep 1
done
[ -n "$TOKEN" ] || { journalctl -u $SVC -n 20 --no-pager || true; die "the server did not start"; }
curl -fsS -o /dev/null -H "Authorization: Bearer $TOKEN" "http://127.0.0.1:$PORT/api/changes?since=0" \
    || die "the server does not answer on port $PORT"
systemctl start $SVC-snapshot.service && echo "backup snapshot written to $BASE/export"

if [ "$TLS" = 1 ] && [ "$TLS_OK" = 1 ]; then
    URL=https://$DOMAIN
    curl -fsS -o /dev/null -H "Authorization: Bearer $TOKEN" "$URL/api/changes?since=0" \
        && echo "$URL answers" || echo "warning: $URL did not answer from here"
elif [ "$TLS" = 1 ]; then
    URL=https://$DOMAIN
else
    URL=http://${DOMAIN:-this-host}
fi

cat <<EOF

Dov Scratchpad is running.
  Address:       $URL
  Access token:  $TOKEN
  (paste both into the Android app's settings; the token is also in $BASE/data/token)

Backups: ${BACKUP_USER:-a user in group $SVC} can pull $BASE/export over ssh. On the backup
computer run  backup.sh <this-host>  (see the README), e.g. from cron.
EOF
if [ "$TLS" = 1 ] && [ "$TLS_OK" = 0 ]; then
    cat >&2 <<EOF

The certificate was NOT obtained, so the site is only on plain HTTP. Check that the DNS record for
$DOMAIN points at this machine and that ports 80/443 are reachable, then run this script again.
EOF
    exit 1
fi
exit 0
