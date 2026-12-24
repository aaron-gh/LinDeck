#!/bin/bash
# The desktops LinDeck can start (no systemd). sway, plasma and gnome-shell are Wayland desktops: on
# LinDeck's seat (LINDECK_SEAT=1, VirtualSeat.java) the compositor is the display server, on the
# seat's display (/dev/dri/card0) with its keyboard and pointer, as on a PC; GNOME Shell and KWin get
# the devices from lindeck-logind.py. Without the seat (Xvnc, the test X server) the compositor runs
# as a window filling the X screen (wlroots' and KWin's X11 backends, GNOME Shell 48 as the X11
# window manager); keys reach it through the X server like any window's. The other desktops run
# under the X server.
#   desktops.sh install ID   installs the packages (as root)
#   . desktops.sh; desktop_prepare ID; desktop_start ID   (desktop.sh, as user)
# IDs: lindeck (LinDeck Classic: lindeck-wm, a window manager and shell that work as Windows XP and 7
# do, with Explorer and Task Manager; lindeck-wm-setup.sh), mate xfce lxqt i3 gnome (GNOME Flashback with Metacity) kde (Plasma, X11 session; Debian and
# Ubuntu only), sway (Wayland), plasma (Plasma, Wayland session), and custom: the user's own
# ~/.xsession (an executable file), and gnome-shell (GNOME Shell; without the seat Debian 13's
# GNOME 48 only: later GNOME has no X11 mode).
#   desktop_resolve ID   the desktop to start: ID if installed, else the first installed one, else
#                        custom if ~/.xsession is executable (for desktops the user installed)
. /run/lindeck/distro/distro.sh

desktop_packages() {
	case "$DISTRO:$1" in
	# LinDeck Classic: Python, python-xlib, GTK 3 with VTE (Command Prompt), cairo (title bars),
	# 7-Zip and libarchive (Compressed Folders), GVFS (the Recycle Bin), PulseAudio's tools (Volume).
	# Its own programs replace MATE's: no MATE package.
	debian:lindeck | ubuntu:lindeck)
		echo python3-xlib python3-gi python3-gi-cairo gir1.2-gtk-3.0 gir1.2-vte-2.91 adwaita-icon-theme librsvg2-common \
			7zip libarchive-tools zstd lz4 gvfs pulseaudio-utils xdg-user-dirs xdg-utils
		;;
	fedora:lindeck)
		echo python3-xlib python3-gobject python3-cairo gtk3 vte291 adwaita-icon-theme librsvg2 7zip bsdtar zstd lz4 \
			gvfs pulseaudio-utils xdg-user-dirs xdg-utils
		;;
	arch:lindeck)
		echo python-xlib python-gobject python-cairo gtk3 vte3 adwaita-icon-theme librsvg 7zip libarchive zstd lz4 \
			gvfs libpulse xdg-user-dirs xdg-utils
		;;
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
	debian:sway | ubuntu:sway) echo sway swaybg foot xwayland ;;
	fedora:sway) echo sway swaybg foot xorg-x11-server-Xwayland ;;
	arch:sway) echo sway swaybg foot xorg-xwayland ;;
	debian:plasma | ubuntu:plasma) echo plasma-desktop plasma-workspace kwin-wayland konsole xwayland python3-gi ;;
	fedora:plasma) echo plasma-desktop plasma-workspace kwin konsole xorg-x11-server-Xwayland python3-gobject ;;
	arch:plasma) echo plasma-desktop plasma-workspace kwin konsole xorg-xwayland python-gobject ;;
	debian:gnome-shell | ubuntu:gnome-shell)
		echo gnome-shell gnome-session gnome-settings-daemon gnome-control-center nautilus gnome-text-editor \
			gnome-console xwayland python3-gi
		;;
	fedora:gnome-shell)
		echo gnome-shell gnome-session gnome-settings-daemon gnome-control-center nautilus gnome-text-editor \
			gnome-console xorg-x11-server-Xwayland python3-gobject
		;;
	arch:gnome-shell)
		echo gnome-shell gnome-session gnome-settings-daemon gnome-control-center nautilus gnome-text-editor \
			gnome-console xorg-xwayland python-gobject
		;;
	esac
}

