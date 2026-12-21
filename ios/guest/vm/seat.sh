#!/bin/bash
# The seat of Wayland desktops in LinDeck's VM, as VirtualSeat.java is on Android: the display is
# virtio-gpu (/dev/dri/card0), the pointer the virtio tablet, the keyboard LinDeck Keyboard (uinput,
# lindeck-agent). The compositor's libinput finds them through udev: systemd-udevd, which systemd
# installations run already; here it is installed when missing and started. Runs as root.
set -u
# The devices for the Linux user, as the seat's devices are the app's on Android: the groups of
# /dev/dri and /dev/input (lindeck-agent reads /etc/group for each program it starts).
seat_access() {
	local g
	for g in input video render; do
		getent group "$g" >/dev/null && usermod -aG "$g" user 2>/dev/null
	done
	chmod 0666 /dev/dri/* /dev/input/event* 2>/dev/null
	return 0
}
if pgrep -x systemd-udevd >/dev/null; then
	seat_access
	exit 0
fi
find_udevd() {
	local p
	for p in /usr/lib/systemd/systemd-udevd /lib/systemd/systemd-udevd /usr/bin/udevd /sbin/udevd; do
		[ -x "$p" ] && { echo "$p"; return 0; }
	done
	return 1
}
if ! udevd=$(find_udevd); then
	. /run/lindeck/distro/distro.sh
	echo "Installing udev"
	case "$DISTRO" in
	debian | ubuntu) pkg_install udev ;;
	fedora) pkg_install systemd-udev ;;
	arch) pkg_install systemd ;;
	gentoo) emerge --noreplace sys-apps/systemd-utils ;;
	esac
	udevd=$(find_udevd) || { echo "No systemd-udevd"; exit 1; }
fi
"$udevd" --daemon
udevadm trigger --action=add
udevadm settle --timeout=10
seat_access
