#!/bin/bash
# Installs the desktop, the accessibility stack and the LinDeck helpers. Runs as root inside proot.
# Safe to run again.
set -euo pipefail
. /run/lindeck/distro/distro.sh
# NixOS: LinDeck's NixOS module with the desktop.
[ "$DISTRO" = nixos ] && exec bash /run/lindeck/distro/nixos-setup.sh desktop
# desktop_packages: MATE, or LinDeck Classic (LINDECK_SETUP_DESKTOP=lindeck).
. /run/lindeck/distro/desktops.sh
SETUP_DESKTOP=${LINDECK_SETUP_DESKTOP:-mate}
# lindeck_user, lindeck_display_sound, lindeck_helpers.
. /run/lindeck/distro/session-base.sh
# The app reads this number before the script runs (SessionService.scriptSteps).
steps 9

step "Configuring the package manager"
case "$DISTRO" in
debian | ubuntu)
	cat >/etc/apt/apt.conf.d/90lindeck <<'CONF'
APT::Sandbox::User "root";
Acquire::Retries "3";
Dpkg::Use-Pty "0";
APT::Install-Recommends "0";
CONF
	# Units and services do not run under proot.
	printf '#!/bin/sh\nexit 101\n' >/usr/sbin/policy-rc.d
	chmod 755 /usr/sbin/policy-rc.d
	;;
fedora)
	sed -i '/^# LinDeck begin/,/^# LinDeck end/d' /etc/dnf/dnf.conf
	cat >>/etc/dnf/dnf.conf <<'CONF'
# LinDeck begin
install_weak_deps=False
retries=3
# LinDeck end
CONF
	;;
arch)
	# pacman's Landlock sandbox and its download user (setuid) do not work under proot, and proot
	# reports no free space for its disk space check.
	# Package documentation isn't extracted, as in the Debian, Ubuntu and Fedora images.
	sed -i -e 's/^DownloadUser/#DownloadUser/' -e 's/^CheckSpace/#CheckSpace/' -e '/^DisableSandbox/d' \
		-e '/^NoExtract = usr\/share\/doc/d' \
		-e '/^\[options\]/a DisableSandbox\nNoExtract = usr/share/doc/* usr/share/gtk-doc/*' /etc/pacman.conf
	if [ ! -s /etc/pacman.d/gnupg/pubring.gpg ] && [ ! -s /etc/pacman.d/gnupg/pubring.kbx ]; then
		pacman-key --init
		pacman-key --populate archlinuxarm
	fi
	# The archive's package databases are older than the repositories: download them whatever their file times.
	pacman -Syy --noconfirm
	# The image's kernel, firmware and initramfs are for booting a device, not for proot.
	pkg_remove linux-aarch64 linux-firmware mkinitcpio || true
	;;
esac

step "Updating the installed packages"
case "$DISTRO" in
debian | ubuntu)
	# Finishes an installation that was stopped part-way.
	dpkg --configure -a || true
	;;
esac
pkg_upgrade

step "Installing the desktop and the accessibility packages"
case "$DISTRO" in
debian | ubuntu | fedora | arch) ;;
*)
	echo "Unsupported distribution: $DISTRO"
	exit 1
	;;
esac
# shellcheck disable=SC2046
pkg_install $(setup_packages)
# Apart, so that Remove a Desktop removes what the desktop added (desktop_install_packages).
# shellcheck disable=SC2046
desktop_install_packages "$SETUP_DESKTOP" $(desktop_packages "$SETUP_DESKTOP")

step "Installing Firefox"
case "$DISTRO" in
debian) pkg_install firefox-esr ;;
ubuntu)
	# Ubuntu's firefox package installs the Snap, which does not run under proot: Mozilla's APT repository.
	pkg_install gpg
	install -d -m 755 /etc/apt/keyrings
	curl -fsSL --retry 3 https://packages.mozilla.org/apt/repo-signing-key.gpg -o /tmp/mozilla.asc
	GNUPGHOME=$(mktemp -d)
	FPR=$(GNUPGHOME=$GNUPGHOME gpg --show-keys --with-colons /tmp/mozilla.asc | awk -F: '/^fpr/{print $10; exit}')
	rm -rf "$GNUPGHOME"
	if [ "$FPR" != 35BAA0B33E9EB396F59CA838C0BA5CE6DC6315A3 ]; then
		echo "Mozilla's signing key has the wrong fingerprint: $FPR"
		exit 1
	fi
	mv /tmp/mozilla.asc /etc/apt/keyrings/packages.mozilla.org.asc
	cat >/etc/apt/sources.list.d/mozilla.sources <<'CONF'
Types: deb
URIs: https://packages.mozilla.org/apt
Suites: mozilla
Components: main
Signed-By: /etc/apt/keyrings/packages.mozilla.org.asc
CONF
	cat >/etc/apt/preferences.d/mozilla <<'CONF'
Package: *
Pin: origin packages.mozilla.org
Pin-Priority: 1000
CONF
	pkg_refresh
	pkg_install firefox
	;;
*) pkg_install firefox ;;
esac

step "Setting up the language"
case "$DISTRO" in
debian | ubuntu | arch)
	sed -i 's/^# *en_US.UTF-8/en_US.UTF-8/' /etc/locale.gen
	locale-gen
	;;
esac

step "Installing Fenrir"
bash /run/lindeck/distro/fenrir-setup.sh

step "Creating the Linux user"
lindeck_user replace

step "Setting up the display and sound"
lindeck_display_sound

step "Installing the LinDeck helpers"
lindeck_helpers

pkg_clean

echo "Desktop installed. LINDA: run build-linda.sh (Build LINDA in the app)."
