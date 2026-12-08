#!/bin/bash
# Builds LINDA for a distribution, for Install LINDA (install-linda.sh) to download instead of building
# it on the phone. Runs as root in the distribution's arm64 container (debian:trixie, ubuntu:resolute,
# fedora:45), with LinDeck's own build-linda.sh, so the result is what Build LINDA makes there.
#
# The archive holds /opt/linda, /opt/linda-venv and, where build-linda.sh installs it, /opt/python. It
# lists the distribution packages LINDA needs at run time in /opt/linda/share/lindeck/runtime-packages:
# the owners of the libraries its programs and Python modules link to, of the GObject typelibs, eSpeak
# NG's data, liblouis's tables, and of the Python and Python modules it uses from the distribution.
#
# Usage: build.sh OUTPUT_DIR. LINDA_COMMIT builds that commit of LINDA instead of the newest. Writes
# linda-<ID>-<VERSION_ID>-aarch64.tar.gz and a .json file with its size, SHA-256 and LINDA's commit.
set -euo pipefail
OUT=$(realpath -m "${1:?output directory}")
HERE=$(cd "$(dirname "$0")" && pwd)
ASSETS=$(cd "$HERE/../../app/src/main/assets/distro" && pwd)

# build-linda.sh and the scripts it uses, where LinDeck puts them.
mkdir -p /run/lindeck
ln -sfn "$ASSETS" /run/lindeck/distro
. /run/lindeck/distro/distro.sh
. /etc/os-release
NAME_VERSION="$ID-$VERSION_ID"

# What a LinDeck desktop has for LINDA (setup.sh, and Orca's dependencies): Python, its GObject, AT-SPI,
# wxPython and liblouis modules, eSpeak NG, and the downloaders for the build.
pkg_refresh
case "$DISTRO" in
debian | ubuntu)
	pkg_install ca-certificates curl git python3 python3-venv python3-dev python3-pip python3-xlib python3-gi \
		gir1.2-atspi-2.0 python3-pyatspi python3-wxgtk4.0 python3-dbus python3-brlapi python3-louis espeak-ng \
		at-spi2-core
	;;
fedora)
	pkg_install ca-certificates curl git-core python3 python3-devel python3-pip python3-xlib python3-gobject \
		gobject-introspection python3-pyatspi python3-wxpython4 python3-dbus python3-brlapi python3-louis \
		espeak-ng at-spi2-core
	;;
*)
	echo "No LINDA build for $DISTRO"
	exit 1
	;;
esac

bash /run/lindeck/distro/build-linda.sh
COMMIT=$(git -C /opt/linda-src rev-parse HEAD)

# The package that owns a file, or nothing for files no package owns.
owner() {
	local f
	f=$(realpath "$1") || return 0
	case "$DISTRO" in
	debian | ubuntu)
		# usrmerge: dpkg may know the file by its /lib or its /usr/lib path.
		{ dpkg -S "$f" 2>/dev/null || dpkg -S "${f#/usr}" 2>/dev/null; } | head -1 | cut -d: -f1 || true
		;;
	fedora) rpm -qf --qf '%{NAME}\n' "$f" 2>/dev/null | head -1 || true ;;
	esac
}

DIRS="/opt/linda /opt/linda-venv"
[ -d /opt/python ] && DIRS="$DIRS /opt/python"
{
	# Libraries of LINDA's programs and compiled modules.
	python3 - $DIRS <<'PY' | xargs -r ldd 2>/dev/null | awk '/=> \// {print $3}' | grep -v '^/opt/' | sort -u |
import os, sys
for top in sys.argv[1:]:
    for root, dirs, files in os.walk(top):
        for name in files:
            path = os.path.join(root, name)
            if os.path.islink(path) or not os.path.isfile(path):
                continue
            with open(path, "rb") as f:
                if f.read(4) == b"\x7fELF":
                    print(path)
PY
		while read -r lib; do owner "$lib"; done
	# GObject typelibs (LINDA uses Atspi, Gdk, GdkX11, Gio and Gtk, which need others).
	for t in /usr/lib*/girepository-1.0/*.typelib /usr/lib/*/girepository-1.0/*.typelib; do
		[ -e "$t" ] && owner "$t"
	done
	# eSpeak NG, which LINDA loads by its path, and the speech and braille data.
	for d in /usr/lib/aarch64-linux-gnu/libespeak-ng.so.1 /usr/lib64/libespeak-ng.so.1 /usr/lib/libespeak-ng.so.1 \
		/usr/lib/aarch64-linux-gnu/espeak-ng-data /usr/share/espeak-ng-data /usr/lib/espeak-ng-data \
		/usr/share/liblouis/tables; do
		[ -e "$d" ] && owner "$d"
	done
	# Python itself and its standard library, and the modules LINDA imports from the distribution.
	owner "$(readlink -f /opt/linda-venv/bin/python3)"
	owner "$(/opt/linda-venv/bin/python3 -c 'import os; print(os.__file__)')"
	/opt/linda-venv/bin/python3 - <<'PY' | while read -r f; do owner "$f"; done
import importlib
for name in ("wx", "gi", "cairo", "louis", "Xlib", "dbus", "brlapi", "pyatspi"):
    try:
        module = importlib.import_module(name)
    except Exception:
        continue
    path = getattr(module, "__file__", None) or ""
    if path and not path.startswith("/opt/"):
        print(path)
PY
} | grep -v -E '^$|-dev(el)?$' | sort -u >/tmp/runtime-packages

install -d /opt/linda/share/lindeck
cp /tmp/runtime-packages /opt/linda/share/lindeck/runtime-packages
printf 'commit=%s\ndistribution=%s\nbuilt=%s\n' "$COMMIT" "$NAME_VERSION" "$(date -u +%Y-%m-%d)" \
	>/opt/linda/share/lindeck/build-info
echo "Runtime packages: $(tr '\n' ' ' </tmp/runtime-packages)"

install -d "$OUT"
FILE=linda-$NAME_VERSION-aarch64.tar.gz
tar -C / -czf "$OUT/$FILE" ${DIRS//\/opt/opt}
SHA=$(sha256sum "$OUT/$FILE" | cut -d' ' -f1)
SIZE=$(stat -c %s "$OUT/$FILE")
printf '{"distribution": "%s", "file": "%s", "sha256": "%s", "size": %s, "commit": "%s"}\n' \
	"$NAME_VERSION" "$FILE" "$SHA" "$SIZE" "$COMMIT" >"$OUT/linda-$NAME_VERSION.json"
ls -l "$OUT"
