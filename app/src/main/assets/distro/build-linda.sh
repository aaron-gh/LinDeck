#!/bin/bash
# Builds LINDA (NVDA for Linux) from source for aarch64 into /opt/linda. Runs as root inside proot.
# LINDA upstream supports x86_64 through Nix only; this build uses the distribution's packages instead.
# LINDA runs on Python 3.13 (NVDA pins it), with wxPython 4.3.2 or later and PyGObject. Debian 13 has
# Python 3.13 and PyGObject as packages. Ubuntu, Fedora and Arch Linux have a later Python: there LINDA
# gets Python 3.13 (Fedora's python3.13 package, otherwise python-build-standalone through uv) and
# PyGObject is built for it. wxPython comes from LinDeck's wheel (tools/wxpython-wheel) everywhere:
# PyPI has no wxPython for aarch64 Linux, and Debian's is 4.2.3.
set -euo pipefail
. /run/lindeck/distro/distro.sh
# NixOS: LINDA's own Nix package.
[ "$DISTRO" = nixos ] && exec bash /run/lindeck/distro/nixos-linda.sh
steps 6
SRC=/opt/linda-src
VENV=/opt/linda-venv
REPO=${LINDA_REPO:-https://github.com/getlinda/linda}
WXPYTHON_VERSION=4.3.2
WXPYTHON_WHEEL=wxpython-$WXPYTHON_VERSION-cp313-cp313-linux_aarch64.whl
WXPYTHON_WHEEL_URL=https://github.com/aaron-gh/LinDeck/releases/download/wxpython-$WXPYTHON_VERSION-1/$WXPYTHON_WHEEL
WXPYTHON_WHEEL_SHA256=5bb208e1d1d794ca9027a63b92cfba7b7039161ff1366622a933203afc774fb1
# A wheel built with tools/wxpython-wheel/build.sh, instead of the download: LINDECK_WXPYTHON_WHEEL=PATH.

step "Installing the build packages"
case "$DISTRO" in
debian | ubuntu)
	pkg_install build-essential git meson ninja-build pkg-config gettext \
		libpipewire-0.3-dev libgtk-3-dev librsvg2-dev libicu-dev liblouis-dev liblouis-data \
		libespeak-ng-dev libgirepository-2.0-dev libcairo2-dev libdbus-1-dev libffi-dev \
		libxkbcommon-dev unicode-cldr-core libclang-dev libwayland-dev wayland-protocols \
		python3-venv python3-louis
	# The libraries LinDeck's wxPython wheel links against.
	pkg_install libwebkit2gtk-4.1-0 libgstreamer1.0-0 libgstreamer-plugins-base1.0-0 libnotify4 libsecret-1-0 \
		libcurl4t64 libsm6 libxtst6 libegl1 libgl1
	;;
fedora)
	pkg_install gcc gcc-c++ make git-core meson ninja-build pkgconf-pkg-config gettext \
		pipewire-devel gtk3-devel librsvg2-devel libicu-devel liblouis-devel liblouis \
		espeak-ng-devel gobject-introspection-devel cairo-devel cairo-gobject-devel dbus-devel \
		libffi-devel libxkbcommon-devel at-spi2-core-devel cldr-emoji-annotation clang-devel \
		wayland-devel wayland-protocols-devel python3.13 python3.13-devel python3-louis \
		webkit2gtk4.1 gstreamer1 gstreamer1-plugins-base libnotify libsecret libcurl libSM libXtst \
		libglvnd-egl libglvnd-glx
	;;
arch)
	pkg_install base-devel git meson ninja pkgconf gettext \
		libpipewire gtk3 librsvg icu liblouis espeak-ng gobject-introspection cairo dbus libffi \
		libxkbcommon at-spi2-core unicode-cldr clang wayland wayland-protocols \
		webkit2gtk-4.1 gstreamer gst-plugins-base-libs libnotify libsecret curl libsm libxtst libglvnd
	;;
esac
# Python modules with C code build with the system compiler, whatever compiler Python was built with.
export CC=gcc CXX=g++

step "Installing the Rust compiler"
# LINDA's crates need a newer rustc than the distributions ship.
export RUSTUP_HOME=/opt/rust/rustup CARGO_HOME=/opt/rust/cargo
if [ ! -x "$CARGO_HOME/bin/rustup" ]; then
	curl --proto '=https' --tlsv1.2 -sSf https://sh.rustup.rs -o /tmp/rustup-init.sh
	sh /tmp/rustup-init.sh -y --no-modify-path --profile minimal --default-toolchain stable
	rm -f /tmp/rustup-init.sh
else
	"$CARGO_HOME/bin/rustup" update stable
fi
export PATH="$CARGO_HOME/bin:$PATH"
rustc --version

step "Downloading LINDA's source"
if [ -d "$SRC/.git" ]; then
	git -C "$SRC" pull --ff-only
else
	git clone --depth 1 "$REPO" "$SRC"
fi
# A given commit (tools/linda-build: every distribution's build from the same source).
if [ -n "${LINDA_COMMIT:-}" ]; then
	git -C "$SRC" fetch --depth 1 origin "$LINDA_COMMIT"
	git -C "$SRC" checkout -q FETCH_HEAD
