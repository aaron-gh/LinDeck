#!/bin/bash
# Hybrid and gVisor installations: runs as root in the gVisor sandbox after setup.sh and at each
# session start. Usage: sandbox-setup.sh hybrid|gvisor
set -u
MODE=${1:-gvisor}

# File owners are real in the sandbox. The home folder is the user's (whose ID LinDeck sets to the
# app's); files LinDeck writes from Android must be readable by everyone.
uid=$(id -u user 2>/dev/null) && [ "$(stat -c %u /home/user 2>/dev/null)" != "$uid" ] && chown -R user:user /home/user

# Flatpak apps (gVisor installations): USB security keys (SecurityKeys.java). Their runtime has its
# own /etc, so the library that /etc/ld.so.preload names comes through LD_PRELOAD.
if [ "$MODE" = gvisor ] && command -v flatpak >/dev/null; then
	flatpak override --system --filesystem=/run/lindeck/hid --filesystem=/run/lindeck/lib:ro \
		--env=LD_PRELOAD=/run/lindeck/lib/liblindeck-hid.so
fi

# NixOS: LinDeck's NixOS module (nixos-lindeck.nix) has the rest; /etc is NixOS's.
if grep -qs '^ID=nixos' /etc/os-release; then
	chmod 755 / 2>/dev/null
	exit 0
fi
chmod 644 /etc/resolv.conf /etc/hosts /etc/hostname /etc/passwd /etc/group 2>/dev/null
chmod 755 / 2>/dev/null
[ -f /etc/pulse/client.conf.d/lindeck.conf ] && chmod 644 /etc/pulse/client.conf.d/lindeck.conf

