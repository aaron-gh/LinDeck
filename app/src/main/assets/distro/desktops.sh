#!/bin/bash
# The desktops LinDeck can start, under its X server (Xvnc, software rendering, no systemd).
#   desktops.sh install ID   installs the packages (as root)
#   . desktops.sh; desktop_prepare ID; desktop_start ID   (desktop.sh, as user)
# IDs: mate xfce lxqt i3 gnome (GNOME Flashback with Metacity) kde (Plasma, X11 session; Debian and
# Ubuntu only), and custom: the user's own ~/.xsession (an executable file).
#   desktop_resolve ID   the desktop to start: ID if installed, else the first installed one, else
#                        custom if ~/.xsession is executable (for desktops the user installed)
. /run/lindeck/distro/distro.sh

desktop_packages() {
	case "$DISTRO:$1" in
	debian:mate | ubuntu:mate) echo mate-desktop-environment-core mate-terminal pluma mate-utils ;;
	fedora:mate | arch:mate)
		echo mate-session-manager mate-panel marco caja mate-control-center mate-settings-daemon mate-desktop \
			mate-menus mate-notification-daemon mate-polkit mate-themes mate-icon-theme mate-terminal pluma mate-utils
		;;
	debian:xfce | ubuntu:xfce) echo xfce4 xfce4-terminal ;;
	fedora:xfce) echo xfce4-session xfwm4 xfce4-panel xfdesktop xfce4-settings Thunar xfce4-appfinder xfce4-terminal ;;
	arch:xfce) echo xfce4 ;;
	debian:lxqt | ubuntu:lxqt) echo lxqt-core qterminal ;;
	fedora:lxqt) echo lxqt-x11-session lxqt-panel lxqt-config lxqt-runner lxqt-policykit lxqt-themes pcmanfm-qt openbox qterminal ;;
	arch:lxqt) echo lxqt-session lxqt-panel lxqt-config lxqt-runner lxqt-policykit lxqt-themes pcmanfm-qt openbox qterminal ;;
	debian:i3 | ubuntu:i3) echo i3-wm i3status suckless-tools xterm ;;
	fedora:i3) echo i3 i3status dmenu xterm ;;
	arch:i3) echo i3-wm i3status dmenu xterm ;;
	debian:gnome | ubuntu:gnome) echo gnome-session-flashback gnome-terminal metacity ;;
	fedora:gnome | arch:gnome) echo gnome-session gnome-flashback gnome-panel metacity gnome-terminal ;;
	# Plasma 6.8 has no X11 session; Debian and Ubuntu have an earlier Plasma.
	debian:kde | ubuntu:kde) echo plasma-desktop plasma-workspace konsole ;;
	esac
}

# The program whose presence means the desktop is installed.
desktop_binary() {
	case "$1" in
	mate) echo mate-session ;;
	xfce) echo startxfce4 ;;
	lxqt) echo startlxqt ;;
	i3) echo i3 ;;
	gnome) echo gnome-session ;;
	kde) echo startplasma-x11 ;;
	esac
}

DESKTOP_IDS="mate xfce lxqt i3 gnome kde"

desktop_installed() {
	if [ "$1" = custom ]; then
		[ -x "$HOME/.xsession" ]
	else
		command -v "$(desktop_binary "$1")" >/dev/null 2>&1
	fi
}

desktop_resolve() {
	local id
	for id in "$1" $DESKTOP_IDS custom; do
		if desktop_installed "$id"; then
			echo "$id"
			return
		fi
	done
	echo "$1"
}

# Settings for software rendering and for screen readers, written before the desktop starts.
desktop_prepare() {
	case "$1" in
	mate)
		gsettings set org.mate.Marco.general compositing-manager false 2>/dev/null
		;;
	xfce)
		local dir="$HOME/.config/xfce4/xfconf/xfce-perchannel-xml"
		mkdir -p "$dir"
		[ -f "$dir/xfwm4.xml" ] || cat >"$dir/xfwm4.xml" <<'XML'
<?xml version="1.0" encoding="UTF-8"?>
<channel name="xfwm4" version="1.0">
  <property name="general" type="empty">
    <property name="use_compositing" type="bool" value="false"/>
  </property>
</channel>
XML
		;;
	i3)
		# The first start of i3 otherwise opens its configuration wizard.
		if [ ! -f "$HOME/.config/i3/config" ]; then
			mkdir -p "$HOME/.config/i3"
			cp /etc/i3/config "$HOME/.config/i3/config"
		fi
		;;
	gnome)
		gsettings set org.gnome.metacity compositing-manager false 2>/dev/null
		;;
	kde)
		grep -q '^\[Compositing\]' "$HOME/.config/kwinrc" 2>/dev/null ||
			printf '[Compositing]\nEnabled=false\n' >>"$HOME/.config/kwinrc"
		;;
	esac
}

desktop_start() {
	case "$1" in
	mate) exec mate-session ;;
	xfce) exec startxfce4 ;;
	lxqt) exec startlxqt ;;
	i3) exec i3 ;;
	gnome) exec gnome-session --session=gnome-flashback-metacity --disable-acceleration-check ;;
	kde) exec startplasma-x11 ;;
	custom) exec "$HOME/.xsession" ;;
	*) echo "Unknown desktop $1"; exit 1 ;;
	esac
}

if [ "${1:-}" = remove ]; then
	pkgs=$(desktop_packages "$2")
	[ -n "$pkgs" ] || { echo "Desktop $2 is not available on $DISTRO"; exit 1; }
	echo "== Remove desktop $2"
	# Only the desktop's packages and what was installed for them alone.
	pkg_remove $pkgs
	exit
fi

if [ "${1:-}" = install ]; then
	pkgs=$(desktop_packages "$2")
	[ -n "$pkgs" ] || { echo "Desktop $2 is not available on $DISTRO"; exit 1; }
	echo "== Install desktop $2"
	pkg_install $pkgs
	command -v "$(desktop_binary "$2")" >/dev/null || { echo "$(desktop_binary "$2") is not installed"; exit 1; }
fi
