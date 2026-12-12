#!/bin/bash
# Installs Windows support (Debian and Ubuntu): Hangover's Wine for arm64, which runs x86_64 Windows
# programs through FEX (ARM64EC) and 32-bit ones through FEX or box64 (WoW64), with the libraries it
# recommends and those Audiogame Manager's dependency lists name for Wine; nvdaControllerClient
# DLLs as Wine builtin DLLs, which Wine loads in place of the copies programs ship, so that programs
# that speak through NVDA speak through Speech Dispatcher (nvda-speech.py, started with the session);
# Wine Mono, for .NET programs; and winetricks. Wine needs liblindeck-hid.so's executable page copies (lindeck-exec.c).
# Runs as root inside proot; safe to run again.
set -euo pipefail
. /run/lindeck/distro/distro.sh
steps 5
HANGOVER=11.16
# The Wine Mono release this Wine asks for (dlls/appwiz.cpl/addons.c).
MONO=11.3.0
WINETRICKS=20260125
CACHE=/var/cache/lindeck-wine
LIB=/usr/local/lib/lindeck-wine

. /etc/os-release
case "$DISTRO:${VERSION_CODENAME:-}" in
debian:trixie) RELEASE=debian13_trixie ;;
debian:bookworm) RELEASE=debian12_bookworm ;;
ubuntu:resolute) RELEASE=ubuntu2604_resolute ;;
ubuntu:questing) RELEASE=ubuntu2510_questing ;;
ubuntu:noble) RELEASE=ubuntu2404_noble ;;
*)
	echo "Windows support is for Debian 13 and Ubuntu 26.04; this is ${PRETTY_NAME:-$DISTRO}."
	exit 1
	;;
esac

step "Downloading Wine"
ARCHIVE=hangover_${HANGOVER}_${RELEASE}_arm64.tar
install -d "$LIB"
DEBS=()
# The download only when this Hangover release isn't installed yet.
case "$(dpkg-query -W -f='${Version}' hangover-wine 2>/dev/null || true)" in
"$HANGOVER"~* | "$HANGOVER") ;;
*)
	rm -rf "$CACHE"
	install -d "$CACHE"
	curl -fL --retry 3 -o "$CACHE/$ARCHIVE" \
		"https://github.com/AndreRH/hangover/releases/download/hangover-$HANGOVER/$ARCHIVE"
	tar -C "$CACHE" -xf "$CACHE/$ARCHIVE"
	rm -f "$CACHE/$ARCHIVE"
	DEBS=("$CACHE"/hangover-wine_*.deb "$CACHE"/hangover-libarm64ecfex_*.deb "$CACHE"/hangover-libwow64fex_*.deb
		"$CACHE"/hangover-wowbox64_*.deb)
	;;
esac

step "Installing Wine"
pkg_refresh
# Wine, FEX for x86_64 (ARM64EC) and 32-bit programs, and box64 for 32-bit programs (the default).
# Speech Dispatcher's Python module for nvda-speech.py; SDL for game controllers.
apt_get install -y "${DEBS[@]}" cabextract unzip p7zip-full xz-utils curl ca-certificates speech-dispatcher \
	python3-speechd libsdl2-2.0-0
# What Wine recommends, which LinDeck's installations don't install by themselves (setup.sh): TLS for
# HTTPS, fonts, the X extensions, Kerberos, printing, ODBC, cameras, ALSA's plugins.
recommended=()
IFS=, read -r -a alternatives <<<"$(dpkg-query -W -f='${Recommends}' hangover-wine 2>/dev/null)"
for alternative in "${alternatives[@]}"; do
	# The alternatives, with Debian 13's and Ubuntu's renamed packages of the same libraries
	# (libcups2t64 for libcups2, libodbc2 for libodbc1).
	for name in $(printf '%s' "$alternative" | sed 's/([^)]*)//g; s/|/ /g; s/libodbc1/libodbc1 libodbc2/'); do
		for package in "$name" "${name}t64"; do
			if pkg_available "$package"; then
				recommended+=("$package")
				continue 3
			fi
		done
	done
done
# What Audiogame Manager's dependency installers (wine/install-dependencies-*.sh) add for Wine on
# other systems, for arm64 Wine: GStreamer for games' music and video, MP3 and OpenAL, Mesa, and
# the tools winetricks and game installers use.
extra=()
for alternative in "gstreamer1.0-plugins-base" "gstreamer1.0-plugins-good" "gstreamer1.0-plugins-bad" \
	"gstreamer1.0-plugins-ugly" "gstreamer1.0-libav" "gstreamer1.0-pulseaudio" "libmpg123-0t64 libmpg123-0" \
	"libopenal1" "libpng16-16t64 libpng16-16" "libjpeg62-turbo libjpeg8" "libgnutls30t64 libgnutls30" \
	"libwbclient0" "libpulse0" "libncurses6" "libgl1-mesa-dri" "libglx-mesa0" "libasound2-plugins" "dos2unix" \
	"xdg-utils" "wget" "sox" "sqlite3" "gawk" "dialog" "w3m"; do
	for name in $alternative; do
		if pkg_available "$name"; then
			extra+=("$name")
			break
		fi
	done
