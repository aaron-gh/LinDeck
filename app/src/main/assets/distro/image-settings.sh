#!/bin/bash
# Settings of LinDeck's Arch Linux ARM image (tools/image): its build runs this, and LinDeck runs it at
# session start in installations from an image without them. Runs as root. Safe to run again.
# Windows shortcuts: defaults in dconf's system database (windows-keys.dconf), which users' own
# settings replace, and the Windows key alone opening the main menu (keyinject.py).
set -euo pipefail
install -d /etc/dconf/profile /etc/dconf/db/local.d /etc/lindeck
printf 'user-db:user\nsystem-db:local\n' >/etc/dconf/profile/user
install -m 644 /run/lindeck/distro/windows-keys.dconf /etc/dconf/db/local.d/50-lindeck-windows-keys
dconf update
: >/etc/lindeck/super-opens-menu
echo "Windows shortcuts set up"
