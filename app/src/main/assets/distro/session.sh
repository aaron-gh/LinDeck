#!/bin/bash
# Starts the X server and the desktop. Runs as user inside proot.
set -u
export USER=user LOGNAME=user HOME=/home/user SHELL=/bin/bash
export DISPLAY=:1 XDG_RUNTIME_DIR=/tmp/runtime-user XDG_SESSION_TYPE=x11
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
rm -f /tmp/.X1-lock /tmp/.X11-unix/X1 /run/lindeck/vnc.sock
# /tmp is in app storage and may be cleared; the X server (not root here) cannot create these.
mkdir -p /tmp/.X11-unix /tmp/.ICE-unix && chmod 1777 /tmp/.X11-unix /tmp/.ICE-unix 2>/dev/null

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
# XKB layout for the locale: the territory's layout where X has one, with exceptions by language.
xkb_layout_for_locale() {
	local locale=${1%%[.@]*} lang territory=
	lang=${locale%%_*}
	[ "$lang" != "$locale" ] && territory=$(printf '%s' "${locale#*_}" | LC_ALL=C tr A-Z a-z)
	case "$lang" in
	C | POSIX | zh) echo us ;;
	en) case "$territory" in gb | ie) echo "$territory" ;; *) echo us ;; esac ;;
	es) if [ "$territory" = es ]; then echo es; else echo latam; fi ;;
	ar) echo ara ;;
	fr) if [ "$territory" = ch ]; then echo 'ch(fr)'; elif [ -f "/usr/share/X11/xkb/symbols/$territory" ]; then echo "$territory"; else echo fr; fi ;;
	*) if [ -n "$territory" ] && [ -f "/usr/share/X11/xkb/symbols/$territory" ]; then echo "$territory"; else echo us; fi ;;
	esac
}
# LinDeck's Keyboard layout setting; empty: from the locale.
[ -n "${LINDECK_XKB_LAYOUT:-}" ] || LINDECK_XKB_LAYOUT=$(xkb_layout_for_locale "${LC_ALL:-$LANG}")
echo "Keyboard layout: $LINDECK_XKB_LAYOUT"
setxkbmap -layout "$LINDECK_XKB_LAYOUT" ${LINDECK_XKB_VARIANT:+-variant "$LINDECK_XKB_VARIANT"}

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
kill "$XPID" ${BRLPID:+"$BRLPID"} 2>/dev/null
exit $STATUS
