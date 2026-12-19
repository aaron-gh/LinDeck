#!/bin/bash
# Settings of LinDeck's earlier Arch Linux ARM images (built by tools/image/build.sh until LinDeck OS,
# the lindeck-os repository's image, replaced them): LinDeck runs it at session start in installations
# from an image with an earlier version of it (SessionService: IMAGE_SETTINGS_VERSION,
# /etc/lindeck/image-settings). LinDeck OS is built as version 3 leaves an installation and writes 3.
# Runs as root. Safe to run again; changes nothing in the user's home folder.
# 1: Windows shortcuts for MATE (dconf), and the Windows key alone opening MATE's menu (keyinject.py).
# 2: LinDeck Classic (lindeck-wm-setup.sh; with the lindeck-classic package it does nothing): the image's
#    desktop from then on (Settings.desktop).
# 3: No MATE: LinDeck Classic's own programs replace MATE's, whose packages are removed, with what was
#    installed for them alone. Nothing is downloaded: what LinDeck Classic needs was already installed.
set -euo pipefail
VERSION=3
install -d /etc/lindeck
# Version 1's settings, for MATE.
rm -f /etc/dconf/db/local.d/50-lindeck-windows-keys /etc/lindeck/super-opens-menu
command -v dconf >/dev/null && dconf update 2>/dev/null || true
bash /run/lindeck/distro/lindeck-wm-setup.sh
if command -v pacman >/dev/null; then
	# What LinDeck Classic uses stays, also where only MATE's packages had brought it in.
	keep=""
	for p in vte3 python-cairo python-gobject python-xlib gtk3 gvfs libpulse adwaita-icon-theme librsvg 7zip \
		libarchive zstd xdg-user-dirs xdg-utils dconf pavucontrol; do
		pacman -Q "$p" >/dev/null 2>&1 && keep="$keep $p"
	done
	[ -n "$keep" ] && pacman -D --asexplicit $keep >/dev/null
	mate=$(pacman -Qq | grep -E '^(mate-.*|marco|caja|caja-.*|python-caja|pluma|pluma-.*|atril|engrampa|eom|mozo|libmate.*)$' || true)
	if [ -n "$mate" ]; then
		echo "Removing MATE: $(echo $mate)"
		# -u: a package another one still needs (something installed later) stays.
		pacman -Rnsu --noconfirm $mate || echo "Some MATE packages are still needed and stay"
	fi
fi
echo "$VERSION" >/etc/lindeck/image-settings
