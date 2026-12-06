#!/bin/bash
# Runs the screen reader in its own proot instance, started by LinDeck once the desktop is up.
# Its own tracer keeps applications' system calls (Firefox's especially) from delaying it.
# Arguments: linda|orca [arguments for the screen reader].
ENV=/tmp/runtime-user/lindeck-session.env
for _ in $(seq 100); do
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
		exec /opt/linda/bin/linda "$@"
	fi
	echo "LINDA is not built; starting Orca"
	;;
esac
FAST=$(/run/lindeck/distro/fast-cpus.sh)
if [ -n "$FAST" ]; then exec taskset -c "$FAST" orca --replace; fi
exec orca --replace
