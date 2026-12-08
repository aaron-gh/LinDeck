#!/bin/bash
# Arch Linux ARM and Gentoo: LinDeck installs the base system and its user; the rest (desktop,
# software, locale) is the user's, in Terminal. On Arch Linux ARM, Install LinDeck's Desktop runs
# setup.sh instead.
set -e
. /etc/os-release
if [ "$ID" = archarm ] || [ "$ID" = arch ]; then
	if [ ! -s /etc/pacman.d/gnupg/pubring.gpg ] && [ ! -s /etc/pacman.d/gnupg/pubring.kbx ]; then
		pacman-key --init
		pacman-key --populate archlinuxarm
	fi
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
