#!/bin/bash
# lindeck-proton VERB ARGS: Steam's compatibility tool for Windows games (steam-compat.py): Valve's
# ARM64 Proton, which runs the game's x86 code through FEX inside Wine. Ported in part from DroidDeck's
# droiddeck-proton (GPL-3.0).
verb=$1
shift
# Steam's Direct3D driver query in prefix 0 fails here and would start Wine for nothing.
case "$verb:${1##*/}:${STEAM_COMPAT_DATA_PATH%/}" in
run:d3ddriverquery64.exe:*/compatdata/0 | run:d3ddriverquery.exe:*/compatdata/0) exit 1 ;;
esac
steam_root=${STEAM_COMPAT_CLIENT_INSTALL_PATH:-$HOME/.local/share/Steam}

# The newest ARM64 Proton in Steam's libraries.
libraries=$(printf '%s\n' "$steam_root"
	sed -n 's/^[[:space:]]*"path"[[:space:]]*"\(.*\)"[[:space:]]*$/\1/p' "$steam_root/steamapps/libraryfolders.vdf" 2>/dev/null)
depot=
for name in "Proton Experimental (ARM64)" "Proton 11.0 (ARM64)"; do
	best=-1
	while IFS= read -r library; do
		candidate="$library/steamapps/common/$name"
		[ -d "$candidate/files/bin-arm64" ] && [ -x "$candidate/proton" ] || continue
		build=0
		read -r build _ <"$candidate/version" 2>/dev/null
		case $build in "" | *[!0-9]*) build=0 ;; esac
		if [ "$build" -gt "$best" ]; then
			depot=$candidate
			best=$build
		fi
	done <<<"$libraries"
	[ -n "$depot" ] && break
done
if [ -z "$depot" ]; then
	echo "lindeck-proton: Proton Experimental (ARM64) isn't installed yet; Steam is downloading it." >&2
	"$steam_root/steamrtarm64/steam" steam://install/4427310 >/dev/null 2>&1 &
	exit 1
fi

# The client's libraries aren't the game's.
kept=
IFS=:
for d in ${LD_LIBRARY_PATH:-}; do
	case $d in "" | */steamrtarm64 | */steamrtarm64/*) ;; *) kept=${kept:+$kept:}$d ;; esac
done
unset IFS
if [ -n "$kept" ]; then export LD_LIBRARY_PATH=$kept; else unset LD_LIBRARY_PATH; fi

# Wine's server does the synchronization: esync and fsync need eventfd limits and futex_waitv,
# which Android doesn't give apps, and there's no /dev/ntsync.
export PROTON_NO_ESYNC=1 PROTON_NO_FSYNC=1 PROTON_NO_NTSYNC=1 WINEESYNC=0 WINEFSYNC=0
export PROTON_USE_PIPEWIRE=0 PROTON_DISABLE_NVAPI=1
export VKD3D_FEATURE_LEVEL=${VKD3D_FEATURE_LEVEL:-12_0}
export DOTNET_GCRegionRange=800000000 DOTNET_EnableWriteXorExecute=0
export GLIBC_TUNABLES=glibc.pthread.rseq=0
export WINEDLLOVERRIDES="${WINEDLLOVERRIDES:+$WINEDLLOVERRIDES;}tabtip.exe=d"
export vblank_mode=0
# The client's window settings (lindeck-steam) aren't the game's.
unset SDL_VIDEO_FORCE_EGL SDL_VIDEO_X11_FORCE_EGL
exec "$depot/proton" "$verb" "$@"