done
apt_get install -y "${recommended[@]}" "${extra[@]}"
# DXVK (Direct3D 8 to 11 on Vulkan), for a GPU driver.
if [ ${#DEBS[@]} -gt 0 ]; then
	rm -f "$LIB"/dxvk-*.tar.gz
	cp -f "$CACHE"/dxvk-*.tar.gz "$LIB/" 2>/dev/null || true
fi
rm -rf "$CACHE"
# Wine Mono for arm64 Wine (arm64, x86 and x86_64 programs), unpacked where Wine finds it, so that
# a new Wine prefix doesn't open its installer.
if [ ! -d /usr/share/wine/mono/wine-mono-$MONO ]; then
	install -d /usr/share/wine/mono
	curl -fL --retry 3 "https://github.com/madewokherd/wine-mono/releases/download/wine-mono-$MONO/wine-mono-$MONO-arm64.tar.xz" |
		tar -xJ -C /usr/share/wine/mono
fi

step "Removing debugging information"
# Hangover's Windows DLLs carry their debugging information: 2.3 GB instead of about 1.1 GB.
if [ ${#DEBS[@]} -gt 0 ]; then
	had_llvm=1
	command -v llvm-strip >/dev/null || had_llvm=0
	[ "$had_llvm" = 1 ] || apt_get install -y --no-install-recommends llvm
	for dir in /usr/lib/wine/*-windows; do
		find "$dir" -type f -size +64k -print0 | xargs -0 -r -n 64 llvm-strip --strip-debug 2>/dev/null || true
	done
	find /usr/lib/wine/*-unix -type f -name '*.so' -print0 | xargs -0 -r strip --strip-debug 2>/dev/null || true
	[ "$had_llvm" = 1 ] || pkg_remove llvm
fi

step "Installing speech for Windows programs"
# Programs ship 32-bit nvdaControllerClient32.dll, 64-bit nvdaControllerClient64.dll, or either as
# nvdaControllerClient.dll.
install -d "$LIB/i386-windows" "$LIB/x86_64-windows"
install -m 644 /run/lindeck/distro/nvdaControllerClient32.dll "$LIB/i386-windows/nvdacontrollerclient32.dll"
install -m 644 /run/lindeck/distro/nvdaControllerClient32.dll "$LIB/i386-windows/nvdacontrollerclient.dll"
install -m 644 /run/lindeck/distro/nvdaControllerClient64.dll "$LIB/x86_64-windows/nvdacontrollerclient64.dll"
install -m 644 /run/lindeck/distro/nvdaControllerClient64.dll "$LIB/x86_64-windows/nvdacontrollerclient.dll"
install -m 755 /run/lindeck/distro/nvda-speech.py /usr/local/bin/lindeck-nvda-speech
# DXVK in a Wine prefix, for GPU support (gpu-setup.sh).
install -m 755 /run/lindeck/distro/lindeck-dxvk.sh /usr/local/bin/lindeck-dxvk
install -d /etc/profile.d
cat >/etc/profile.d/lindeck-wine.sh <<'CONF'
# LinDeck's nvdaControllerClient DLLs (windows-setup.sh), as builtin DLLs.
export WINEDLLPATH="/usr/local/lib/lindeck-wine${WINEDLLPATH:+:$WINEDLLPATH}"
export WINEDLLOVERRIDES="nvdacontrollerclient,nvdacontrollerclient32,nvdacontrollerclient64=b${WINEDLLOVERRIDES:+;$WINEDLLOVERRIDES}"
# 32-bit Windows code through FEX: through box64, the Visual C++ runtime installers (vcrun2019,
# which games and Audiogame Manager install) spin without end. HODLL=wowbox64.dll for box64.
export HODLL=${HODLL:-libwow64fex.dll}
CONF

step "Installing winetricks"
# winetricks in LinDeck's folder, started by a wrapper that runs lindeck-wine-fix after it: its
# Visual C++ runtimes would otherwise stop Wine's own programs in the Wine folder.
install -m 755 /run/lindeck/distro/lindeck-wine-fix.sh /usr/local/bin/lindeck-wine-fix
if [ -f /usr/local/bin/winetricks ] && ! grep -q lindeck-wine-fix /usr/local/bin/winetricks; then
	mv -f /usr/local/bin/winetricks "$LIB/winetricks"
fi
if [ ! -x "$LIB/winetricks" ]; then
	curl -fL --retry 3 -o "$LIB/winetricks.new" \
		"https://raw.githubusercontent.com/Winetricks/winetricks/$WINETRICKS/src/winetricks"
	chmod 755 "$LIB/winetricks.new"
	mv "$LIB/winetricks.new" "$LIB/winetricks"
fi
cat >/usr/local/bin/winetricks <<SH
#!/bin/sh
# LinDeck (windows-setup.sh): winetricks, then lindeck-wine-fix for its Wine folder.
"$LIB/winetricks" "\$@"
status=\$?
lindeck-wine-fix
exit \$status
SH
chmod 755 /usr/local/bin/winetricks
echo "Installed Wine $(wine --version 2>/dev/null | sed 's/^wine-//')"
