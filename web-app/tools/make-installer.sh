#!/bin/bash
# Builds ONE self-extracting installer: install-server.sh with the server and web UI appended.
# Usage: web-app/tools/make-installer.sh [output]      (default: web-app/dist/scratchpad-install.sh)
# Then:  scp web-app/dist/scratchpad-install.sh newbox:  &&  ssh -t newbox sudo ./scratchpad-install.sh --domain ...
set -e
cd "$(dirname "$0")/.."
OUT=${1:-dist/scratchpad-install.sh}
mkdir -p "$(dirname "$OUT")"
{
    cat tools/install-server.sh
    echo '#__PAYLOAD__'
    tar --exclude=__pycache__ -czf - server static | base64
} > "$OUT"
chmod +x "$OUT"
echo "wrote $OUT ($(du -h "$OUT" | cut -f1))"