# Locales: localedef keeps writing its archive after hard-linking it into place, and hard links in
# the sandbox are copies (Android forbids them), so the archive stays empty. Each locale in
# /etc/locale.gen is made as a folder instead (glibc reads folders after the archive).
if [ -f /etc/locale.gen ] && command -v localedef >/dev/null; then
	grep -E '^[[:space:]]*[^#[:space:]]' /etc/locale.gen | while read -r name charset; do
		lang=${name%%.*}
		lang=${lang%%@*}
		mod=
		case "$name" in *@*) mod=@${name#*@} ;; esac
		folder=/usr/lib/locale/$lang.$(printf '%s' "${charset:-UTF-8}" | tr -d -- - | tr A-Z a-z)$mod
		[ -d "$folder" ] || localedef --no-archive -i "$lang$mod" -f "${charset:-UTF-8}" "$folder" 2>/dev/null \
			|| echo "sandbox-setup.sh: locale $name not made"
	done
	[ -f /usr/lib/locale/locale-archive ] && chmod 644 /usr/lib/locale/locale-archive
fi

# Package installs start and restart services (setup.sh blocks this while it runs, for proot).
grep -qsx 'exit 101' /usr/sbin/policy-rc.d && rm -f /usr/sbin/policy-rc.d

# gVisor installations: bubblewrap and sudo work in the sandbox; LinDeck's proot replacements go.
if [ "$MODE" = gvisor ]; then
	grep -qs 'Installed by LinDeck' /usr/local/bin/bwrap && rm -f /usr/local/bin/bwrap
fi

# systemd in a sandbox: no kernel modules, sysctl, udev or consoles. Fenrir is started by the
# console session (console-host.py), not as a service. /tmp is the sandbox's tmpfs already, with
# the X socket folder of LinDeck's X server mounted in it (GVisor.java): systemd's tmp.mount would
# hide that. LinDeck's session is the display: no display manager (Fedora's GNOME Shell brings GDM).
if [ -d /etc/systemd/system ]; then
	for unit in systemd-udevd.service systemd-udevd-control.socket systemd-udevd-kernel.socket \
		systemd-sysctl.service systemd-modules-load.service run-lock.mount console-getty.service \
		getty@tty1.service fenrir.service tmp.mount display-manager.service gdm.service sddm.service \
		lightdm.service; do
		ln -sfn /dev/null "/etc/systemd/system/$unit"
	done
	systemctl stop tmp.mount display-manager.service gdm.service sddm.service lightdm.service 2>/dev/null
fi

# LinDeck's seat (VirtualSeat.java, desktops.sh): LinDeck's logind (lindeck-logind.py) has the name
# org.freedesktop.login1 on this system bus and gives the Wayland compositor its devices; systemd's
# has no seat or session to manage in the sandbox.
if [ -d /etc/systemd/system ]; then
	ln -sfn /dev/null /etc/systemd/system/systemd-logind.service
	systemctl stop systemd-logind.service 2>/dev/null
fi
mkdir -p /etc/dbus-1/system.d
cat >/etc/dbus-1/system.d/lindeck-logind.conf <<'EOF'
<!DOCTYPE busconfig PUBLIC "-//freedesktop//DTD D-Bus Bus Configuration 1.0//EN"
 "http://www.freedesktop.org/standards/dbus/1.0/busconfig.dtd">
<!-- LinDeck: LinDeck's logind (lindeck-logind.py), run by the session's user, and the NetworkManager
     stand-in for Steam (lindeck-steam-services.py) where the sandbox has none. -->
<busconfig>
  <policy context="default">
    <allow own="org.freedesktop.login1"/>
    <allow send_destination="org.freedesktop.login1"/>
    <allow own="org.freedesktop.NetworkManager"/>
    <allow send_destination="org.freedesktop.NetworkManager"/>
  </policy>
</busconfig>
EOF
dbus-send --system --type=method_call --dest=org.freedesktop.DBus / org.freedesktop.DBus.ReloadConfig 2>/dev/null
# The folders of the session's files, which LinDeck's logind writes for sd-login, and of LINDA's key
# helper's socket (linda-keyd): the session user's. This file's name comes before systemd.conf's,
# whose lines for the same folders it overrides.
mkdir -p /etc/tmpfiles.d
cat >/etc/tmpfiles.d/lindeck-logind.conf <<'EOF'
# LinDeck: LinDeck's logind and linda-keyd, run by the session's user.
d /run/systemd/sessions 0755 user user -
d /run/systemd/users 0755 user user -
d /run/systemd/seats 0755 user user -
d /run/linda-keyd 0755 user user -
EOF
systemd-tmpfiles --create /etc/tmpfiles.d/lindeck-logind.conf 2>/dev/null

# Docker: image layers on app storage need the vfs storage driver (overlayfs needs device nodes and
# trusted.* attributes); there are no iptables or bridges, so containers use --network host.
mkdir -p /etc/docker
[ -f /etc/docker/daemon.json ] || cat >/etc/docker/daemon.json <<'EOF'
{
  "storage-driver": "vfs",
  "iptables": false,
  "ip6tables": false,
  "bridge": "none",
  "ip-forward": false
}
EOF

# polkit: members of the sudo group manage the system, as LinDeck's user is (systemctl, udisks).
if [ -d /etc/polkit-1 ]; then
	mkdir -p /etc/polkit-1/rules.d
	cat >/etc/polkit-1/rules.d/50-lindeck.rules <<'EOF'
// LinDeck: members of the sudo group may manage the system.
polkit.addRule(function(action, subject) {
    if (subject.isInGroup("sudo")) return polkit.Result.YES;
});
EOF
	chmod 644 /etc/polkit-1/rules.d/50-lindeck.rules
	id polkitd >/dev/null 2>&1 && chown polkitd:root /etc/polkit-1/rules.d
	chmod 700 /etc/polkit-1/rules.d
fi

# Hybrid: the desktop (proot) uses the sandbox's system bus, through a second socket in LinDeck's
# private run folder (bound at /run/dbus/system_bus_socket under proot).
if [ "$MODE" = hybrid ] && [ -d /etc/systemd/system ]; then
	mkdir -p /etc/systemd/system/dbus.socket.d
	cat >/etc/systemd/system/dbus.socket.d/lindeck.conf <<'EOF'
[Socket]
ListenStream=/run/lindeck/system_bus_socket
SocketMode=0666
EOF
fi
exit 0