# The packages setup.sh installs besides the desktop's: the base system's tools, the accessibility
# stack and the screen readers' libraries. Remove a Desktop leaves them.
setup_packages() {
	case "$DISTRO" in
	debian | ubuntu)
		echo locales sudo procps psmisc less nano ca-certificates curl git util-linux \
			dbus dbus-x11 xauth x11-xkb-utils x11-utils xfonts-base fonts-dejavu-core \
			tigervnc-standalone-server \
			at-spi2-core libatk-adaptor libatk-bridge2.0-0 \
			pulseaudio-utils libpulse0 alsa-utils libasound2-plugins \
			espeak-ng speech-dispatcher speech-dispatcher-espeak-ng orca fenrir \
			python3 python3-venv python3-dev python3-pip python3-xlib python3-gi \
			gir1.2-atspi-2.0 python3-pyatspi python3-wxgtk4.0 python3-dbus python3-brlapi
		;;
	fedora)
		echo glibc-langpack-en sudo procps-ng psmisc less nano ca-certificates curl git-core util-linux \
			shadow-utils passwd tar xz gzip findutils which hostname diffutils \
			dbus-daemon dbus-x11 xorg-x11-xauth setxkbmap xkbcomp xdpyinfo xorg-x11-fonts-misc dejavu-sans-fonts \
			tigervnc-x11-server \
			at-spi2-core at-spi2-atk \
			pulseaudio-utils pulseaudio-libs alsa-utils alsa-plugins-pulseaudio \
			espeak-ng speech-dispatcher speech-dispatcher-espeak-ng orca \
			python3 python3-devel python3-pip python3-xlib python3-gobject gobject-introspection \
			python3-pyatspi python3-wxpython4 python3-dbus python3-brlapi python3-evdev
		;;
	arch)
		echo sudo procps-ng psmisc less nano ca-certificates curl git util-linux \
			dbus xorg-xauth xorg-setxkbmap xorg-xkbcomp xorg-xdpyinfo xorg-fonts-misc ttf-dejavu \
			tigervnc \
			at-spi2-core \
			libpulse alsa-utils alsa-plugins \
			espeak-ng speech-dispatcher orca brltty python-brltty \
			python python-pip python-xlib python-gobject python-atspi python-wxpython python-dbus python-evdev
		;;
	esac
}

# Packages each desktop's install added (desktop_install_packages), for Remove a Desktop.
DESKTOP_RECORDS=/var/lib/lindeck/desktops

# Installs a desktop's packages and adds the packages the install added to its record.
desktop_install_packages() {
	local id=$1 before
	shift
	before=$(pkg_list)
	pkg_install "$@" || return
	mkdir -p "$DESKTOP_RECORDS"
	{
		[ -f "$DESKTOP_RECORDS/$id" ] && cat "$DESKTOP_RECORDS/$id"
		comm -13 <(echo "$before") <(pkg_list)
	} | sort -u >"$DESKTOP_RECORDS/$id.tmp"
	mv "$DESKTOP_RECORDS/$id.tmp" "$DESKTOP_RECORDS/$id"
}

# Removes the packages a desktop's install added, except those another package depends on, those
# setup.sh, LINDA or another installed desktop installs, and anything installed before the desktop.
# Without a record (desktops installed before LinDeck kept them): the desktop's own packages only.
desktop_remove_packages() {
	local id=$1 pkgs keep other p remove=()
	if [ -f "$DESKTOP_RECORDS/$id" ]; then
		pkgs=$(cat "$DESKTOP_RECORDS/$id")
	else
		pkgs=$(desktop_packages "$id")
	fi
	# LinDeck OS: LinDeck Classic's own package.
	[ "$id" = lindeck ] && pkg_installed lindeck-classic && pkgs+=" lindeck-classic"
	keep=" $(setup_packages) "
	[ -f /opt/linda/share/lindeck/runtime-packages ] && keep+=" $(tr '\n' ' ' </opt/linda/share/lindeck/runtime-packages) "
	for other in $DESKTOP_IDS; do
		[ "$other" = "$id" ] && continue
		command -v "$(desktop_binary "$other")" >/dev/null && keep+=" $(desktop_packages "$other") "
	done
	for p in $pkgs; do
		case "$keep" in *" $p "*) ;; *) remove+=("$p") ;; esac
	done
	[ ${#remove[@]} -eq 0 ] || pkg_remove_only "${remove[@]}" || return
	rm -f "$DESKTOP_RECORDS/$id"
}

# The program whose presence means the desktop is installed.
desktop_binary() {
	case "$1" in
	lindeck) echo lindeck-wm ;;
	mate) echo mate-session ;;
	xfce) echo startxfce4 ;;
	lxqt) echo startlxqt ;;
	i3) echo i3 ;;
	gnome) echo gnome-session ;;
	kde) echo startplasma-x11 ;;
	sway) echo sway ;;
	plasma) echo startplasma-wayland ;;
	gnome-shell) echo gnome-shell ;;
	esac
}

