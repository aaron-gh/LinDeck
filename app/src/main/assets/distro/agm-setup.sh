#!/bin/bash
# Installs Audiogame Manager (Stormux, CPAL-1.0), which installs and starts Windows audio games in
# Wine, from its Git repository into /opt/audiogame-manager, after Windows support
# (windows-setup.sh). On arm64 it expects Wine to run under FEX (FEXLoader -- wine); Hangover's Wine
# runs on arm64 itself, so FEXLoader here runs the command it is given. Its nvda2speechd is
# LinDeck's nvda-speech.py. Runs as root inside proot; safe to run again.
set -euo pipefail
. /run/lindeck/distro/distro.sh
steps 3
REPO=https://git.stormux.org/storm/audiogame-manager.git
DIR=/opt/audiogame-manager
DATA=/home/user/.local/share/audiogame-manager

step "Installing Audiogame Manager's packages"
pkg_refresh
# yad: its windows, which screen readers read; dialog: in a terminal. iproute2: ss.
pkg_install git dialog yad sox gawk xz-utils p7zip-full cabextract unzip curl iproute2 sqlite3

step "Downloading Audiogame Manager"
if [ -d "$DIR/.git" ]; then
	git -C "$DIR" pull --ff-only
else
	rm -rf "$DIR"
	git clone --depth 1 "$REPO" "$DIR"
fi

step "Setting up Audiogame Manager"
if ! command -v FEXLoader >/dev/null; then
	cat >/usr/local/bin/FEXLoader <<'SH'
#!/bin/sh
# LinDeck (agm-setup.sh): Wine runs on arm64 itself; FEXLoader -- COMMAND runs COMMAND.
[ "${1:-}" = -- ] && shift
exec "$@"
SH
	chmod 755 /usr/local/bin/FEXLoader
fi
cat >/usr/local/bin/audiogame-manager <<SH
#!/bin/sh
exec $DIR/audiogame-manager.sh "\$@"
SH
chmod 755 /usr/local/bin/audiogame-manager
# Audiogame Manager starts this as its nvda2speechd, and downloads its own only when it is missing.
install -d -o user -g user /home/user/.local /home/user/.local/share "$DATA"
ln -sfn /usr/local/bin/lindeck-nvda-speech "$DATA/nvda2speechd"
install -d /usr/local/share/applications
cat >/usr/local/share/applications/audiogame-manager.desktop <<DESKTOP
[Desktop Entry]
Type=Application
Name=Audiogame Manager
Comment=Install and play Windows audio games
Exec=$DIR/audiogame-manager.sh
Terminal=false
Categories=Game;
DESKTOP
echo "Installed Audiogame Manager in $DIR"
