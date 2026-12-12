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
# What its check (.includes/checkup.sh) and its game installers use. yad: its windows, which screen
# readers read; dialog: in a terminal; xdotool and xclip: installers that need keys pressed or text
# copied; w3m: game documentation; translate-shell: translations; qjoypad: gamepads for keyboard
# games; iproute2: ss; x11-utils: xprop; libglib2.0-bin: gdbus; bsdextrautils: hexdump, which checks
# that a downloaded installer is a Windows program (without it, every download is refused).
pkg_install git dialog yad sox gawk xz-utils p7zip-full cabextract unzip curl wget file perl iproute2 sqlite3 \
	procps xdotool xclip w3m qjoypad dos2unix x11-utils libglib2.0-bin bsdextrautils
for name in unrar-free translate-shell; do
	if pkg_available "$name"; then pkg_install "$name"; fi
done
# translate-shell is one script, trans (upstream's single-file install); Debian 13 has no package of it
# for arm64.
if ! command -v trans >/dev/null; then
	curl -fL --retry 3 -o /usr/local/bin/trans.new \
		https://raw.githubusercontent.com/soimort/translate-shell/gh-pages/trans
	chmod 755 /usr/local/bin/trans.new
	mv /usr/local/bin/trans.new /usr/local/bin/trans
fi
# ocrdesktop: reads a window's text with OCR, for installers whose windows screen readers can't
# read. Not packaged for Debian or Ubuntu: from its Git repository, with pytesseract from PyPI.
pkg_install tesseract-ocr tesseract-ocr-eng python3-pil python3-gi python3-pyatspi gir1.2-atspi-2.0 \
	gir1.2-gtk-3.0 gir1.2-wnck-3.0 python3-scipy python3-webcolors python3-packaging python3-pip
if [ -d /opt/ocrdesktop/.git ]; then
	git -C /opt/ocrdesktop pull --ff-only
else
	rm -rf /opt/ocrdesktop
	git clone --depth 1 https://github.com/chrys87/ocrdesktop.git /opt/ocrdesktop
fi
python3 -m pip install --quiet --no-deps --upgrade --target /opt/ocrdesktop/vendor pytesseract ||
	python3 -m pip install --quiet --no-deps --upgrade --break-system-packages --target /opt/ocrdesktop/vendor pytesseract
cat >/usr/local/bin/ocrdesktop <<'SH'
#!/bin/sh
# LinDeck (agm-setup.sh): ocrdesktop from /opt/ocrdesktop.
PYTHONPATH=/opt/ocrdesktop/src:/opt/ocrdesktop/vendor${PYTHONPATH:+:$PYTHONPATH} exec python3 -c 'import sys; from ocrdesktop.main import main; sys.argv[0] = "ocrdesktop"; sys.exit(main())' "$@"
SH
chmod 755 /usr/local/bin/ocrdesktop

step "Downloading Audiogame Manager"
if [ -d "$DIR/.git" ]; then
	git -C "$DIR" pull --ff-only
else
	rm -rf "$DIR"
	git clone --depth 1 "$REPO" "$DIR"
fi

step "Setting up Audiogame Manager"
# LinDeck's FEXLoader, unless FEX's own is installed. Audiogame Manager runs each Wine command
# through it, after winetricks installs a Visual C++ runtime too: lindeck-wine-fix first.
if ! command -v FEXLoader >/dev/null || grep -q "LinDeck (agm-setup.sh)" "$(command -v FEXLoader)"; then
	cat >/usr/local/bin/FEXLoader <<'SH'
#!/bin/sh
# LinDeck (agm-setup.sh): Wine runs on arm64 itself; FEXLoader -- COMMAND runs COMMAND, after
# lindeck-wine-fix for the Wine folder.
[ "${1:-}" = -- ] && shift
command -v lindeck-wine-fix >/dev/null && lindeck-wine-fix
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
# Wine loads LinDeck's nvdaControllerClient DLLs in place of those in games' folders (lindeck-wine.sh,
# windows-setup.sh), so Audiogame Manager's copying of its own over them at each start is turned off.
SETTINGS=/home/user/.config/storm-games/audiogame-manager/settings.conf
install -d -o user -g user /home/user/.config /home/user/.config/storm-games "${SETTINGS%/*}"
if ! grep -qs '^skipDllReplace=' "$SETTINGS"; then
	echo 'skipDllReplace="true"' >>"$SETTINGS"
	chown user:user "$SETTINGS"
fi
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
