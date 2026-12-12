#!/bin/bash
# Runs the screen reader in its own proot instance, started by LinDeck once the desktop is up.
# Its own tracer keeps applications' system calls (Firefox's especially) from delaying it.
# Arguments: linda|orca|cthulhu [arguments for the screen reader].
ENV=/tmp/runtime-user/lindeck-session.env
# On LinDeck's seat desktop.sh writes it once the compositor is up.
for _ in $(seq 300); do
	[ -f "$ENV" ] && break
	sleep 0.2
done
. "$ENV"
export HOME=/home/user USER=user LOGNAME=user LINDECK_SR_INSTANCE=1
[ -f /etc/profile.d/lindeck-apps.sh ] && . /etc/profile.d/lindeck-apps.sh
cd "$HOME"
reader=${1:-linda}
shift
case "$reader" in
linda)
	if [ -x /opt/linda/bin/linda ]; then
		# LINDA restarts by starting a new copy in its own session and exiting. proot (--kill-on-exit)
		# ends every process when this script exits, so it waits until no process is left in that session.
		setsid /opt/linda/bin/linda "$@" &
		SID=$!
		wait "$SID"
		STATUS=$?
		while pgrep -s "$SID" >/dev/null; do sleep 1; done
		exit $STATUS
	fi
	echo "LINDA is not built; starting Orca"
	;;
cthulhu)
	if [ -x /opt/cthulhu/cthulhu ]; then
		FAST=$(/run/lindeck/distro/fast-cpus.sh)
		if [ -n "$FAST" ]; then exec taskset -c "$FAST" /opt/cthulhu/cthulhu --replace "$@"; fi
		exec /opt/cthulhu/cthulhu --replace "$@"
	fi
	echo "Cthulhu is not installed; starting Orca"
	;;
esac
# NixOS: Orca's Speech Dispatcher client can't start the server (a systemd user socket starts it
# there, and the session has no systemd user manager). It runs until the session ends.
if [ -e /etc/NIXOS ] && command -v speech-dispatcher >/dev/null; then
	speech-dispatcher --spawn --timeout 0
fi
FAST=$(/run/lindeck/distro/fast-cpus.sh)
if [ -n "$FAST" ]; then exec taskset -c "$FAST" orca --replace; fi
exec orca --replace
