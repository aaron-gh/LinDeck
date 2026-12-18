#!/bin/bash
# Runs inside the session D-Bus: accessibility settings, key injector, desktop, screen reader. On
# LinDeck's seat (LINDECK_SEAT=1) the desktop starts first: the session environment, written for the
# screen reader and for programs started from outside, has the compositor's WAYLAND_DISPLAY.
export GTK_MODULES=gail:atk-bridge
# LINDA, however it is started, plays through LinDeck's PulseAudio server.
export LINDA_AUDIO_SINK=pulse
export NO_AT_BRIDGE=0 QT_ACCESSIBILITY=1 QT_LINUX_ACCESSIBILITY_ALWAYS_ON=1 ACCESSIBILITY_ENABLED=1
# Settings for Firefox, Chromium and Electron under proot (lindeck-apps.sh, app-compat.sh), Wine's
# builtin nvdaControllerClient DLLs (lindeck-wine.sh, windows-setup.sh) and Turnip (lindeck-gpu.sh,
# gpu-setup.sh).
for f in /etc/profile.d/lindeck-*.sh; do
	[ -f "$f" ] && . "$f"
done
# Game controllers: SDL finds LinDeck's in /dev/input (lindeck-evdev.c), without udev.
export SDL_JOYSTICK_DISABLE_UDEV=1
# GLib's network monitor reads routes over netlink, which blocks without end in Android's app
# domain: xdg-desktop-portal never starts, and programs that wait for it start minutes late.
[ "${LINDECK_MODE:-}" = gvisor ] || export GIO_USE_NETWORK_MONITOR=base
export XAUTHORITY="$HOME/.Xauthority"
# The session environment, for programs started from outside it: . /tmp/runtime-user/lindeck-session.env
SESSION_VARS="DISPLAY WAYLAND_DISPLAY XAUTHORITY DBUS_SESSION_BUS_ADDRESS PULSE_SERVER XDG_RUNTIME_DIR XDG_SESSION_TYPE
	WINEDLLPATH WINEDLLOVERRIDES SDL_JOYSTICK_DISABLE_UDEV TU_DEBUG MESA_VK_WSI_DEBUG MESA_LOADER_DRIVER_OVERRIDE
	LINDECK_X_SERVER LINDECK_SEAT XKB_DEFAULT_LAYOUT XKB_DEFAULT_VARIANT LIBGL_DRI3_DISABLE LIBGL_ALWAYS_SOFTWARE GBM_ALWAYS_SOFTWARE
	GTK_MODULES NO_AT_BRIDGE QT_ACCESSIBILITY QT_LINUX_ACCESSIBILITY_ALWAYS_ON ACCESSIBILITY_ENABLED GIO_USE_NETWORK_MONITOR
	GLYCIN_DISABLE_SANDBOX GNOME_ACCESSIBILITY LANG LANGUAGE
	LC_CTYPE LC_NUMERIC LC_TIME LC_COLLATE LC_MONETARY LC_MESSAGES LC_PAPER LC_NAME LC_ADDRESS
	LC_TELEPHONE LC_MEASUREMENT LC_IDENTIFICATION LC_ALL"
write_session_env() {
	local v
	for v in $SESSION_VARS; do
		[ -n "${!v+x}" ] && printf 'export %s=%q\n' "$v" "${!v}"
	done >"$XDG_RUNTIME_DIR/lindeck-session.env.tmp"
	mv "$XDG_RUNTIME_DIR/lindeck-session.env.tmp" "$XDG_RUNTIME_DIR/lindeck-session.env"
	# shellcheck disable=SC2086
	update_activation_env $SESSION_VARS
}
# The session bus started before these variables were set: the services it starts (portals,
# search providers) take them from its activation environment.
update_activation_env() {
	python3 - "$@" <<'PY' 2>/dev/null
import os, sys, dbus
env = {k: os.environ[k] for k in sys.argv[1:] if k in os.environ}
dbus.SessionBus().get_object("org.freedesktop.DBus", "/org/freedesktop/DBus").UpdateActivationEnvironment(
    env, dbus_interface="org.freedesktop.DBus")
PY
}
# Programs that need the display: started once the desktop is up on LinDeck's seat.
start_helpers() {
	# Starts applications requested by LinDeck's Software screen (launch.sh).
	/run/lindeck/distro/launcher.py &
	# Hybrid installations: runs commands here for services in the gVisor sandbox (desktop-run.py).
	[ "${LINDECK_MODE:-}" = hybrid ] && python3 /run/lindeck/distro/desktop-exec.py &
}
rm -f "$XDG_RUNTIME_DIR/lindeck-session.env"
if [ "${LINDECK_SEAT:-}" != 1 ]; then
	write_session_env
	start_helpers
