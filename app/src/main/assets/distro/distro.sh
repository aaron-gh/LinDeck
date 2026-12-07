#!/bin/bash
# Package manager functions for the installed distribution. Sourced by the other scripts, as root.
#   DISTRO: debian, ubuntu, fedora or arch (from /etc/os-release).
#   pkg_refresh; pkg_upgrade; pkg_install PKG...; pkg_remove PKG... (with what only they needed);
#   pkg_installed PKG (status 0 when installed); pkg_keep PKG... (keep when pkg_remove would take it).
DISTRO=$(. /etc/os-release && echo "$ID")
[ "$DISTRO" = archarm ] && DISTRO=arch
export DEBIAN_FRONTEND=noninteractive

pkg_refresh() {
	case "$DISTRO" in
	debian | ubuntu) apt-get update ;;
	fedora) dnf -y makecache ;;
	arch) pacman -Sy --noconfirm ;;
	esac
}

pkg_upgrade() {
	case "$DISTRO" in
	debian | ubuntu) apt-get update && apt-get -y full-upgrade ;;
	fedora) dnf -y upgrade --refresh ;;
	arch) pacman -Syu --noconfirm ;;
	esac
}

pkg_install() {
	case "$DISTRO" in
	debian | ubuntu) apt-get install -y "$@" ;;
	fedora) dnf -y install "$@" ;;
	# --needed: packages already installed are not reinstalled.
	arch) pacman -S --needed --noconfirm "$@" ;;
	esac
}

pkg_remove() {
	case "$DISTRO" in
	debian | ubuntu) apt-get purge -y --autoremove "$@" ;;
	fedora) dnf -y remove "$@" ;;
	arch)
		local have=()
		for p in "$@"; do pacman -Qq "$p" >/dev/null 2>&1 && have+=("$p"); done
		[ ${#have[@]} -eq 0 ] || pacman -Rns --noconfirm "${have[@]}"
		;;
	esac
}

pkg_installed() {
	case "$DISTRO" in
	debian | ubuntu) [ "$(dpkg-query -W -f='${db:Status-Abbrev}' "$1" 2>/dev/null)" = "ii " ] ;;
	fedora) rpm -q "$1" >/dev/null 2>&1 ;;
	arch) pacman -Qq "$1" >/dev/null 2>&1 ;;
	esac
}

pkg_keep() {
	for p in "$@"; do
		pkg_installed "$p" || continue
		case "$DISTRO" in
		debian | ubuntu) apt-mark manual "$p" >/dev/null ;;
		fedora) dnf -q -y mark user "$p" >/dev/null 2>&1 || dnf -q -y mark install "$p" >/dev/null ;;
		arch) pacman -D --asexplicit "$p" >/dev/null ;;
		esac
	done
}

pkg_clean() {
	case "$DISTRO" in
	debian | ubuntu) apt-get clean ;;
	fedora) dnf clean packages ;;
	arch) pacman -Scc --noconfirm >/dev/null ;;
	esac
}
