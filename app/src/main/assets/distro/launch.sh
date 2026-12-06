#!/bin/bash
# Starts an application in the running LinDeck session: launch.sh <file.desktop | command line>.
FIFO=/tmp/runtime-user/lindeck-launch
if [ ! -p "$FIFO" ]; then
	echo "The session launcher is not running" >&2
	exit 1
fi
case "$1" in
*.desktop) printf 'desktop\t%s\n' "$1" >"$FIFO" ;;
*) printf 'exec\t%s\n' "$*" >"$FIFO" ;;
esac
