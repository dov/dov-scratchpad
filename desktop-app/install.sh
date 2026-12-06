#!/bin/bash
# Installs a launcher (app menu / MATE panel) and a "dov-scratchpad-desktop" command in ~/.local.
# Then: right-click the MATE panel > Add to Panel > Application Launcher > Dov Scratchpad,
# or drag it from Applications. Optional autostart: install.sh --autostart
set -e
cd "$(dirname "$0")"
SRC=$(pwd)
mkdir -p ~/.local/bin ~/.local/share/applications ~/.local/share/icons/hicolor/scalable/apps
ln -sf "$SRC/dov-scratchpad-desktop.py" ~/.local/bin/dov-scratchpad-desktop
cp ../web-app/static/icon.svg ~/.local/share/icons/hicolor/scalable/apps/dov-scratchpad-desktop.svg
cat > ~/.local/share/applications/dov-scratchpad-desktop.desktop <<DESK
[Desktop Entry]
Type=Application
Name=Dov Scratchpad
Comment=Quick notes, voice and photos
Exec=$HOME/.local/bin/dov-scratchpad-desktop
Icon=dov-scratchpad-desktop
Categories=Utility;
StartupWMClass=dov-scratchpad-desktop
DESK
if [ "$1" = "--autostart" ]; then
    mkdir -p ~/.config/autostart
    sed 's|^Exec=.*|Exec='"$HOME"'/.local/bin/dov-scratchpad-desktop --hidden|' \
        ~/.local/share/applications/dov-scratchpad-desktop.desktop > ~/.config/autostart/dov-scratchpad-desktop.desktop
fi
gtk-update-icon-cache -q ~/.local/share/icons/hicolor 2>/dev/null || true
update-desktop-database ~/.local/share/applications 2>/dev/null || true
echo "Installed. Run: dov-scratchpad-desktop   (use --url / \$DOV_SCRATCHPAD_URL / ~/.config/dov-scratchpad-desktop/url to point elsewhere)"
