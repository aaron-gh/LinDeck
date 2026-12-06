#!/bin/bash
# Removes what only building LINDA needs: its source and build folder, the Rust toolchain and the
# build-only packages. LINDA in /opt/linda keeps working; build-linda.sh fetches all of it again.
set -u
export DEBIAN_FRONTEND=noninteractive
echo "== Remove LINDA build files"
before=$(du -sk /opt /usr 2>/dev/null | awk '{s+=$1} END {print s}')
rm -rf /opt/linda-src /opt/rust
# Libraries LINDA uses at run time stay installed when the -dev packages go.
for p in libpipewire-0.3-0t64 liblouis20 liblouis-data libespeak-ng1 libicu76 libgtk-3-0t64 \
	librsvg2-2 libxkbcommon0 python3-wxgtk4.0 python3-gi python3-xlib; do
	dpkg -s "$p" >/dev/null 2>&1 && apt-mark manual "$p" >/dev/null
done
apt-get purge -y --autoremove build-essential meson ninja-build pkg-config libpipewire-0.3-dev \
	libgtk-3-dev librsvg2-dev libicu-dev liblouis-dev libespeak-ng-dev libgirepository-2.0-dev \
	libcairo2-dev libdbus-1-dev libffi-dev libxkbcommon-dev libclang-dev python3-dev unicode-cldr-core
apt-get clean
after=$(du -sk /opt /usr 2>/dev/null | awk '{s+=$1} END {print s}')
echo "Freed $(( (before - after) / 1024 )) MB"
