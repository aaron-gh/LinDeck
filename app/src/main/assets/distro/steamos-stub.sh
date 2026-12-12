#!/bin/sh
# SteamOS's helper programs (steam-setup.sh), which Steam calls in Deck mode. There's no SteamOS to
# update here. Exit status 7: no update available.
case "${0##*/}" in
steamos-update)
	[ "${1:-}" = --supports-duplicate-detection ] && exit 0
	exit 7
	;;
jupiter-check-support)
	# Supported hardware: no firmware notices.
	exit 0
	;;
jupiter-dock-updater)
	[ "${1:-}" = --check ] && exit 7
	exit 0
	;;
steamos-select-branch)
	# -l: the branches, -c: the current one.
	case "${1:-}" in -l | -c) echo rel ;; esac
	exit 0
	;;
*) exit 0 ;;
esac
