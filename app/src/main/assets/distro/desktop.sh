#!/bin/bash
# Runs inside the session D-Bus: accessibility settings, key injector, desktop, screen reader.
export GTK_MODULES=gail:atk-bridge
# LINDA, however it is started, plays through LinDeck's PulseAudio server.
export LINDA_AUDIO_SINK=pulse
export NO_AT_BRIDGE=0 QT_ACCESSIBILITY=1 QT_LINUX_ACCESSIBILITY_ALWAYS_ON=1 ACCESSIBILITY_ENABLED=1
# Settings for Firefox, Chromium and Electron under proot (app-compat.sh).
[ -f /etc/profile.d/lindeck-apps.sh ] && . /etc/profile.d/lindeck-apps.sh
export XAUTHORITY="$HOME/.Xauthority"
# The session environment, for programs started from outside it: . /tmp/runtime-user/lindeck-session.env
for v in DISPLAY XAUTHORITY DBUS_SESSION_BUS_ADDRESS PULSE_SERVER XDG_RUNTIME_DIR XDG_SESSION_TYPE \
	GTK_MODULES NO_AT_BRIDGE QT_ACCESSIBILITY QT_LINUX_ACCESSIBILITY_ALWAYS_ON ACCESSIBILITY_ENABLED LANG LANGUAGE \
	LC_CTYPE LC_NUMERIC LC_TIME LC_COLLATE LC_MONETARY LC_MESSAGES LC_PAPER LC_NAME LC_ADDRESS \
	LC_TELEPHONE LC_MEASUREMENT LC_IDENTIFICATION LC_ALL; do
	[ -n "${!v+x}" ] && printf 'export %s=%q\n' "$v" "${!v}"
done >"$XDG_RUNTIME_DIR/lindeck-session.env"
# Starts applications requested by LinDeck's Software screen (launch.sh).
/run/lindeck/distro/launcher.py &
# Hybrid installations: runs commands here for services in the gVisor sandbox (desktop-run.py).
[ "${LINDECK_MODE:-}" = hybrid ] && python3 /run/lindeck/distro/desktop-exec.py &
gsettings set org.gnome.desktop.interface toolkit-accessibility true 2>/dev/null
gsettings set org.mate.interface accessibility true 2>/dev/null
# Xvnc renders in software: Marco's compositor and animations slow every menu and window change.
gsettings set org.mate.interface enable-animations false 2>/dev/null
gsettings set org.gnome.desktop.interface enable-animations false 2>/dev/null
# MATE's own screen reader autostart would start Orca a second time.
gsettings set org.gnome.desktop.a11y.applications screen-reader-enabled false 2>/dev/null

/run/lindeck/distro/keyinject.py &

. /run/lindeck/distro/desktops.sh
DESKTOP=$(desktop_resolve "${LINDECK_DESKTOP:-mate}")
desktop_installed "$DESKTOP" || echo "No desktop is installed, and ~/.xsession is not an executable file."
desktop_prepare "$DESKTOP"
(desktop_start "$DESKTOP") &
SESSION=$!

# The screen reader runs in its own proot instance, started by LinDeck (screenreader.sh).

wait "$SESSION"
