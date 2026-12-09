#!/bin/bash
# NixOS: puts LinDeck's module in /etc/nixos (lindeck.nix), writes this installation's settings
# (lindeck-local.nix) and rebuilds the system. Runs as root in the gVisor sandbox.
#   nixos-setup.sh base      the user account and the settings for the sandbox (Install NixOS)
#   nixos-setup.sh session   and what LinDeck's session needs (Set Up LinDeck's Session)
#   nixos-setup.sh desktop   and MATE, Orca and Firefox (Install LinDeck's Desktop)
# A later base or session setup keeps the desktop of an earlier desktop setup.
set -euo pipefail
. /run/lindeck/distro/distro.sh
# lindeck_helpers.
. /run/lindeck/distro/session-base.sh
MODE=${1:-base}
LOCAL=/etc/nixos/lindeck-local.nix
if [ "$MODE" = base ]; then steps 3; else steps 4; fi

# Until LinDeck's module is in the system: builds as root (see nixos-lindeck.nix), and name servers.
# The image's /etc/resolv.conf links to systemd-resolved's, which doesn't run in the sandbox.
export NIX_CONFIG="build-users-group ="
if [ ! -e /etc/resolv.conf ]; then
	rm -f /etc/resolv.conf
	printf 'nameserver 1.1.1.1\nnameserver 8.8.8.8\n' >/etc/resolv.conf
fi

step "Waiting for NixOS to start"
# The first start registers the image's store paths (register-nix-paths) and unpacks nixpkgs
# (nix-channel-init), which fails with the image's build users: it runs again with builds as root.
for _ in $(seq 600); do
	# systemd answers once its control socket is up.
	systemctl show -P Version >/dev/null 2>&1 && break
	sleep 1
done
for _ in $(seq 600); do
	if [ ! -e /nix-path-registration ] &&
		[ "$(systemctl show -P ActiveState nix-channel-init.service)" != activating ]; then
		break
	fi
	sleep 1
done
if [ ! -e /var/lib/nixos/did-channel-init ]; then
	systemctl set-environment "NIX_CONFIG=$NIX_CONFIG"
	systemctl restart nix-channel-init.service || true
	systemctl unset-environment NIX_CONFIG
fi
systemctl start nix-daemon.socket
if [ -e /nix-path-registration ] || [ ! -e /var/lib/nixos/did-channel-init ]; then
	systemctl --no-pager status register-nix-paths.service nix-channel-init.service || true
	echo "NixOS didn't finish its first start."
	exit 1
fi

step "Writing LinDeck's NixOS module"
install -m 644 /run/lindeck/distro/nixos-lindeck.nix /etc/nixos/lindeck.nix
read -r uid gid </run/lindeck/app-ids
session=false
desktop=false
grep -qs 'lindeck.session.enable = true' "$LOCAL" && session=true
grep -qs 'lindeck.desktop.enable = true' "$LOCAL" && desktop=true
case "$MODE" in
session) session=true ;;
desktop) session=true desktop=true ;;
esac
cat >"$LOCAL" <<EOF
# Written by LinDeck (nixos-setup.sh): the IDs of LinDeck's Android app, which the user account has,
# and what Set Up LinDeck's Session and Install LinDeck's Desktop turned on.
{
  lindeck.uid = $uid;
  lindeck.gid = $gid;
  lindeck.session.enable = $session;
  lindeck.desktop.enable = $desktop;
}
EOF
chmod 644 "$LOCAL"
if ! grep -q './lindeck.nix' /etc/nixos/configuration.nix; then
	echo "/etc/nixos/configuration.nix doesn't import ./lindeck.nix: add it to imports, then run this again."
	exit 1
fi

step "Building the system"
nixos-rebuild switch
# The system's /etc/static: LinDeck's scripts read /etc/os-release.
. /etc/os-release
echo "$PRETTY_NAME"

if [ "$MODE" != base ]; then
	step "Installing the LinDeck helpers"
	lindeck_helpers
	echo "LinDeck's session is set up. Start it in the app."
else
	echo "NixOS is installed. Open Terminal for a root shell. The system's configuration is"
	echo "/etc/nixos/configuration.nix; apply changes with nixos-rebuild switch."
fi
