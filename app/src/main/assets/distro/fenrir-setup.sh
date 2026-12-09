#!/bin/bash
# Installs Fenrir, the console screen reader. Debian and Ubuntu have it as a package; on Fedora and
# Arch Linux it is built from its source at the release Debian ships (later releases are a rewrite
# with other options) into /opt/fenrir. Runs as root inside proot; safe to run again.
set -euo pipefail
. /run/lindeck/distro/distro.sh
TAG=2025.07.16
COMMIT=e177c7f48628c4cd790e2b4198466d1bb8e815c4
SRC=/opt/fenrir-src
VENV=/opt/fenrir

case "$DISTRO" in
debian | ubuntu)
	pkg_install fenrir
	exit 0
	;;
nixos)
	# nixpkgs' fenrir is another program.
	echo "Fenrir isn't available on NixOS: console mode needs it."
	exit 1
	;;
fedora)
	pkg_install git-core python3-evdev python3-pyudev python3-dbus python3-speechd python3-pyte \
		python3-setproctitle python3-pexpect python3-pyperclip
	;;
arch)
	pkg_install git python-evdev python-pyudev python-dbus python-pyte python-setproctitle python-pexpect \
		python-pyperclip speech-dispatcher
	;;
esac
if [ -x "$VENV/bin/fenrir" ] && [ "$(cat "$VENV/.lindeck-commit" 2>/dev/null)" = "$COMMIT" ]; then
	ln -sf "$VENV/bin/fenrir" /usr/local/bin/fenrir
	exit 0
fi
rm -rf "$SRC" "$VENV"
git clone --depth 1 --branch "$TAG" https://git.stormux.org/storm/fenrir.git "$SRC"
if [ "$(git -C "$SRC" rev-parse HEAD)" != "$COMMIT" ]; then
	echo "Fenrir $TAG is not commit $COMMIT"
	exit 1
fi
python3 -m venv --system-site-packages "$VENV"
# Its other dependencies are the distribution's packages above.
"$VENV/bin/pip" install --no-deps "$SRC" daemonize
# setup.py's data files, where Fenrir looks for them.
install -d /etc/fenrirscreenreader /usr/share/fenrirscreenreader /usr/share/sounds/fenrirscreenreader
for d in keyboard punctuation settings; do
	cp -r "$SRC/config/$d" /etc/fenrirscreenreader/
done
cp -r "$SRC/config/scripts" "$SRC/tools" /usr/share/fenrirscreenreader/
cp -r "$SRC/config/sound/default" "$SRC/config/sound/template" /usr/share/sounds/fenrirscreenreader/
echo "$COMMIT" >"$VENV/.lindeck-commit"
ln -sf "$VENV/bin/fenrir" /usr/local/bin/fenrir
rm -rf "$SRC"
echo "Fenrir $TAG installed"
