#!/bin/sh
# lindeck-wine-fix: Wine's own C runtime back in a Wine folder's system32 (WINEPREFIX, or ~/.wine).
# winetricks' Visual C++ runtime verbs (vcrun2015 to vcrun2022, ucrtbase2019) copy Microsoft's x64
# DLLs into system32 and have Wine prefer them. Hangover's Wine programs there (explorer, start, cmd)
# are arm64 and can't load x64 DLLs: Wine then has no display driver and every program fails. Wine's
# arm64 copies go back; 64-bit programs use Wine's runtime (through ARM64EC), and 32-bit programs
# keep Microsoft's in syswow64. windows-setup.sh installs this; winetricks (LinDeck's wrapper) and
# Audiogame Manager's FEXLoader run it.
prefix=${WINEPREFIX:-$HOME/.wine}
system32=$prefix/drive_c/windows/system32
builtin=/usr/lib/wine/aarch64-windows
[ -d "$system32" ] && [ -d "$builtin" ] || exit 0
for f in "$system32"/ucrtbase.dll "$system32"/vcruntime140*.dll "$system32"/msvcp140*.dll "$system32"/concrt140.dll \
	"$system32"/vcomp140.dll "$system32"/vccorlib140.dll "$system32"/atl140.dll "$system32"/api-ms-win-crt-*.dll; do
	[ -f "$f" ] || continue
	wine_copy=$builtin/${f##*/}
	[ -f "$wine_copy" ] || continue
	cmp -s "$f" "$wine_copy" && continue
	# The PE header's machine field: 8664 (x64).
	pe=$(od -An -tu4 -j60 -N4 "$f" | tr -d ' ')
	[ "$(od -An -tx2 -j$((pe + 4)) -N2 "$f" | tr -d ' ')" = 8664 ] || continue
	cp -f "$wine_copy" "$f"
done
exit 0