DESKTOP_IDS="lindeck mate xfce lxqt i3 gnome kde sway plasma gnome-shell"

# A D-Bus system bus of the session's user, in proot installations (no systemd), for desktops that
# need one (GNOME Shell, KWin). Any user may own and call any name; no services are started on
# demand. Hybrid and gVisor installations have the sandbox's.
lindeck_system_bus() {
	[ "${LINDECK_MODE:-}" = hybrid ] && return
	dbus-send --system --dest=org.freedesktop.DBus --print-reply / org.freedesktop.DBus.ListNames >/dev/null 2>&1 && return
	local conf="$XDG_RUNTIME_DIR/lindeck-system-bus.conf"
	cat >"$conf" <<'CONF'
<!DOCTYPE busconfig PUBLIC "-//freedesktop//DTD D-Bus Bus Configuration 1.0//EN"
 "http://www.freedesktop.org/standards/dbus/1.0/busconfig.dtd">
<busconfig>
  <type>system</type>
  <listen>unix:path=/run/dbus/system_bus_socket</listen>
  <auth>EXTERNAL</auth>
  <policy context="default">
    <allow user="*"/>
    <allow own="*"/>
    <allow send_destination="*"/>
    <allow receive_sender="*"/>
  </policy>
</busconfig>
CONF
	mkdir -p /run/dbus
	rm -f /run/dbus/system_bus_socket
	dbus-daemon --config-file="$conf" --fork >/dev/null
}

# LinDeck's logind (lindeck-logind.py) on the session's system bus, for GNOME Shell and KWin on the
# seat, and for every desktop in hybrid and gVisor installations, whose sandbox has systemd's
# masked (sandbox-setup.sh); it writes the session's files in /run/systemd for sd-login.
lindeck_logind() {
	dbus-send --system --dest=org.freedesktop.login1 --print-reply /org/freedesktop/login1 \
		org.freedesktop.DBus.Peer.Ping >/dev/null 2>&1 && return
	lindeck_system_bus
	python3 /run/lindeck/distro/lindeck-logind.py &
	for _ in $(seq 50); do
		dbus-send --system --dest=org.freedesktop.login1 --print-reply /org/freedesktop/login1 \
			org.freedesktop.DBus.Peer.Ping >/dev/null 2>&1 && return
		sleep 0.1
	done
	echo "LinDeck's logind did not start"
}

# A D-Bus bus of the session's own at the socket path $1, open to the session's user.
lindeck_private_bus() {
	cat >"$1.conf" <<CONF
<!DOCTYPE busconfig PUBLIC "-//freedesktop//DTD D-Bus Bus Configuration 1.0//EN"
 "http://www.freedesktop.org/standards/dbus/1.0/busconfig.dtd">
<busconfig>
  <type>system</type>
  <listen>unix:path=$1</listen>
  <auth>EXTERNAL</auth>
  <policy context="default">
    <allow user="*"/>
    <allow own="*"/>
    <allow send_destination="*"/>
    <allow receive_sender="*"/>
  </policy>
</busconfig>
CONF
	rm -f "$1"
	dbus-daemon --config-file="$1.conf" --fork >/dev/null
}

# Hybrid installations: the sandbox's system bus can't pass descriptors between programs outside
# the sandbox, so LinDeck's logind can't give the compositor its devices there. The compositor
# (liblindeck-hid.so: LINDECK_SEAT_BUS_PROGRAMS) takes a bus of the session's own as its system bus,
# with LinDeck's logind on it; the programs it starts keep the sandbox's.
lindeck_seat_bus() {
	[ "${LINDECK_MODE:-}" = hybrid ] || return 0
	local bus="$XDG_RUNTIME_DIR/lindeck-seat-bus"
	lindeck_private_bus "$bus" || return
	DBUS_SYSTEM_BUS_ADDRESS="unix:path=$bus" python3 /run/lindeck/distro/lindeck-logind.py --no-files &
	for _ in $(seq 50); do
		DBUS_SYSTEM_BUS_ADDRESS="unix:path=$bus" dbus-send --system --dest=org.freedesktop.login1 --print-reply \
			/org/freedesktop/login1 org.freedesktop.DBus.Peer.Ping >/dev/null 2>&1 && break
		sleep 0.1
	done
	export LINDECK_SEAT_BUS="unix:path=$bus" LINDECK_SEAT_BUS_PROGRAMS="gnome-shell kwin_wayland"
}

