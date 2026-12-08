#!/bin/bash
# What LinDeck's session needs besides packages: the user, the display and sound settings and
# LinDeck's session scripts. Sourced (after distro.sh) by setup.sh and session-setup.sh, as root.

# lindeck_user [replace]: adds the user "user" with administrator rights through sudo. With
# replace, another user with UID 1000 (the Ubuntu and Arch Linux ARM images have one) is removed
# first, with its home folder, and "user" gets UID 1000.
lindeck_user() {
	local admin groups="" g other other_home
	if [ "${1:-}" = replace ]; then
		other=$(getent passwd 1000 | cut -d: -f1 || true)
		if [ -n "$other" ] && [ "$other" != user ]; then
			other_home=$(getent passwd "$other" | cut -d: -f6)
			userdel "$other"
			groupdel "$other" 2>/dev/null || true
			[ -n "$other_home" ] && [ "$other_home" != / ] && rm -rf "$other_home"
		fi
	fi
	case "$DISTRO" in
	debian | ubuntu) admin=sudo ;;
	*) admin=wheel ;;
	esac
	for g in "$admin" audio video; do
		getent group "$g" >/dev/null && groups=${groups:+$groups,}$g
	done
	if ! id user >/dev/null 2>&1; then
		if [ "${1:-}" = replace ]; then
			useradd -m -u 1000 -s /bin/bash ${groups:+-G "$groups"} user
		else
			useradd -m -s /bin/bash ${groups:+-G "$groups"} user
		fi
		passwd -d user
	fi
	install -d -m 750 /etc/sudoers.d
	echo 'user ALL=(ALL) NOPASSWD:ALL' >/etc/sudoers.d/lindeck
	chmod 440 /etc/sudoers.d/lindeck
}

# The X server's socket folders, and sound through LinDeck's PulseAudio server.
lindeck_display_sound() {
	install -d -m 1777 /tmp/.X11-unix /tmp/.ICE-unix
	mkdir -p /etc/pulse/client.conf.d
	cat >/etc/pulse/client.conf.d/lindeck.conf <<'CONF'
default-server = unix:/run/lindeck/pulse.sock
autospawn = no
enable-shm = yes
enable-memfd = yes
CONF
	# ALSA programs go to PulseAudio.
	cat >/etc/asound.conf <<'CONF'
pcm.!default { type pulse }
ctl.!default { type pulse }
CONF
}

# LinDeck's session scripts. The app offers Start once session.sh is installed.
lindeck_helpers() {
	bash /run/lindeck/distro/app-compat.sh
	install -d /usr/local/lib/lindeck
	install -m 755 /run/lindeck/distro/session.sh /run/lindeck/distro/desktop.sh \
		/run/lindeck/distro/keyinject.py /run/lindeck/distro/build-linda.sh /usr/local/lib/lindeck/
}
