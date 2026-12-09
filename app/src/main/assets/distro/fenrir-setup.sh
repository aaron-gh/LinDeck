#!/bin/bash
# Installs Fenrir, the console screen reader, built from its source (Go) into /opt/fenrir, with its
# keyboard layouts, punctuation profiles, sounds and scripts beside the binary. LinDeck's patch
# (fenrir-key-events.patch) adds --key-events: keys from LinDeck, with no X server or console devices
# (console-host.py). Runs as root inside proot; safe to run again.
set -euo pipefail
. /run/lindeck/distro/distro.sh
TAG=2026.12.01
COMMIT=53699d00324a0c2b21cfb61e51c0fcb0822bea5c
# The installed build: the commit and the patch's version.
BUILD_ID="$COMMIT key-events-1"
DEST=/opt/fenrir
BUILD=/opt/fenrir-build

case "$DISTRO" in
debian | ubuntu)
	# Fenrir's Debian package is the earlier Python program.
	pkg_installed fenrir && pkg_remove fenrir
	pkg_install git ca-certificates curl tar gcc libc6-dev pkg-config \
		libevdev-dev libx11-dev libvterm-dev libasound2-dev libxkbcommon-dev xkb-data \
		speech-dispatcher speech-dispatcher-espeak-ng libenchant-2-2
	;;
fedora)
	pkg_install git-core ca-certificates curl tar gcc pkgconf-pkg-config \
		libevdev-devel libX11-devel libvterm-devel alsa-lib-devel libxkbcommon-devel xkeyboard-config \
		speech-dispatcher speech-dispatcher-espeak-ng enchant2
	;;
arch)
	pkg_install git ca-certificates curl tar gcc pkgconf libevdev libx11 libvterm alsa-lib libxkbcommon \
		xkeyboard-config speech-dispatcher espeak-ng enchant
	;;
gentoo)
	for lib in libevdev x11 vterm alsa xkbcommon; do
		if ! pkg-config --exists "$lib"; then
			echo "Fenrir needs dev-vcs/git, dev-libs/libevdev, x11-libs/libX11, dev-libs/libvterm, media-libs/alsa-lib,"
			echo "x11-libs/libxkbcommon, x11-misc/xkeyboard-config and app-accessibility/speech-dispatcher: install them"
			echo "with emerge."
			exit 1
		fi
	done
	;;
nixos)
	echo "Fenrir isn't available on NixOS: console mode needs it."
	exit 1
	;;
esac
if [ -x "$DEST/fenrir" ] && [ "$(cat "$DEST/.lindeck-build" 2>/dev/null)" = "$BUILD_ID" ]; then
	ln -sf "$DEST/fenrir" /usr/local/bin/fenrir
	exit 0
fi
rm -rf "$BUILD"
mkdir -p "$BUILD"
git clone --depth 1 --branch "$TAG" https://git.stormux.org/storm/fenrir.git "$BUILD/src"
if [ "$(git -C "$BUILD/src" rev-parse HEAD)" != "$COMMIT" ]; then
	echo "Fenrir $TAG is not commit $COMMIT"
	exit 1
fi
git -C "$BUILD/src" apply /run/lindeck/distro/fenrir-key-events.patch
# The Go toolchain (downloaded by the build script), modules and build cache go with the build folder.
XDG_CACHE_HOME=$BUILD/cache GOPATH=$BUILD/go GOCACHE=$BUILD/go-build \
	"$BUILD/src/build-fenrir.sh" --output "$BUILD/fenrir" -- -trimpath -mod=readonly -modcacherw
# Earlier installations: a Python virtual environment in /opt/fenrir, and Fenrir 2025's files in
# /etc/fenrirscreenreader, /usr/share/fenrirscreenreader and /usr/share/sounds/fenrirscreenreader.
rm -rf "$DEST" /etc/fenrirscreenreader /usr/share/fenrirscreenreader /usr/share/sounds/fenrirscreenreader
install -d "$DEST/config"
install -m 755 "$BUILD/fenrir" "$DEST/fenrir"
for d in keyboard punctuation scripts settings sound; do
	cp -r "$BUILD/src/config/$d" "$DEST/config/"
done
echo "$BUILD_ID" >"$DEST/.lindeck-build"
ln -sf "$DEST/fenrir" /usr/local/bin/fenrir
rm -rf "$BUILD"
echo "Fenrir $TAG installed"