# LINDA's key helper, linda-keyd, when LINDA is the screen reader: it grabs the seat's keyboard for
# LINDA and passes on what LINDA doesn't keep, through its virtual keyboard (VirtualSeat.java). It
# asks logind and polkit about LINDA on a bus of its own, where LinDeck's logind answers for both.
lindeck_keyd() {
	[ "${LINDECK_SCREEN_READER:-linda}" = linda ] || return
	local keyd
	# LinDeck's build of LINDA, or LINDA's Nix package on NixOS (nixos-linda.sh).
	keyd=$(ls /opt/linda/lib/*/linda/linda-keyd /opt/linda/lib/linda/linda-keyd \
		/nix/var/nix/profiles/linda/lib/linda/linda-keyd 2>/dev/null | head -1)
	[ -n "$keyd" ] && [ -x "$keyd" ] || return
	local bus="$XDG_RUNTIME_DIR/lindeck-keyd-bus"
	lindeck_private_bus "$bus" || return
	mkdir -p /run/linda-keyd 2>/dev/null
	(
		export DBUS_SYSTEM_BUS_ADDRESS="unix:path=$bus"
		python3 /run/lindeck/distro/lindeck-logind.py --polkit --no-files &
		for _ in $(seq 50); do
			dbus-send --system --dest=org.freedesktop.PolicyKit1 --print-reply /org/freedesktop/PolicyKit1/Authority \
				org.freedesktop.DBus.Peer.Ping >/dev/null 2>&1 && break
			sleep 0.1
		done
		exec "$keyd"
	) &
}

# Starts command in the background once the compositor's Wayland socket is there.
after_wayland() {
	(
		for _ in $(seq 600); do
			ls "$XDG_RUNTIME_DIR"/wayland-[0-9]* >/dev/null 2>&1 && break
			sleep 0.1
		done
		export WAYLAND_DISPLAY
		WAYLAND_DISPLAY=$(cd "$XDG_RUNTIME_DIR" && ls wayland-[0-9]* 2>/dev/null | grep -v '\.lock$' | head -1)
		"$@"
	) &
}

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
	lindeck)
		# lindeck-wm draws the desktop: Caja, started for a folder, would cover it with its own.
		local mark="$HOME/.config/lindeck-wm/caja-desktop-icons"
		if [ ! -e "$mark" ]; then
			mkdir -p "${mark%/*}"
			gsettings get org.mate.background show-desktop-icons >"$mark" 2>/dev/null
		fi
		gsettings set org.mate.background show-desktop-icons false 2>/dev/null
		;;
	mate)
		gsettings set org.mate.Marco.general compositing-manager false 2>/dev/null
		# Caja's desktop icons as they were before LinDeck Classic turned them off.
		local mark="$HOME/.config/lindeck-wm/caja-desktop-icons"
		if [ -s "$mark" ]; then
			gsettings set org.mate.background show-desktop-icons "$(cat "$mark")" 2>/dev/null
			rm -f "$mark"
		fi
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
	gnome-shell)
		if [ "${LINDECK_SEAT:-}" = 1 ]; then
			# The keyboard layout (session.sh), as GNOME's input source.
			gsettings set org.gnome.desktop.input-sources sources \
				"[('xkb', '${XKB_DEFAULT_LAYOUT:-us}${XKB_DEFAULT_VARIANT:++$XKB_DEFAULT_VARIANT}')]" 2>/dev/null
		else
			# GNOME Shell takes systemd-logind to be there when /run/systemd/seats exists; in proot
			# installations nothing runs it (hybrid installations have it in the sandbox).
			[ "${LINDECK_MODE:-}" = hybrid ] || rm -rf /run/systemd/seats 2>/dev/null
		fi
		;;
	kde)
		grep -q '^\[Compositing\]' "$HOME/.config/kwinrc" 2>/dev/null ||
			printf '[Compositing]\nEnabled=false\n' >>"$HOME/.config/kwinrc"
		;;
	esac
}

# Whether the session's programs can use the GPU: Turnip (gpu-setup.sh) on an Adreno GPU.
lindeck_gpu() {
	[ -e /dev/kgsl-3d0 ] && ls /usr/local/share/vulkan/icd.d/lindeck_turnip_icd*.json >/dev/null 2>&1
}

# The environment of a session on LinDeck's seat, in desktop.sh before it writes the session
# environment: the compositor and its programs draw on the GPU through Zink (OpenGL on Vulkan) on
# Turnip, with the display's render node (/dev/dri/renderD128, lindeck-drm.c) for GBM and their
# buffers shared as DMA-BUFs; without Turnip, with the processor (Mesa's kms_swrast and llvmpipe).
# LINDECK_GPU is 1 for the GPU.
desktop_env_seat() {
	unset DISPLAY
	export XDG_SESSION_TYPE=wayland
	# The display has no cursor plane: the compositors draw the pointer into the frame.
	export MUTTER_DEBUG_DISABLE_HW_CURSORS=1 KWIN_FORCE_SW_CURSOR=1 WLR_NO_HARDWARE_CURSORS=1
	if lindeck_gpu; then
		LINDECK_GPU=1
		export MESA_LOADER_DRIVER_OVERRIDE=zink TU_DEBUG=${TU_DEBUG:-sysmem}
		unset LIBGL_ALWAYS_SOFTWARE GBM_ALWAYS_SOFTWARE MESA_VK_WSI_DEBUG LIBGL_DRI3_DISABLE
	else
		LINDECK_GPU=
		unset MESA_LOADER_DRIVER_OVERRIDE MESA_VK_WSI_DEBUG
		export LIBGL_ALWAYS_SOFTWARE=1 GBM_ALWAYS_SOFTWARE=1
	fi
}

# The Wayland desktops on LinDeck's seat: the compositor on /dev/dri/card0, legacy mode setting
# (desktop_env_seat has set the rest).
desktop_start_seat() {
	# Turnip on KGSL has no calibrated timestamps, which Zink's GL timer queries need: the
	# compositors' frame timing queries fail with them, at each frame.
	[ -n "${LINDECK_GPU:-}" ] &&
		export MESA_EXTENSION_OVERRIDE="-GL_ARB_timer_query -GL_EXT_timer_query -GL_EXT_disjoint_timer_query"
	lindeck_keyd
	case "$1" in
	sway)
		export WLR_BACKENDS=drm,libinput WLR_DRM_DEVICES=/dev/dri/card0 WLR_DRM_NO_ATOMIC=1
		if [ -n "${LINDECK_GPU:-}" ]; then export WLR_RENDERER=gles2; else export WLR_RENDERER=pixman; fi
		# No logind: wlroots opens the devices itself.
		export LIBSEAT_BACKEND=noop XDG_CURRENT_DESKTOP=sway
		update_activation_env XDG_CURRENT_DESKTOP
		exec sway
		;;
	plasma)
		export KWIN_DRM_NO_AMS=1 KWIN_DRM_DEVICES=/dev/dri/card0
		# OpenGL compositing on the GPU, QPainter with the processor.
		[ -n "${LINDECK_GPU:-}" ] || export KWIN_COMPOSE=Q
		lindeck_logind
		lindeck_seat_bus
		exec startplasma-wayland
		;;
	gnome-shell)
		export XDG_CURRENT_DESKTOP=GNOME XDG_SESSION_DESKTOP=gnome GNOME_SHELL_SESSION_MODE=user
		update_activation_env XDG_CURRENT_DESKTOP XDG_SESSION_DESKTOP
		# GNOME Shell locks the screen only through GDM, and otherwise reports at each start that
		# screen locking is off.
		gsettings set org.gnome.desktop.lockdown disable-lock-screen true 2>/dev/null
		lindeck_logind
		lindeck_seat_bus
		# The settings daemons gnome-session starts with systemd: themes and fonts (XSettings for
		# X11 programs), accessibility and keyboard settings, media keys, sound.
		local d
		for d in xsettings a11y-settings keyboard media-keys sound housekeeping; do
			[ -x "/usr/libexec/gsd-$d" ] && after_wayland "/usr/libexec/gsd-$d"
		done
		# GNOME 48 needs --wayland; later GNOME runs only as a Wayland compositor.
		if gnome-shell --help 2>&1 | grep -q -- '--wayland'; then
			exec gnome-shell --wayland --display-server
		fi
		exec gnome-shell --display-server
		;;
	esac
}

desktop_start() {
	if [ "${LINDECK_SEAT:-}" = 1 ]; then
		case "$1" in sway | plasma | gnome-shell) desktop_start_seat "$1" ;; esac
	fi
	case "$1" in
	lindeck)
		# Programs take MATE's settings (XDG_CURRENT_DESKTOP lists MATE after LinDeck); folders open
		# in Explorer (/etc/xdg/lindeck-mimeapps.list).
		export XDG_CURRENT_DESKTOP=LinDeck:MATE XDG_SESSION_DESKTOP=lindeck DESKTOP_SESSION=lindeck
		update_activation_env XDG_CURRENT_DESKTOP XDG_SESSION_DESKTOP DESKTOP_SESSION
		# The window manager starts the rest (XDG autostart: MATE's settings daemon, polkit agent).
		# Exit status 3 is Restart in its Shut Down: LinDeck starts the session again.
		exec lindeck-wm
		;;
	mate) exec mate-session ;;
	xfce) exec startxfce4 ;;
	lxqt) exec startlxqt ;;
	i3) exec i3 ;;
	gnome) exec gnome-session --session=gnome-flashback-metacity --disable-acceleration-check ;;
	kde) exec startplasma-x11 ;;
	sway)
		# wlroots' X11 backend, with software rendering: the X server gives no DRM device (DRI3), so
		# Wayland programs draw with the processor too.
		export WLR_BACKENDS=x11 WLR_RENDERER=pixman WLR_X11_OUTPUTS=1 XDG_SESSION_TYPE=wayland XDG_CURRENT_DESKTOP=sway
		export LIBGL_ALWAYS_SOFTWARE=1
		unset MESA_LOADER_DRIVER_OVERRIDE
		local conf="$XDG_RUNTIME_DIR/lindeck-sway.conf" user="$HOME/.config/sway/config"
		{
			if [ -f "$user" ]; then echo "include $user"; else echo "include /etc/sway/config"; fi
			# The compositor's window fills the X screen.
			echo "output X11-1 resolution ${LINDECK_GEOMETRY:-1920x1080} position 0 0"
		} >"$conf"
		exec sway -c "$conf"
		;;
	plasma)
		# KWin's X11 backend, which it takes with DISPLAY set, with QPainter drawing; Wayland programs
		# draw with the processor. startplasma-wayland starts KWin without a size: a kwin_wayland_wrapper
		# ahead in PATH gives it the X screen's.
		export XDG_SESSION_TYPE=wayland KWIN_COMPOSE=Q LIBGL_ALWAYS_SOFTWARE=1
		unset MESA_LOADER_DRIVER_OVERRIDE
		local size=${LINDECK_GEOMETRY:-1920x1080} real bin="$XDG_RUNTIME_DIR/lindeck-plasma-bin"
		real=$(command -v kwin_wayland_wrapper)
		mkdir -p "$bin"
		printf '#!/bin/sh\nexec %s --width %s --height %s "$@"\n' "$real" "${size%x*}" "${size#*x}" >"$bin/kwin_wayland_wrapper"
		chmod 755 "$bin/kwin_wayland_wrapper"
		export PATH="$bin:$PATH"
		exec startplasma-wayland
		;;
	gnome-shell)
		export XDG_SESSION_TYPE=x11 XDG_CURRENT_DESKTOP=GNOME XDG_SESSION_DESKTOP=gnome GNOME_SHELL_SESSION_MODE=user
		lindeck_system_bus
		# The settings daemons gnome-session starts with systemd: themes and fonts (XSettings),
		# accessibility and keyboard settings, media keys, sound.
		local d
		for d in xsettings a11y-settings keyboard media-keys sound housekeeping; do
			[ -x "/usr/libexec/gsd-$d" ] && "/usr/libexec/gsd-$d" &
		done
		exec gnome-shell --x11
		;;
	custom) exec "$HOME/.xsession" ;;
	*) echo "Unknown desktop $1"; exit 1 ;;
	esac
}

if [ "${1:-}" = remove ]; then
	pkgs=$(desktop_packages "$2")
	[ -n "$pkgs" ] || { echo "Desktop $2 is not available on $DISTRO"; exit 1; }
	echo "== Remove desktop $2"
	desktop_remove_packages "$2" || exit
	[ "$2" = lindeck ] && bash /run/lindeck/distro/lindeck-wm-setup.sh remove
	exit 0
fi

if [ "${1:-}" = install ]; then
	pkgs=$(desktop_packages "$2")
	[ -n "$pkgs" ] || { echo "Desktop $2 is not available on $DISTRO"; exit 1; }
	echo "== Install desktop $2"
	# shellcheck disable=SC2086
	desktop_install_packages "$2" $pkgs
	[ "$2" = lindeck ] && bash /run/lindeck/distro/lindeck-wm-setup.sh
	command -v "$(desktop_binary "$2")" >/dev/null || { echo "$(desktop_binary "$2") is not installed"; exit 1; }
fi
