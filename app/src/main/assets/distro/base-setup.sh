#!/bin/bash
# Arch Linux ARM and Gentoo: LinDeck installs the base system and its user; the rest (desktop,
# software, locale) is the user's, in Terminal. On Arch Linux ARM, Install LinDeck's Desktop runs
# setup.sh instead.
set -e
. /etc/os-release
# NixOS: the user and the sandbox's settings are in LinDeck's NixOS module.
[ "$ID" = nixos ] && exec bash /run/lindeck/distro/nixos-setup.sh base
if [ "$ID" = archarm ] || [ "$ID" = arch ]; then
	if [ -z "${LINDECK_MODE:-}" ]; then
		# proot (gVisor sets LINDECK_MODE): pacman's Landlock sandbox and its download user
		# (setuid) don't work, and proot reports no free space for the disk space check.
		sed -i -e 's/^DownloadUser/#DownloadUser/' -e 's/^CheckSpace/#CheckSpace/' -e '/^DisableSandbox/d' \
			-e '/^\[options\]/a DisableSandbox' /etc/pacman.conf
	fi
	if [ ! -s /etc/pacman.d/gnupg/pubring.gpg ] && [ ! -s /etc/pacman.d/gnupg/pubring.kbx ]; then
		pacman-key --init
		pacman-key --populate archlinuxarm
	fi
	# The image's kernel, firmware and initramfs are for booting a device.
	boot=$(pacman -Qq linux-aarch64 linux-firmware mkinitcpio 2>/dev/null || true)
	[ -z "$boot" ] || pacman -Rns --noconfirm $boot
	groups=wheel,audio,video
	guide=https://wiki.archlinux.org/title/General_recommendations
else
	groups=wheel,audio,video,users
	guide=https://wiki.gentoo.org/wiki/Handbook:ARM64
fi
if ! id user >/dev/null 2>&1; then
	useradd -m -s /bin/bash -G "$groups" user
	echo "Added the user account \"user\""
fi
echo "$NAME is installed. Open Terminal for a root shell; see $guide"
