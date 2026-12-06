#!/bin/bash
# Installs a launcher (app menu / MATE panel) and a "scratchpad-desktop" command in ~/.local.
# Then: right-click the MATE panel > Add to Panel > Application Launcher > Scratch Pad,
# or drag it from Applications. Optional autostart: install.sh --autostart
set -e
cd "$(dirname "$0")"
SRC=$(pwd)
mkdir -p ~/.local/bin ~/.local/share/applications ~/.local/share/icons/hicolor/scalable/apps
ln -sf "$SRC/scratchpad-desktop.py" ~/.local/bin/scratchpad-desktop
cp ../web-app/static/icon.svg ~/.local/share/icons/hicolor/scalable/apps/scratchpad-desktop.svg
cat > ~/.local/share/applications/scratchpad-desktop.desktop <<DESK
[Desktop Entry]
Type=Application
Name=Scratch Pad
Comment=Quick notes, voice and photos
Exec=$HOME/.local/bin/scratchpad-desktop
Icon=scratchpad-desktop
Categories=Utility;
StartupWMClass=scratchpad-desktop
DESK
if [ "$1" = "--autostart" ]; then
    mkdir -p ~/.config/autostart
    sed 's|^Exec=.*|Exec='"$HOME"'/.local/bin/scratchpad-desktop --hidden|' \
        ~/.local/share/applications/scratchpad-desktop.desktop > ~/.config/autostart/scratchpad-desktop.desktop
fi
gtk-update-icon-cache -q ~/.local/share/icons/hicolor 2>/dev/null || true
update-desktop-database ~/.local/share/applications 2>/dev/null || true
echo "Installed. Run: scratchpad-desktop   (use --url / \$SCRATCHPAD_URL / ~/.config/scratchpad-desktop/url to point elsewhere)"
