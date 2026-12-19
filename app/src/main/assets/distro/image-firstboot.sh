#!/bin/bash
# First session start of an installation from LinDeck's Arch Linux ARM image (the lindeck-os
# repository): makes what
# each phone has its own of, which the image leaves out. Runs as root. Removes its marker when done.
set -euo pipefail
MARKER=/var/lib/lindeck/image-firstboot
[ -e "$MARKER" ] || exit 0
echo "== Set up pacman's keyring"
pacman-key --init
pacman-key --populate archlinuxarm
dbus-uuidgen >/etc/machine-id
rm -f "$MARKER"
