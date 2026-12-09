#!/bin/bash
# NixOS: builds LINDA from its own Nix flake (github:getlinda/linda) into the Nix profile
# /nix/var/nix/profiles/linda, and puts LinDeck's wrapper at /opt/linda/bin/linda. Nix downloads what
# cache.nixos.org has and builds the rest on the phone: LINDA's engine, its Python code and eSpeak NG.
# Runs as root. Run again to update LINDA.
#   LINDA_COMMIT: that commit of LINDA instead of the newest.
set -euo pipefail
. /run/lindeck/distro/distro.sh
steps 2
PROFILE=/nix/var/nix/profiles/linda

step "Building LINDA"
# systemd listens on the Nix daemon's socket again after the sandbox starts.
for _ in $(seq 120); do
	systemctl show -P Version >/dev/null 2>&1 && break
	sleep 1
done
systemctl start nix-daemon.socket
# The newest commit, looked up here: Nix sees no network interface in the sandbox, so it would keep
# using the commit it looked up first.
COMMIT=${LINDA_COMMIT:-$(python3 -c '
import json, urllib.request
with urllib.request.urlopen("https://api.github.com/repos/getlinda/linda/commits/HEAD", timeout=60) as r:
    print(json.load(r)["sha"])
')}
echo "LINDA commit $COMMIT"
# The flake's package without its test phases: the key capture helper's tests (linda-keyd, which
# LinDeck doesn't use: keys come through X) need SO_PEERPIDFD, which the sandbox doesn't have, and
# the install check runs the programs under strace with injected faults.
# The download settings of LinDeck's module (nixos-lindeck.nix), for systems set up before it had them.
nix build --impure --option substitute true --option connect-timeout 30 --option download-attempts 5 \
	--profile "$PROFILE" --expr "
let
  p = (builtins.getFlake \"github:getlinda/linda/$COMMIT\").packages.\${builtins.currentSystem};
  untested = d: d.overrideAttrs (_: { doCheck = false; doInstallCheck = false; });
in
untested (p.linda.override { libraries = untested p.linda-libraries; })"
# libpulse from LINDA's nixpkgs, for LINDA's PulseAudio output (LinDeck's wrapper names it in
# LINDA_PULSE_LIB). The link keeps it from garbage collection.
install -d /opt/linda
nix build --impure --option substitute true --option connect-timeout 30 --option download-attempts 5 \
	--out-link /opt/linda/libpulse --expr "
(builtins.getFlake \"github:getlinda/linda/$COMMIT\").inputs.nixpkgs.legacyPackages.\${builtins.currentSystem}.libpulseaudio"

step "Installing LINDA"
install -d /opt/linda/bin
ln -sfn "$PROFILE/bin/linda" /opt/linda/bin/linda.real
install -m 755 /run/lindeck/distro/linda-wrapper.sh /opt/linda/bin/linda
# Earlier builds more than a day old go at the next garbage collection.
nix profile wipe-history --profile "$PROFILE" --older-than 1d 2>/dev/null || true
echo "LINDA is installed."
