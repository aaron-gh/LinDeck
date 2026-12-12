#!/bin/bash
# Install Steam: Valve's arm64 Steam client with what it needs here: OpenAL, lsof, LinDeck's launcher
# (lindeck-steam), D-Bus services SteamOS has (lindeck-steam-services.py), SteamOS's helper programs
# as stubs, and compatibility tools that run games through Valve's ARM64 Proton (steam-compat.py).
# The client's own workarounds are in liblindeck-hid.so (lindeck-steam.c). Runs as root; safe to run
# again.
set -euo pipefail
. /run/lindeck/distro/distro.sh
steps 4
LIB=/usr/local/lib/lindeck-steam

step "Installing the programs Steam needs"
if [ "$(uname -m)" != aarch64 ]; then
	echo "Steam is for arm64 installations."
	exit 1
fi
case "$DISTRO" in
debian | ubuntu)
	pkg_install lsof pciutils libopenal1 python3 python3-dbus python3-gi ca-certificates xdg-utils zenity libvulkan1 \
		libgl1 libegl1 libgbm1 libgles2 libpulse0 libnss3 libxss1 libxtst6 libxrandr2 libxcomposite1 \
		libxdamage1 libxkbcommon0 libasound2t64 2>/dev/null ||
		pkg_install lsof pciutils libopenal1 python3 python3-dbus python3-gi ca-certificates xdg-utils zenity libvulkan1 \
			libgl1 libegl1 libgbm1 libgles2 libpulse0 libnss3 libxss1 libxtst6 libxrandr2 libxcomposite1 \
			libxdamage1 libxkbcommon0 libasound2
	;;
fedora)
	pkg_install lsof pciutils openal-soft python3 python3-dbus python3-gobject ca-certificates xdg-utils zenity \
		vulkan-loader mesa-libGL mesa-libEGL mesa-libgbm pulseaudio-libs nss libXScrnSaver libXtst
	;;
arch)
	pkg_install lsof pciutils openal python python-dbus python-gobject ca-certificates xdg-utils zenity vulkan-icd-loader \
		mesa libpulse nss libxss libxtst
	;;
*)
	echo "Steam is for Debian, Ubuntu, Fedora and Arch Linux ARM."
	exit 1
	;;
esac

step "Installing LinDeck's Steam launcher"
install -d "$LIB" "$LIB/bin"
install -m 755 /run/lindeck/distro/lindeck-steam.sh /usr/local/bin/lindeck-steam
install -m 644 /run/lindeck/distro/steam-install.py /run/lindeck/distro/steam-compat.py \
	/run/lindeck/distro/lindeck-steam-services.py "$LIB/"
install -m 755 /run/lindeck/distro/lindeck-proton.sh "$LIB/lindeck-proton"
install -m 755 /run/lindeck/distro/lindeck-fex.py "$LIB/lindeck-fex"
# SteamOS's helper programs, which the client calls in Deck mode: here they report that there's
# nothing to update or select.
for stub in steamos-update steamos-select-branch steamos-session-select jupiter-biosupdate jupiter-dock-updater \
	steamos-reboot steamos-set-timezone; do
	install -m 755 /run/lindeck/distro/steamos-stub.sh "$LIB/bin/$stub"
done
# Some by absolute path. Not the helpers that format storage or reset the system.
install -d /usr/bin/steamos-polkit-helpers
for stub in steamos-update steamos-select-branch jupiter-biosupdate jupiter-dock-updater steamos-priv-write \
	steamos-set-timezone steamos-set-hostname jupiter-check-support; do
	install -m 755 /run/lindeck/distro/steamos-stub.sh "/usr/bin/steamos-polkit-helpers/$stub"
done
install -d /usr/share/applications
cat >/usr/share/applications/lindeck-steam.desktop <<'EOF'
[Desktop Entry]
Type=Application
Name=Steam
Comment=Valve's Steam client
Exec=lindeck-steam %U
Icon=steam
Terminal=false
Categories=Game;
MimeType=x-scheme-handler/steam;x-scheme-handler/steamlink;
EOF
command -v update-desktop-database >/dev/null && update-desktop-database -q /usr/share/applications 2>/dev/null || true

step "Installing the Steam client"
# An installed client updates itself.
[ -x /home/user/.local/share/Steam/steamrtarm64/steam ] || python3 "$LIB/steam-install.py" /home/user/.local/share/Steam
chown -R user:user /home/user/.local /home/user/.steam 2>/dev/null || true

step "Checking the client's libraries"
missing=$(cd /home/user/.local/share/Steam/steamrtarm64 &&
	for f in steam steamwebhelper *.so; do
		LD_LIBRARY_PATH=.:panorama ldd "$f" 2>/dev/null | awk '/not found/ {print $1}'
	done | sort -u | tr '\n' ' ')
if [ -n "$missing" ]; then
	echo "Libraries the Steam client needs that aren't installed: $missing"
fi
echo "Steam installed: start it from the applications menu or with lindeck-steam."