fi
gsettings set org.gnome.desktop.interface toolkit-accessibility true 2>/dev/null
gsettings set org.mate.interface accessibility true 2>/dev/null
# Xvnc renders in software: Marco's compositor and animations slow every menu and window change.
gsettings set org.mate.interface enable-animations false 2>/dev/null
gsettings set org.gnome.desktop.interface enable-animations false 2>/dev/null
# MATE's own screen reader autostart would start Orca a second time.
gsettings set org.gnome.desktop.a11y.applications screen-reader-enabled false 2>/dev/null

. /run/lindeck/distro/desktops.sh
DESKTOP=$(desktop_resolve "${LINDECK_DESKTOP:-mate}")
# For the key injector: lindeck-wm handles the Windows key alone itself.
export LINDECK_DESKTOP_ID=$DESKTOP
# Keys: on LinDeck's seat they come from its keyboard device, not the X server.
[ "${LINDECK_SEAT:-}" = 1 ] || /run/lindeck/distro/keyinject.py &
# Clipboard sync with LinDeck's X server (with Xvnc, LinDeck uses its VNC socket); on LinDeck's seat,
# with Xwayland, below.
[ "${LINDECK_X_SERVER:-}" = lorie ] && python3 /run/lindeck/distro/clipboard.py &
# Speech for Windows programs that use NVDA's controller library (windows-setup.sh).
[ -x /usr/local/bin/lindeck-nvda-speech ] && /usr/local/bin/lindeck-nvda-speech &

# The sandbox's systemd-logind is masked: LinDeck's has the session (sandbox-setup.sh).
case "${LINDECK_MODE:-}" in hybrid | gvisor) lindeck_logind ;; esac
# A Wayland desktop on LinDeck's seat: on the GPU or the processor.
[ "${LINDECK_SEAT:-}" = 1 ] && desktop_env_seat
desktop_installed "$DESKTOP" || echo "No desktop is installed, and ~/.xsession is not an executable file."
desktop_prepare "$DESKTOP"
(desktop_start "$DESKTOP") &
SESSION=$!

if [ "${LINDECK_SEAT:-}" = 1 ]; then
	# The compositor's Wayland socket, then its Xwayland display (GNOME Shell, KWin and Sway open
	# one for X11 programs).
	for _ in $(seq 600); do
		WAYLAND_DISPLAY=$(cd "$XDG_RUNTIME_DIR" 2>/dev/null && ls wayland-[0-9]* 2>/dev/null | grep -v '\.lock$' | head -1)
		[ -n "$WAYLAND_DISPLAY" ] && break
		kill -0 "$SESSION" 2>/dev/null || break
		sleep 0.1
	done
	export WAYLAND_DISPLAY
	for _ in $(seq 50); do
		[ -S /tmp/.X11-unix/X0 ] && export DISPLAY=:0 && break
		sleep 0.1
	done
	# Xwayland's cookie: Mutter's and KWin's files in the runtime folder (Sway's Xwayland has none).
	XWAYLAND_AUTH=$(ls -t "$XDG_RUNTIME_DIR"/.mutter-Xwaylandauth.* "$XDG_RUNTIME_DIR"/xauth_* 2>/dev/null | head -1)
	[ -n "$XWAYLAND_AUTH" ] && export XAUTHORITY=$XWAYLAND_AUTH
	echo "Wayland display: ${WAYLAND_DISPLAY:-none}${DISPLAY:+, X display $DISPLAY}"
	write_session_env
	start_helpers
	# Clipboard sync through Xwayland: the compositor passes its clipboard to the X selections and back.
	[ -n "${DISPLAY:-}" ] && python3 /run/lindeck/distro/clipboard.py &
fi

# The screen reader runs in its own proot instance, started by LinDeck (screenreader.sh).

wait "$SESSION"
