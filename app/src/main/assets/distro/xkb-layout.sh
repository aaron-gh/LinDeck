#!/bin/bash
# Sourced by session.sh and console.sh.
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