fi

step "Setting up Python for LINDA"
case "$DISTRO" in
debian)
	# PyGObject comes from Debian (python3-gi).
	PYTHON=python3
	SYSTEM_SITE=--system-site-packages
	;;
fedora)
	PYTHON=python3.13
	SYSTEM_SITE=
	;;
*)
	# python-build-standalone's Python 3.13, which uv checks against its own hashes.
	python3 -m venv /opt/uv-tool
	/opt/uv-tool/bin/pip install --upgrade uv
	/opt/uv-tool/bin/uv python install 3.13 --install-dir /opt/python
	PYTHON=$(ls -d /opt/python/cpython-3.13*/bin/python3.13 | head -1)
	SYSTEM_SITE=
	;;
esac
"$PYTHON" --version
# An environment of another Python version can't be reused.
if [ -x "$VENV/bin/python3" ] && ! "$VENV/bin/python3" -c 'import sys; sys.exit(sys.version_info[:2] != (3, 13))'; then
	rm -rf "$VENV"
fi
"$PYTHON" -m venv $SYSTEM_SITE "$VENV"
"$VENV/bin/pip" install --upgrade pip
[ "$DISTRO" != debian ] && "$VENV/bin/pip" install PyGObject pycairo
# Debian: in the environment, ahead of python3-wxgtk4.0 in the system's site-packages.
if ! "$VENV/bin/python3" -c "import wx, sys; sys.exit(wx.__version__ != '$WXPYTHON_VERSION')" 2>/dev/null; then
	echo "== Install wxPython $WXPYTHON_VERSION"
	if [ -n "${LINDECK_WXPYTHON_WHEEL:-}" ]; then
		"$VENV/bin/pip" install "$LINDECK_WXPYTHON_WHEEL"
	else
		curl -fL --retry 3 -o "/tmp/$WXPYTHON_WHEEL" "$WXPYTHON_WHEEL_URL"
		echo "$WXPYTHON_WHEEL_SHA256  /tmp/$WXPYTHON_WHEEL" | sha256sum -c -
		"$VENV/bin/pip" install "/tmp/$WXPYTHON_WHEEL"
		rm -f "/tmp/$WXPYTHON_WHEEL"
	fi
fi
"$VENV/bin/python3" - "$SRC/pyproject.toml" >/tmp/linda-requirements.txt <<'PY'
import sys, tomllib
deps = tomllib.load(open(sys.argv[1], "rb"))["project"]["dependencies"]
print("\n".join(d for d in deps if not d.lower().startswith("wxpython")))
PY
"$VENV/bin/pip" install -r /tmp/linda-requirements.txt xkbcommon python-xlib
SITE=$("$VENV/bin/python3" -c 'import sysconfig; print(sysconfig.get_paths()["purelib"])')
if [ "$DISTRO" != debian ]; then
	# liblouis's Python module (ctypes, no compiled code) from the distribution's Python, so it
	# matches the installed liblouis.
	LOUIS=$(python3 -c 'import louis, os; print(os.path.dirname(louis.__file__))')
	rm -rf "$SITE/louis"
	cp -r "$LOUIS" "$SITE/louis"
fi
install -m 644 /run/lindeck/distro/lindeck_glib_compat.py "$SITE/"
echo "import lindeck_glib_compat" >"$SITE/lindeck_glib_compat.pth"

step "Building LINDA"
# eSpeak NG: Debian and Ubuntu use a multiarch folder, Fedora lib64, Arch Linux lib.
ESPEAK_LIB= ESPEAK_DATA=
for d in /usr/lib/aarch64-linux-gnu /usr/lib64 /usr/lib; do
	[ -e "$d/libespeak-ng.so.1" ] && { ESPEAK_LIB=$d/libespeak-ng.so.1; break; }
done
for d in /usr/lib/aarch64-linux-gnu/espeak-ng-data /usr/share/espeak-ng-data /usr/lib/espeak-ng-data; do
	[ -d "$d" ] && { ESPEAK_DATA=$d; break; }
done
[ -n "$ESPEAK_LIB" ] && [ -n "$ESPEAK_DATA" ] || { echo "eSpeak NG not found"; exit 1; }
cd "$SRC"
# LINDA's build runs Cargo offline, with the crates engine/Cargo.lock names in Cargo's cache.
cargo fetch --locked --manifest-path engine/Cargo.toml
rm -rf build-lindeck
PATH="$VENV/bin:$PATH" meson setup build-lindeck --prefix=/opt/linda \
	-Ddoc_languages=en \
	-Despeak_library="$ESPEAK_LIB" \
	-Despeak_data="$ESPEAK_DATA" \
	-Dlouis_tables=/usr/share/liblouis/tables
PATH="$VENV/bin:$PATH" meson compile -C build-lindeck
PATH="$VENV/bin:$PATH" meson install -C build-lindeck
# Each build starts from an empty build folder: about 650 MB not kept after the install.
rm -rf build-lindeck

step "Installing LINDA"
bash /run/lindeck/distro/wrap-linda.sh

ls -l /opt/linda/bin
