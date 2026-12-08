#!/bin/bash
# Install LINDA: downloads LINDA built for this distribution (tools/linda-build, published in LinDeck's
# "linda" release) instead of building it on the phone, with the distribution packages it needs.
# Runs as root. Safe to run again: it replaces /opt/linda with the current build.
#   LINDECK_LINDA_MANIFEST: the list of builds, a URL or a file, with the archives beside it (default:
#   the "linda" release's).
#   LINDECK_LINDA_ARCHIVE: an archive to install instead of the download.
set -euo pipefail
. /run/lindeck/distro/distro.sh
steps 4
MANIFEST=${LINDECK_LINDA_MANIFEST:-https://github.com/aaron-gh/LinDeck/releases/download/linda/linda.json}
. /etc/os-release
KEY=$ID-${VERSION_ID:-}
DOWNLOAD=

step "Downloading LINDA"
if [ -n "${LINDECK_LINDA_ARCHIVE:-}" ]; then
	ARCHIVE=$LINDECK_LINDA_ARCHIVE
else
	case "$MANIFEST" in
	http*) curl -fsSL --retry 3 -o /tmp/linda.json "$MANIFEST" ;;
	*) cp "$MANIFEST" /tmp/linda.json ;;
	esac
	# FILE SHA256 COMMIT of this distribution's build.
	ENTRY=$(python3 - "$KEY" <<'PY'
import json, sys
builds = json.load(open("/tmp/linda.json"))["builds"]
b = builds.get(sys.argv[1])
if b:
    print(b["file"], b["sha256"], b["commit"])
PY
)
	if [ -z "$ENTRY" ]; then
		echo "There is no LINDA build for $PRETTY_NAME. Build LINDA builds it on the phone."
		exit 1
	fi
	read -r FILE SHA256 COMMIT <<<"$ENTRY"
	echo "LINDA $COMMIT for $PRETTY_NAME"
	ARCHIVE=/tmp/$FILE
	DOWNLOAD=$ARCHIVE
	case "$MANIFEST" in
	http*) curl -fL --retry 3 -o "$ARCHIVE" "${MANIFEST%/*}/$FILE" ;;
	*) cp "${MANIFEST%/*}/$FILE" "$ARCHIVE" ;;
	esac
	echo "$SHA256  $ARCHIVE" | sha256sum -c -
fi

step "Installing LINDA's packages"
tar -xzOf "$ARCHIVE" opt/linda/share/lindeck/runtime-packages >/tmp/linda-runtime-packages
# shellcheck disable=SC2046
pkg_install $(cat /tmp/linda-runtime-packages)

step "Installing LINDA"
rm -rf /opt/linda /opt/linda-venv
# The standalone Python 3.13 the build used, on distributions whose Python is newer.
if tar -tzf "$ARCHIVE" opt/python >/dev/null 2>&1; then
	rm -rf /opt/python
fi
tar -C / -xzf "$ARCHIVE"
bash /run/lindeck/distro/wrap-linda.sh
[ -z "$DOWNLOAD" ] || rm -f "$DOWNLOAD"

step "Checking LINDA"
MISSING=$(find /opt/linda /opt/linda-venv -type f -name '*.so*' -exec ldd {} + 2>/dev/null |
	awk '/not found/ {print $1}' | sort -u | tr '\n' ' ')
if [ -n "$MISSING" ] || ! /opt/linda-venv/bin/python3 -c 'import wx, gi' 2>/dev/null; then
	echo "LINDA's build doesn't match this installation${MISSING:+ (missing: $MISSING)}."
	echo "Update the distribution's packages and try again, or choose Build LINDA."
	exit 1
fi
sed -n 's/^commit=/LINDA commit /p' /opt/linda/share/lindeck/build-info
echo "LINDA is installed."
