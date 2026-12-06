#!/bin/bash
# Deploys the Dov Scratchpad server and web UI to frogbox as a systemd *user* service.
# Usage: web-app/tools/deploy.sh [host]        (default host: frogbox)
# Needs the one-time sudo setup first (frogbox-sudo-setup.sh).
set -e
HOST=${1:-frogbox}
cd "$(dirname "$0")/.."
ssh "$HOST" 'mkdir -p ~/scratchpad ~/.config/systemd/user'
rsync -az --delete --exclude '__pycache__' server static "$HOST":scratchpad/
rsync -az tools/scratchpad.service tools/scratchpad-snapshot.service tools/scratchpad-snapshot.timer \
    "$HOST":.config/systemd/user/
scp -q tools/frogbox-sudo-setup.sh "$HOST":scratchpad-sudo-setup.sh
ssh "$HOST" 'chmod 700 ~/scratchpad-sudo-setup.sh
    systemctl --user daemon-reload && systemctl --user enable scratchpad.service && systemctl --user restart scratchpad.service
    systemctl --user enable --now scratchpad-snapshot.timer
    sleep 1; systemctl --user --no-pager status scratchpad.service | head -5'
echo
echo "Access token (paste it into the web UI / app):"
ssh "$HOST" 'cat ~/scratchpad-data/token'
