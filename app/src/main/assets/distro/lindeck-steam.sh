#!/bin/bash
# lindeck-steam [steam:// URL or client arguments]: Valve's arm64 Steam client (steam-setup.sh), in
# Steam's Deck interface (-gamepadui -steamdeck -steamos3), or its desktop interface with
# LINDECK_STEAM_UI=desktop (~/.config/lindeck/steam.conf). Installs the client at the first start.
# liblindeck-hid.so's lindeck-steam.c works around what Android and proot refuse the client
# (LINDECK_STEAM=1); lindeck-steam-services.py provides the D-Bus services SteamOS has.
set -u
LIB=/usr/local/lib/lindeck-steam
STEAM_ROOT=${STEAM_ROOT:-$HOME/.local/share/Steam}
CONF=$HOME/.config/lindeck/steam.conf
# shellcheck disable=SC1090
[ -r "$CONF" ] && . "$CONF"
CHANNEL=$(cat "$STEAM_ROOT/package/beta" 2>/dev/null || echo steamdeck_stable)
LOG=${XDG_RUNTIME_DIR:-/tmp}/lindeck-steam.log

client_running() {
	pgrep -u "$(id -u)" -x steam >/dev/null 2>&1
}

# A second start passes its arguments (steam:// URLs) to the running client.
if client_running; then
	exec "$STEAM_ROOT/steamrtarm64/steam" "$@"
fi

if [ ! -x "$STEAM_ROOT/steamrtarm64/steam" ]; then
	echo "Installing the Steam client"
	python3 "$LIB/steam-install.py" "$STEAM_ROOT" "$CHANNEL" || exit 1
fi
mkdir -p "$HOME/.steam"
ln -sfn "$STEAM_ROOT" "$HOME/.steam/root"
ln -sfn "$STEAM_ROOT" "$HOME/.steam/steam"
ln -sfn "$STEAM_ROOT/steamrtarm64" "$HOME/.steam/bin64"
ln -sfn "$STEAM_ROOT/steamrtarm64" "$HOME/.steam/binarm64"
ln -sfn "$STEAM_ROOT/linuxarm64" "$HOME/.steam/sdkarm64"
ln -sfn "$STEAM_ROOT/linux64" "$HOME/.steam/sdk64"
ln -sfn "$STEAM_ROOT/linux32" "$HOME/.steam/sdk32"
ln -sfn "$STEAM_ROOT/steamrtarm64" "$STEAM_ROOT/steamrtarm32"

# What an earlier client left: .crash opens the updater, the browser's locks blank the interface.
rm -f "$STEAM_ROOT/.crash" "$STEAM_ROOT/steam.pid" "$STEAM_ROOT"/config/htmlcache/Singleton* \
	/tmp/steam_chrome_shmem_uid"$(id -u)"* 2>/dev/null
rm -rf /tmp/.com.valvesoftware.Steam.* "/tmp/.lindeck-steam-net-$(id -u)" 2>/dev/null

# Compatibility tools for games (Valve's ARM64 Proton) and SteamOS's services. The services need a
# system bus: proot sessions of the X desktops have none.
python3 "$LIB/steam-compat.py" "$STEAM_ROOT" || true
if ! dbus-send --system --dest=org.freedesktop.DBus --print-reply / org.freedesktop.DBus.ListNames >/dev/null 2>&1 &&
	[ -r /run/lindeck/distro/desktops.sh ]; then
	(. /run/lindeck/distro/desktops.sh && lindeck_system_bus) >/dev/null 2>&1
fi
python3 "$LIB/lindeck-steam-services.py" &
SERVICES=$!
trap 'kill "$SERVICES" 2>/dev/null' EXIT

export LINDECK_STEAM=1
# The browser exposes its interface to screen readers (AT-SPI) from the start.
export ACCESSIBILITY_ENABLED=1
export STEAM_RUNTIME=1 STEAM_STEAMRT_RECURSION_GUARD=1
export LD_LIBRARY_PATH="$STEAM_ROOT/steamrtarm64:$STEAM_ROOT/steamrtarm64/panorama"
export PATH="$LIB/bin:$PATH"
export SDL_VIDEO_X11_DGAMOUSE=0
# SDL creates the client's windows through EGL: Mesa's GLX calls an unset function for Zink's
# screens when SDL asks for the swap interval.
export SDL_VIDEO_FORCE_EGL=1 SDL_VIDEO_X11_FORCE_EGL=1
export STEAMOS_STEAM_SHUTDOWN_SENTINEL="$HOME/.steam-shutdown" STEAMOS_STEAM_REBOOT_SENTINEL="$HOME/.steam-reboot"
# Without Zink (no GPU support, or gVisor), OpenGL uses the processor.
[ "${MESA_LOADER_DRIVER_OVERRIDE:-}" = zink ] || export LIBGL_ALWAYS_SOFTWARE=1

# Valve's ARM64 Proton, for Windows games, until it's installed.
[ -f "$STEAM_ROOT/steamapps/appmanifest_4427310.acf" ] || set -- "$@" steam://install/4427310

UI=(-gamepadui -steamdeck -steamos3)
[ "${LINDECK_STEAM_UI:-deck}" = desktop ] && UI=()
# The browser draws with the processor; LINDECK_STEAM_CEF replaces these arguments.
read -r -a CEF <<<"${LINDECK_STEAM_CEF:--cef-disable-gpu}"

: >"$LOG"
for _ in 1 2 3 4 5 6; do
	"$STEAM_ROOT/steamrtarm64/steam" "${UI[@]}" -clientbeta "$CHANNEL" -no-cef-sandbox -cef-ozone-platform=x11 \
		-cef-force-accessibility "${CEF[@]}" "$@" >>"$LOG" 2>&1
	status=$?
	echo "lindeck-steam: the client exited with status $status" >>"$LOG"
	# 42: restart after an update.
	[ "$status" = 42 ] || break
	CHANNEL=$(cat "$STEAM_ROOT/package/beta" 2>/dev/null || echo "$CHANNEL")
done
rm -f "$HOME/.steam-shutdown" "$HOME/.steam-reboot"
exit "$status"
