#!/bin/bash
# Set Up LinDeck's Session (Arch Linux ARM and Gentoo): LinDeck's session with the desktop and the
# programs the user installed. Installs no packages: lists the programs that are missing, and
# installs the session scripts (which make the app offer Start) once none are. Runs as root.
set -uo pipefail
. /run/lindeck/distro/distro.sh
# NixOS: LinDeck's NixOS module with the session's programs.
[ "$DISTRO" = nixos ] && exec bash /run/lindeck/distro/nixos-setup.sh session
# desktop_installed, DESKTOP_IDS.
. /run/lindeck/distro/desktops.sh
# lindeck_user, lindeck_display_sound, lindeck_helpers.
. /run/lindeck/distro/session-base.sh
# The app reads this number before the script runs (SessionService.scriptSteps).
steps 4

step "Creating the Linux user"
lindeck_user

step "Setting up the display and sound"
lindeck_display_sound

step "Checking the programs the session needs"
missing=()
# need COMMAND ARCH_PACKAGE GENTOO_PACKAGE
need() {
	command -v "$1" >/dev/null 2>&1 && return
	case "$DISTRO" in
	arch) missing+=("$2") ;;
	gentoo) missing+=("$3") ;;
	*) missing+=("$1") ;;
	esac
}
need Xvnc tigervnc 'net-misc/tigervnc (USE=server)'
need xkbcomp xorg-xkbcomp x11-apps/xkbcomp
need xauth xorg-xauth x11-apps/xauth
need mcookie util-linux sys-apps/util-linux
need xdpyinfo xorg-xdpyinfo x11-apps/xdpyinfo
need setxkbmap xorg-setxkbmap x11-apps/setxkbmap
need dbus-run-session dbus sys-apps/dbus
need python3 python dev-lang/python
# keyinject.py types the keys from Android with XTest.
if command -v python3 >/dev/null 2>&1 && ! python3 -c 'import Xlib' 2>/dev/null; then
	case "$DISTRO" in
	arch) missing+=(python-xlib) ;;
	gentoo) missing+=(dev-python/python-xlib) ;;
	*) missing+=("Python Xlib") ;;
	esac
fi

desktop=
for id in $DESKTOP_IDS custom; do
	if HOME=/home/user desktop_installed "$id"; then
		desktop=$id
		break
	fi
done
if [ -n "$desktop" ]; then
	echo "Desktop: $desktop"
else
	echo "No desktop is installed. LinDeck starts MATE, Xfce, LXQt, i3, GNOME Flashback or Plasma (X11),"
	echo "or another desktop from /home/user/.xsession, an executable file that starts it."
fi
if ! command -v orca >/dev/null 2>&1 && [ ! -x /opt/linda/bin/linda ]; then
	case "$DISTRO" in
	gentoo) echo "No screen reader: install app-accessibility/orca for speech." ;;
	*) echo "No screen reader: install orca for speech." ;;
	esac
fi

if [ ${#missing[@]} -gt 0 ] || [ -z "$desktop" ]; then
	if [ ${#missing[@]} -gt 0 ]; then
		echo "Missing packages: ${missing[*]}"
		case "$DISTRO" in
		arch) echo "Install them in Terminal: pacman -S ${missing[*]}" ;;
		gentoo) echo "Install them in Terminal with emerge." ;;
		esac
	fi
	echo "Then choose Set Up LinDeck's Session again."
	exit 1
fi

step "Installing the LinDeck helpers"
lindeck_helpers
echo "LinDeck's session is set up. Start it in the app."
