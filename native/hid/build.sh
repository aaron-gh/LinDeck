#!/bin/sh
# Builds liblindeck-hid.so (lindeck-hid.c, lindeck-evdev.c, lindeck-drm.c, lindeck-exec.c, lindeck-steam.c) and liblindeck-udev.so
# (see lindeck-hid.c) into the app's assets, in an
# arm64 Debian 11 container: glibc 2.31, with glibc 2.17 symbol versions only, so that the libraries
# load with the glibc of every distribution LinDeck installs, of NixOS programs whatever nixpkgs
# they come from, and of snaps with an old base. Debian 11 is in archive.debian.org.
# Needs Docker (on an arm64 host, or with arm64 emulation).
set -eu
here=$(cd "$(dirname "$0")" && pwd)
root=$(cd "$here/../.." && pwd)
out="$root/app/src/main/assets/distro"

# The source goes in and the libraries come out as tar streams: Docker hosts in virtual machines
# (Colima, Docker Desktop) share only some host folders.
rm -f "$out/liblindeck-hid.so" "$out/liblindeck-udev.so"
tar --no-xattrs -C "$here" -cf - lindeck-hid.c lindeck-evdev.c lindeck-evdev.h lindeck-drm.c lindeck-drm.h lindeck-exec.c lindeck-steam.c lindeck-steam.h | docker run -i --rm --platform linux/arm64 debian:bullseye sh -euc '
	exec 3>&1 1>&2
	printf "deb http://archive.debian.org/debian %s main\n" bullseye bullseye-updates >/etc/apt/sources.list
	echo "deb http://archive.debian.org/debian-security bullseye-security main" >>/etc/apt/sources.list
	apt-get -o Acquire::Check-Valid-Until=false update -qq
	apt-get install -y -qq --no-install-recommends gcc libc6-dev linux-libc-dev libdrm-dev binutils >/dev/null
	mkdir /src && tar -C /src -xf - <&0
	cd /tmp
	flags="-I/usr/include/libdrm -O2 -fPIC -shared -Wall -Wextra -Werror -Wno-format-truncation -fvisibility=hidden -U_FORTIFY_SOURCE -D_FORTIFY_SOURCE=0 -s"
	gcc $flags -Wl,-soname,liblindeck-hid.so -Wl,-z,nodelete -o liblindeck-hid.so /src/lindeck-hid.c \
		/src/lindeck-evdev.c /src/lindeck-drm.c /src/lindeck-exec.c /src/lindeck-steam.c -ldl
	# For linking only: liblindeck-udev.so needs libudev.so.1 by name, after liblindeck-hid.so.
	echo "" >empty.c
	gcc -shared -fPIC -Wl,-soname,libudev.so.1 -o libudev.so.1 empty.c
	gcc $flags -Wl,-soname,liblindeck-udev.so -Wl,--no-as-needed -o liblindeck-udev.so empty.c \
		./liblindeck-hid.so ./libudev.so.1
	readelf -d liblindeck-hid.so liblindeck-udev.so | grep -e NEEDED -e "^File"
	# Symbol versions: glibc 2.17 only (the first for arm64).
	readelf -V liblindeck-hid.so | grep -o "GLIBC_[0-9.]*" | sort -uV
	chmod 644 liblindeck-hid.so liblindeck-udev.so
	tar -cf - liblindeck-hid.so liblindeck-udev.so >&3
' | tar -C "$out" -xf -
[ -f "$out/liblindeck-hid.so" ] && [ -f "$out/liblindeck-udev.so" ] || exit 1
echo "Installed liblindeck-hid.so and liblindeck-udev.so in $out"
