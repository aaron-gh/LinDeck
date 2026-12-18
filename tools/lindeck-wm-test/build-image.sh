#!/bin/bash
# Builds the Docker image lindeck-wmtest that run.sh uses: Arch Linux ARM (aarch64, the image's
# distribution) with Xvfb, xdotool, AT-SPI, python-xlib, PyGObject, VTE and the archive tools, without
# MATE, as the image.
# Needs Docker on an arm64 host (Apple Silicon with Colima, or an arm64 Linux machine).
set -euo pipefail
WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT
curl -fsSL --retry 3 -o "$WORK/arch.tar.gz" http://fl.us.mirror.archlinuxarm.org/os/ArchLinuxARM-aarch64-latest.tar.gz
docker import "$WORK/arch.tar.gz" lindeck-wmtest-base:latest
docker rm -f wmtest-setup >/dev/null 2>&1 || true
docker run --name wmtest-setup lindeck-wmtest-base:latest bash -c '
sed -i -e "s/^DownloadUser/#DownloadUser/" -e "s/^CheckSpace/#CheckSpace/" /etc/pacman.conf
pacman-key --init >/dev/null && pacman-key --populate archlinuxarm >/dev/null
pacman -Syu --noconfirm --needed xorg-server-xvfb xorg-xauth xorg-xprop xorg-xwininfo xdotool python python-xlib \
	python-gobject python-cairo python-atspi python-dbus gtk3 vte3 at-spi2-core dbus xorg-fonts-misc xterm ttf-dejavu \
	librsvg adwaita-icon-theme gvfs 7zip unrar libarchive lz4 lzip zstd pavucontrol
pacman -Scc --noconfirm >/dev/null'
docker commit wmtest-setup lindeck-wmtest:latest
docker rm wmtest-setup
