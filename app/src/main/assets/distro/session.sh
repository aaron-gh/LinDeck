#!/bin/bash
# Starts the X server and the desktop. Runs as user inside proot. On LinDeck's seat
# (LINDECK_SEAT=1, VirtualSeat.java) a Wayland desktop is the display server: no X server here.
set -u
export USER=user LOGNAME=user HOME=/home/user SHELL=/bin/bash
export DISPLAY=:1 XDG_RUNTIME_DIR=/tmp/runtime-user XDG_SESSION_TYPE=x11
if [ "${LINDECK_SEAT:-}" = 1 ]; then
	unset DISPLAY
	export XDG_SESSION_TYPE=wayland
fi
export PULSE_SERVER=unix:/run/lindeck/pulse.sock
# Locale set with update-locale or dpkg-reconfigure locales (/etc/default/locale), or in
# /etc/locale.conf (Fedora, Arch Linux); LinDeck starts proot with LANG=C.UTF-8.
unset LANG
set -a
[ -r /etc/locale.conf ] && . /etc/locale.conf
[ -r /etc/default/locale ] && . /etc/default/locale
set +a
export LANG=${LANG:-en_US.UTF-8}
cd "$HOME"
mkdir -p -m 700 "$XDG_RUNTIME_DIR"
# The session files of LinDeck's logind (lindeck-logind.py) from an earlier session: in proot
# installations, with their folders programs take systemd-logind to be running. In gVisor
# installations the folders are sandbox-setup.sh's; hybrid installations have systemd's own.
case "${LINDECK_MODE:-}" in
hybrid) ;;
gvisor) rm -f /run/systemd/seats/* /run/systemd/sessions/* /run/systemd/users/* 2>/dev/null ;;
*) rm -rf /run/systemd/seats /run/systemd/sessions /run/systemd/users 2>/dev/null ;;
esac
[ "${LINDECK_X_SERVER:-}" = lorie ] || rm -f /tmp/.X1-lock /tmp/.X11-unix/X1 /run/lindeck/vnc.sock
# /tmp is in app storage and may be cleared; the X server (not root here) cannot create these.
mkdir -p /tmp/.X11-unix /tmp/.ICE-unix && chmod 1777 /tmp/.X11-unix /tmp/.ICE-unix 2>/dev/null

# gVisor installations: descriptors don't pass between the sandbox and LinDeck's X server, so
# DRI3 can't share buffers with it (and Mesa's DRI3 start hangs there); OpenGL draws through the X
# protocol instead, with the processor.
[ "${LINDECK_MODE:-}" = gvisor ] && [ "${LINDECK_X_SERVER:-}" = lorie ] && export LIBGL_DRI3_DISABLE=1 LIBGL_ALWAYS_SOFTWARE=1
# Without a Vulkan driver, Mesa falls back to Zink (OpenGL on Vulkan) for DRI3, which can hang as it
# starts (GTK programs, mate-session): OpenGL with the processor from the start.
vulkan_driver() {
	local f
	for f in /usr/share/vulkan/icd.d/*.json /usr/local/share/vulkan/icd.d/*.json /etc/vulkan/icd.d/*.json; do
		[ -e "$f" ] && return 0
	done
	return 1
}
[ "${LINDECK_X_SERVER:-}" = lorie ] && ! vulkan_driver && export LIBGL_ALWAYS_SOFTWARE=1

XPID=
if [ "${LINDECK_SEAT:-}" = 1 ]; then
	:
elif [ "${LINDECK_X_SERVER:-}" = lorie ]; then
	# LinDeck started its X server (XServer.java) with the cookie in ~/.Xauthority.
	if ! xdpyinfo >/dev/null 2>&1; then
		echo "The X server isn't reachable"
		exit 1
	fi
else
	# Cookie authentication: the abstract X socket is reachable from other Android apps.
	touch "$HOME/.Xauthority"
	xauth -f "$HOME/.Xauthority" add :1 . "$(mcookie)"

	# Display over a Unix socket in LinDeck's private directory only; no TCP port. LinDeck's clipboard
	# sync uses the same socket: the CLIPBOARD selection only, not PRIMARY (selected text).
	Xvnc :1 -auth "$HOME/.Xauthority" -nolisten tcp -nolisten local \
		-geometry "${LINDECK_GEOMETRY:-1920x1080}" -depth 24 \
		-rfbport -1 -rfbunixpath /run/lindeck/vnc.sock -SecurityTypes None -AlwaysShared \
		-SendPrimary=0 &
	XPID=$!
	for _ in $(seq 100); do
		[ -S /tmp/.X11-unix/X1 ] && break
		sleep 0.1
	done
	if ! xdpyinfo >/dev/null 2>&1; then
		echo "Xvnc failed to start"
		exit 1
	fi
fi
# LinDeck's Keyboard layout setting; empty: from the locale.
. /run/lindeck/distro/xkb-layout.sh
[ -n "${LINDECK_XKB_LAYOUT:-}" ] || LINDECK_XKB_LAYOUT=$(xkb_layout_for_locale "${LC_ALL:-$LANG}")
echo "Keyboard layout: $LINDECK_XKB_LAYOUT"
if [ "${LINDECK_SEAT:-}" = 1 ]; then
	# For the compositor: Sway and KWin take libxkbcommon's defaults; desktops.sh sets GNOME's.
	export XKB_DEFAULT_LAYOUT=$LINDECK_XKB_LAYOUT
	[ -n "${LINDECK_XKB_VARIANT:-}" ] && export XKB_DEFAULT_VARIANT=$LINDECK_XKB_VARIANT
else
	setxkbmap -layout "$LINDECK_XKB_LAYOUT" ${LINDECK_XKB_VARIANT:+-variant "$LINDECK_XKB_VARIANT"}
fi

# Device storage (with All files access): a bookmark in file managers and GTK file dialogs.
if [ -n "${LINDECK_STORAGE:-}" ]; then
	BOOKMARKS=$HOME/.config/gtk-3.0/bookmarks
	mkdir -p "${BOOKMARKS%/*}"
	grep -qs "^file://$LINDECK_STORAGE " "$BOOKMARKS" || echo "file://$LINDECK_STORAGE Device storage" >>"$BOOKMARKS"
fi

# Braille display from SandFly, once Install Braille Display Support has run.
BRLPID=
if [ -x /usr/local/bin/brltty ]; then
	python3 /run/lindeck/distro/brailled.py &
	BRLPID=$!
fi

dbus-run-session -- /run/lindeck/distro/desktop.sh
STATUS=$?
kill ${XPID:+"$XPID"} ${BRLPID:+"$BRLPID"} 2>/dev/null
exit $STATUS
