#!/bin/sh
# Installed by LinDeck as /opt/linda/bin/linda; the launcher meson installed is /opt/linda/bin/linda.real.
# Started inside the desktop session (LINDA's autostart entry, the menu, a terminal), it asks LinDeck
# to run LINDA in the screen reader's own proot instance. There it runs LINDA with LinDeck's
# PulseAudio server on the fast CPUs.
CONTROL=/run/lindeck/control
if [ -z "$LINDECK_SR_INSTANCE" ] && [ -p "$CONTROL" ]; then
	printf 'screen-reader linda' > "$CONTROL.tmp.$$"
	for a in "$@"; do printf '\t%s' "$a" >> "$CONTROL.tmp.$$"; done
	printf '\n' >> "$CONTROL.tmp.$$"
	cat "$CONTROL.tmp.$$" > "$CONTROL"
	rm -f "$CONTROL.tmp.$$"
	exit 0
fi
export LINDA_AUDIO_SINK="${LINDA_AUDIO_SINK:-pulse}"
# NixOS: libpulse from LINDA's nixpkgs (nixos-linda.sh).
if [ -e /opt/linda/libpulse/lib/libpulse.so.0 ]; then
	export LINDA_PULSE_LIB=/opt/linda/libpulse/lib/libpulse.so.0
fi
FAST=$(/run/lindeck/distro/fast-cpus.sh 2>/dev/null)
if [ -n "$FAST" ]; then
	exec taskset -c "$FAST" /opt/linda/bin/linda.real "$@"
fi
exec /opt/linda/bin/linda.real "$@"
