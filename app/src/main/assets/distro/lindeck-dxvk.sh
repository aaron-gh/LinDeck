#!/bin/bash
# lindeck-dxvk [on|off]: DXVK (Direct3D 8 to 11 on Vulkan, from Hangover's release) in a Wine
# prefix: $WINEPREFIX, or ~/.wine. "on" (the default) copies its DLLs into the prefix, ARM64EC
# builds for 64-bit programs and x86 builds for 32-bit ones, and has Wine load them; "off" goes
# back to Wine's own Direct3D (wined3d). Needs GPU support (Turnip) for Vulkan.
set -euo pipefail
PREFIX=${WINEPREFIX:-$HOME/.wine}
DLLS=(d3d8 d3d9 d3d10core d3d11 dxgi)
ARCHIVE=$(ls /usr/local/lib/lindeck-wine/dxvk-*.tar.gz 2>/dev/null | head -1)
if [ -z "$ARCHIVE" ]; then
	echo "DXVK isn't installed: install Windows support first." >&2
	exit 1
fi
if [ ! -f "$PREFIX/system.reg" ]; then
	echo "Creating the Wine prefix $PREFIX"
	WINEPREFIX=$PREFIX wineboot -i
fi
case "${1:-on}" in
on)
	work=$(mktemp -d)
	trap 'rm -rf "$work"' EXIT
	tar -xzf "$ARCHIVE" -C "$work" --strip-components=1
	for dll in "${DLLS[@]}"; do
		cp -f "$work/arm64ec/$dll.dll" "$PREFIX/drive_c/windows/system32/"
		cp -f "$work/x32/$dll.dll" "$PREFIX/drive_c/windows/syswow64/"
		WINEPREFIX=$PREFIX wine reg add 'HKCU\Software\Wine\DllOverrides' /v "$dll" /d native,builtin /f >/dev/null
	done
	echo "DXVK $(basename "$ARCHIVE" .tar.gz | sed 's/^dxvk-//') is on in $PREFIX"
	;;
off)
	for dll in "${DLLS[@]}"; do
		WINEPREFIX=$PREFIX wine reg delete 'HKCU\Software\Wine\DllOverrides' /v "$dll" /f >/dev/null 2>&1 || true
		rm -f "$PREFIX/drive_c/windows/system32/$dll.dll" "$PREFIX/drive_c/windows/syswow64/$dll.dll"
	done
	# Wine's own DLLs in place of DXVK's.
	WINEPREFIX=$PREFIX wineboot -u
	echo "DXVK is off in $PREFIX"
	;;
*)
	echo "Usage: lindeck-dxvk [on|off]" >&2
	exit 2
	;;
esac
