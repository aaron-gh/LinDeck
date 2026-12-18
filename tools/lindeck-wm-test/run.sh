#!/bin/bash
# Runs lindeck-wm's tests (test.py) in an Arch Linux ARM container with Xvfb, AT-SPI and MATE's
# applications (image lindeck-wmtest, README.md). The files go in through tar: Colima shares only
# the home folder. Usage: run.sh [test name filters]
set -euo pipefail
HERE=$(cd "$(dirname "$0")" && pwd)
DISTRO=$(cd "$HERE/../../app/src/main/assets/distro" && pwd)
# One container for files and run: the tests are copied with the scripts.
tmp=$(mktemp -d)
mkdir -p "$tmp/distro" "$tmp/test"
cp -R "$DISTRO/lindeckwm" "$DISTRO"/lindeck-*.py "$DISTRO"/lindeck-wm-setup.sh "$DISTRO"/desktops.sh "$DISTRO"/distro.sh "$tmp/distro/"
cp "$HERE"/*.py "$HERE"/*.sh "$tmp/test/"
rm -rf "$tmp/distro/lindeckwm/__pycache__"
COPYFILE_DISABLE=1 tar --no-xattrs -C "$tmp" -cf - distro test | docker run --rm -i -e SHOTS="${SHOTS:-}" lindeck-wmtest bash -c '
mkdir -p /run/lindeck && tar -C /tmp -xf - && mv /tmp/distro /run/lindeck/distro && mv /tmp/test /test
exec bash /test/inside.sh "$@"' bash "$@" | tee /tmp/lindeck-wm-test.out | grep -v "^SHOT "
# Screenshots (SHOTS=1): tools/lindeck-wm-test/shots/NAME.png
if [ -n "${SHOTS:-}" ]; then
	mkdir -p "$HERE/shots"
	grep "^SHOT " /tmp/lindeck-wm-test.out | while read -r _ name data; do echo "$data" | base64 -d >"$HERE/shots/$name.png"; done
fi
rm -rf "$tmp"
