#!/bin/bash
# Puts LinDeck's wrapper in place of /opt/linda/bin/linda after each LINDA build. Runs as root.
set -e
BIN=/opt/linda/bin
[ -f "$BIN/linda" ] || exit 0
if ! grep -q "Installed by LinDeck" "$BIN/linda"; then
	mv "$BIN/linda" "$BIN/linda.real"
fi
install -m 755 /run/lindeck/distro/linda-wrapper.sh "$BIN/linda"
echo "LINDA wrapper installed"
