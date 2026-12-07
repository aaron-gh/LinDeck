#!/bin/bash
# Builds a wxPython wheel for Python 3.13 on aarch64 Linux, which LINDA needs and PyPI doesn't have.
# build-linda.sh installs it on Ubuntu, Fedora and Arch Linux, which have a later Python; Debian 13
# has wxPython for Python 3.13 as a package.
#
# Runs as root in a debian:trixie arm64 container: Debian 13's glibc (2.41) is older than the other
# distributions'. wxWidgets is built into the wheel, with its own JPEG, PNG and TIFF code, since those
# libraries' sonames differ between distributions. GTK, WebKitGTK and GStreamer come from the system:
# LINDA also loads GTK through PyGObject, and two copies of GTK in one process conflict.
#
# Usage: build.sh OUTPUT_DIR. Writes the wheel and its .sha256 file there.
set -euo pipefail
OUT=$(realpath "${1:?output directory}")
VERSION=4.2.5
SHA256=44e836d1bccd99c38790bb034b6ecf70d9060f6734320560f7c4b0d006144793
URL=https://files.pythonhosted.org/packages/22/43/81657a6b126ffc19163500a8184d683cec08eb4e1d06905cd0c371c702d0/wxpython-$VERSION.tar.gz
export DEBIAN_FRONTEND=noninteractive

apt-get update
apt-get install -y --no-install-recommends build-essential pkg-config curl ca-certificates gettext \
	python3.13 python3.13-dev python3.13-venv \
	libgtk-3-dev libwebkit2gtk-4.1-dev libgstreamer1.0-dev libgstreamer-plugins-base1.0-dev \
	libnotify-dev libsecret-1-dev libcurl4-openssl-dev libsm-dev libxtst-dev libexpat1-dev zlib1g-dev

WORK=$(mktemp -d)
curl -fL --retry 3 -o "$WORK/wxpython.tar.gz" "$URL"
echo "$SHA256  $WORK/wxpython.tar.gz" | sha256sum -c -
tar -xzf "$WORK/wxpython.tar.gz" -C "$WORK"
cd "$WORK/wxpython-$VERSION"

# wxWidgets' configure options: build.py has no option for them.
python3.13 - <<'PY'
path = "buildtools/build_wxwidgets.py"
s = open(path).read()
old = 'wxpy_configure_opts.append("--with-sdl")'
assert old in s
s = s.replace(old, 'wxpy_configure_opts.extend(["--without-sdl", "--without-libmspack", '
	'"--with-libjpeg=builtin", "--with-libpng=builtin", "--with-libtiff=builtin"])')
open(path, "w").write(s)
PY

python3.13 -m venv "$WORK/venv"
"$WORK/venv/bin/pip" install -r requirements/install.txt -r requirements/devel.txt
# The built-in libtiff would use LERC, whose headers libtiff-dev installs, without wxWidgets linking
# liblerc: autoconf's cached result for its header turns it off.
ac_cv_header_Lerc_c_api_h=no "$WORK/venv/bin/python" build.py build --gtk3 --release --jobs="$(nproc)"
strip --strip-unneeded wx/*.so wx/*.so.*
"$WORK/venv/bin/python" build.py bdist_wheel --gtk3 --release

install -d "$OUT"
for wheel in dist/wxPython-$VERSION-cp313-*.whl dist/wxpython-$VERSION-cp313-*.whl; do
	[ -f "$wheel" ] || continue
	cp "$wheel" "$OUT/"
	(cd "$OUT" && sha256sum "$(basename "$wheel")" >"$(basename "$wheel").sha256")
done
ls -l "$OUT"
