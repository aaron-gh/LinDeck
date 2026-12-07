#!/bin/bash
# Package manager functions for the installed distribution. Sourced by the other scripts, as root.
#   DISTRO: debian, ubuntu, fedora or arch (from /etc/os-release).
#   pkg_refresh; pkg_upgrade; pkg_install PKG...; pkg_remove PKG... (with what only they needed);
#   pkg_installed PKG (status 0 when installed); pkg_keep PKG... (keep when pkg_remove would take it).
#   steps N; step TEXT: progress for the app (Progress.java). steps sets the number of steps; each
#   step starts the next and names it. The app shows "Step I of N: TEXT" and logs "== TEXT".
DISTRO=$(. /etc/os-release && echo "$ID")
[ "$DISTRO" = archarm ] && DISTRO=arch
export DEBIAN_FRONTEND=noninteractive
# apt's progress lines (dlstatus, pmstatus) on standard output, for the app's progress bar.
APT_GET=(apt-get -o APT::Status-Fd=1)

LINDECK_STEP=0
LINDECK_STEPS=0
steps() {
	LINDECK_STEPS=$1
	LINDECK_STEP=0
}
step() {
	LINDECK_STEP=$((LINDECK_STEP + 1))
	echo "@lindeck-step $LINDECK_STEP $LINDECK_STEPS $*"
}

pkg_refresh() {
	case "$DISTRO" in
	debian | ubuntu) "${APT_GET[@]}" update ;;
	fedora) dnf -y makecache ;;
	arch) pacman -Sy --noconfirm ;;
	esac
}

pkg_upgrade() {
	case "$DISTRO" in
	debian | ubuntu) "${APT_GET[@]}" update && "${APT_GET[@]}" -y full-upgrade ;;
	fedora) dnf -y upgrade --refresh ;;
	arch) pacman -Syu --noconfirm ;;
	esac
}

pkg_install() {
	case "$DISTRO" in
	debian | ubuntu) "${APT_GET[@]}" install -y "$@" ;;
	fedora) dnf -y install "$@" ;;
	# --needed: packages already installed are not reinstalled.
	arch) pacman -S --needed --noconfirm "$@" ;;
	esac
}

pkg_remove() {
	case "$DISTRO" in
	debian | ubuntu) "${APT_GET[@]}" purge -y --autoremove "$@" ;;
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
