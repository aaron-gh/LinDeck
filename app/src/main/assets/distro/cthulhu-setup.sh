#!/bin/bash
# Installs Cthulhu, the desktop screen reader (Go), built from its source into /opt/cthulhu. Runs as
# root inside proot; safe to run again.
set -euo pipefail
. /run/lindeck/distro/distro.sh
TAG=2026.12.01
COMMIT=fee0f8198e5764a0a6775703d9a3262f34eef5ff
DEST=/opt/cthulhu
BUILD=/opt/cthulhu-build

case "$DISTRO" in
debian | ubuntu)
	pkg_install git ca-certificates curl tar gcc libc6-dev pkg-config \
		libgtk-3-dev libatspi2.0-dev libglib2.0-dev libgstreamer1.0-dev libx11-dev libxtst-dev libxi-dev \
		libxfixes-dev libxres-dev libxkbcommon-dev liblouis-dev libbrlapi-dev \
		gstreamer1.0-plugins-base gstreamer1.0-plugins-good gstreamer1.0-pulseaudio liblouis-data xclip \
		speech-dispatcher speech-dispatcher-espeak-ng
	;;
fedora)
	pkg_install git-core ca-certificates curl tar gcc pkgconf-pkg-config \
		gtk3-devel at-spi2-core-devel glib2-devel gstreamer1-devel libX11-devel libXtst-devel libXi-devel \
		libXfixes-devel libXres-devel libxkbcommon-devel liblouis-devel brlapi-devel \
		gstreamer1-plugins-base gstreamer1-plugins-good xclip speech-dispatcher speech-dispatcher-espeak-ng
	;;
arch)
	pkg_install git ca-certificates curl tar gcc pkgconf \
		gtk3 at-spi2-core glib2 gstreamer gst-plugins-base gst-plugins-good libx11 libxtst libxi libxfixes \
		libxres libxkbcommon liblouis brltty xclip speech-dispatcher espeak-ng
	;;
*)
	echo "Cthulhu can be installed by LinDeck on Debian, Ubuntu, Fedora and Arch Linux."
	exit 1
	;;
esac
if [ -x "$DEST/cthulhu" ] && [ "$(cat "$DEST/.lindeck-commit" 2>/dev/null)" = "$COMMIT" ]; then
	ln -sf "$DEST/cthulhu" /usr/local/bin/cthulhu
	exit 0
fi
rm -rf "$BUILD"
mkdir -p "$BUILD"
git clone --depth 1 --branch "$TAG" https://git.stormux.org/storm/cthulhu.git "$BUILD/src"
if [ "$(git -C "$BUILD/src" rev-parse HEAD)" != "$COMMIT" ]; then
	echo "Cthulhu $TAG is not commit $COMMIT"
	exit 1
fi
# The Go toolchain (downloaded by the build script), modules and build cache go with the build folder.
XDG_CACHE_HOME=$BUILD/cache GOPATH=$BUILD/go GOCACHE=$BUILD/go-build \
	"$BUILD/src/build-cthulhu.sh" --output-dir "$BUILD/out" -- -trimpath -mod=readonly -modcacherw
rm -rf "$DEST"
install -d "$DEST"
install -m 755 "$BUILD/out/cthulhu" "$BUILD/out/cthulhu-braille" "$BUILD/out/cthulhu-input-helper" "$DEST/"
echo "$COMMIT" >"$DEST/.lindeck-commit"
ln -sf "$DEST/cthulhu" /usr/local/bin/cthulhu
rm -rf "$BUILD"
echo "Cthulhu $TAG installed"
