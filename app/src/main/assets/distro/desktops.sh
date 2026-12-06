#!/bin/bash
# The desktops LinDeck can start, under its X server (Xvnc, software rendering, no systemd).
#   desktops.sh install ID   installs the packages (as root)
#   . desktops.sh; desktop_prepare ID; desktop_start ID   (desktop.sh, as user)
# IDs: mate xfce lxqt i3 gnome (GNOME Flashback with Metacity) kde (Plasma, X11 session).

desktop_packages() {
	case "$1" in
	mate) echo mate-desktop-environment-core mate-terminal pluma mate-utils ;;
	xfce) echo xfce4 xfce4-terminal ;;
	lxqt) echo lxqt-core qterminal ;;
	i3) echo i3-wm i3status suckless-tools xterm ;;
	gnome) echo gnome-session-flashback gnome-terminal metacity ;;
	kde) echo plasma-desktop plasma-workspace konsole ;;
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
	*) echo "Unknown desktop $1"; exit 1 ;;
	esac
}

if [ "${1:-}" = remove ]; then
	pkgs=$(desktop_packages "$2")
	[ -n "$pkgs" ] || { echo "Unknown desktop $2"; exit 1; }
	echo "== Remove desktop $2"
	# Only the desktop's packages and what was installed for them alone.
	DEBIAN_FRONTEND=noninteractive apt-get purge -y --autoremove $pkgs
	exit
fi

if [ "${1:-}" = install ]; then
	pkgs=$(desktop_packages "$2")
	[ -n "$pkgs" ] || { echo "Unknown desktop $2"; exit 1; }
	echo "== Install desktop $2"
	DEBIAN_FRONTEND=noninteractive apt-get install -y $pkgs
fi
