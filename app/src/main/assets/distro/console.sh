#!/bin/bash
# Console mode: Fenrir reading a shell, with no X server or desktop (console-host.py). Runs as user
# inside proot.
export USER=user LOGNAME=user HOME=/home/user SHELL=/bin/bash
export XDG_RUNTIME_DIR=/tmp/runtime-user
# Locale set with update-locale or dpkg-reconfigure locales (/etc/default/locale), or in
# /etc/locale.conf (Fedora, Arch Linux); LinDeck starts proot with LANG=C.UTF-8.
unset LANG
set -a
[ -r /etc/locale.conf ] && . /etc/locale.conf
[ -r /etc/default/locale ] && . /etc/default/locale
set +a
export LANG=${LANG:-en_US.UTF-8}
export PULSE_SERVER=unix:/run/lindeck/pulse.sock
mkdir -p -m 700 "$XDG_RUNTIME_DIR"
cd "$HOME"
# Fenrir's keymap: LinDeck's Keyboard layout setting; empty: from the locale.
. /run/lindeck/distro/xkb-layout.sh
export XKB_DEFAULT_LAYOUT=${LINDECK_XKB_LAYOUT:-$(xkb_layout_for_locale "${LC_ALL:-$LANG}")}
[ -n "${LINDECK_XKB_VARIANT:-}" ] && export XKB_DEFAULT_VARIANT=$LINDECK_XKB_VARIANT
echo "Keyboard layout: $XKB_DEFAULT_LAYOUT"
FAST=$(/run/lindeck/distro/fast-cpus.sh)
if [ -n "$FAST" ]; then
	exec taskset -c "$FAST" python3 /run/lindeck/distro/console-host.py
fi
exec python3 /run/lindeck/distro/console-host.py
