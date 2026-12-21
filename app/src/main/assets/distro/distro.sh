#!/bin/bash
# Package manager functions for the installed distribution. Sourced by the other scripts, as root.
#   DISTRO: debian, ubuntu, fedora, arch, gentoo or nixos (from /etc/os-release). The package
#   functions are for debian, ubuntu, fedora and arch.
#   pkg_refresh; pkg_upgrade; pkg_install PKG...; pkg_remove PKG... (with what only they needed);
#   pkg_installed PKG (status 0 when installed); pkg_keep PKG... (keep when pkg_remove would take it);
#   pkg_list (installed packages); pkg_remove_only PKG... (only those, and none another package needs).
#   steps N; step TEXT: progress for the app (Progress.java). steps sets the number of steps; each
#   step starts the next and names it. The app shows "Step I of N: TEXT" and logs "== TEXT".
DISTRO=$(. /etc/os-release && echo "$ID")
[ "$DISTRO" = archarm ] && DISTRO=arch
export DEBIAN_FRONTEND=noninteractive
# apt's progress lines (dlstatus, pmstatus) on standard output, for the app's progress bar. Fd 3, a
# copy of standard output: apt makes the status fd close-on-exec, so fd 1 would be closed for dpkg.
apt_get() { apt-get -o APT::Status-Fd=3 "$@" 3>&1; }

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
	debian | ubuntu) apt_get update ;;
	fedora) dnf -y makecache ;;
	arch) pacman -Sy --noconfirm ;;
	esac
}

pkg_upgrade() {
	case "$DISTRO" in
	debian | ubuntu) apt_get update && apt_get -y full-upgrade ;;
	fedora) dnf -y upgrade --refresh ;;
	arch) pacman -Syu --noconfirm ;;
	esac
}

pkg_install() {
	case "$DISTRO" in
	debian | ubuntu) apt_get install -y "$@" ;;
	fedora) dnf -y install "$@" ;;
	# --needed: packages already installed are not reinstalled.
	arch) pacman -S --needed --noconfirm "$@" ;;
	esac
}

pkg_remove() {
	case "$DISTRO" in
	debian | ubuntu) apt_get purge -y --autoremove "$@" ;;
	fedora) dnf -y remove "$@" ;;
	arch)
		local have=()
		for p in "$@"; do pacman -Qq "$p" >/dev/null 2>&1 && have+=("$p"); done
		[ ${#have[@]} -eq 0 ] || pacman -Rns --noconfirm "${have[@]}"
		;;
	esac
}

# The installed packages' names, one per line, sorted.
pkg_list() {
	case "$DISTRO" in
	debian | ubuntu) dpkg-query -W -f='${Package}\t${db:Status-Abbrev}\n' | awk -F'\t' '$2 ~ /^ii/ { print $1 }' ;;
	fedora) rpm -qa --qf '%{NAME}\n' ;;
	arch) pacman -Qq ;;
	esac | sort -u
}

# Removes exactly those of the packages that no other installed package depends on (pkg-remove.py).
pkg_remove_only() {
	python3 /run/lindeck/distro/pkg-remove.py "$DISTRO" "$@"
}

# True if the package can be installed: a candidate version in the configured sources.
pkg_available() {
	case "$DISTRO" in
	debian | ubuntu) apt-cache policy "$1" 2>/dev/null | grep -q 'Candidate: [^(]' ;;
	fedora) dnf -q list --available "$1" >/dev/null 2>&1 || rpm -q "$1" >/dev/null 2>&1 ;;
	arch) pacman -Si "$1" >/dev/null 2>&1 ;;
	*) return 1 ;;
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
