#!/bin/bash
# Removes what only building LINDA needs: its source and build folder, the Rust toolchain and the
# build-only packages. LINDA in /opt/linda keeps working (with its Python in /opt/python, where
# build-linda.sh installed one); build-linda.sh fetches all of it again.
set -u
. /run/lindeck/distro/distro.sh
echo "== Remove LINDA build files"
# NixOS: the compilers, sources and build outputs that no profile uses (nix-collect-garbage reports
# what it freed). LINDA's profile and the system's stay.
if [ "$DISTRO" = nixos ]; then
	nix-collect-garbage
	exit
fi
before=$(du -sk /opt /usr 2>/dev/null | awk '{s+=$1} END {print s}')
rm -rf /opt/linda-src /opt/rust /opt/uv-tool
# Libraries LINDA uses at run time stay installed when the build packages go.
case "$DISTRO" in
debian | ubuntu)
	pkg_keep libpipewire-0.3-0t64 liblouis20 liblouis-data libespeak-ng1 libicu76 libicu78 libgtk-3-0t64 \
		librsvg2-2 libxkbcommon0 python3-wxgtk4.0 python3-gi python3-xlib
	pkg_remove build-essential meson ninja-build pkg-config libpipewire-0.3-dev \
		libgtk-3-dev librsvg2-dev libicu-dev liblouis-dev libespeak-ng-dev libgirepository-2.0-dev \
		libcairo2-dev libdbus-1-dev libffi-dev libxkbcommon-dev libclang-dev python3-dev unicode-cldr-core \
		libwayland-dev wayland-protocols
	;;
fedora)
	pkg_keep pipewire-libs liblouis espeak-ng libicu gtk3 librsvg2 libxkbcommon python3.13
	pkg_remove meson ninja-build pipewire-devel gtk3-devel librsvg2-devel libicu-devel liblouis-devel \
		espeak-ng-devel gobject-introspection-devel cairo-devel cairo-gobject-devel dbus-devel libffi-devel \
		libxkbcommon-devel at-spi2-core-devel cldr-emoji-annotation clang-devel python3.13-devel \
		wayland-devel wayland-protocols-devel
	;;
arch)
	# Arch Linux packages hold their headers: the libraries stay, the build tools go.
	pkg_keep libpipewire liblouis espeak-ng icu gtk3 librsvg libxkbcommon
	pkg_remove meson ninja unicode-cldr clang
	;;
esac
pkg_clean
after=$(du -sk /opt /usr 2>/dev/null | awk '{s+=$1} END {print s}')
echo "Freed $(( (before - after) / 1024 )) MB"
