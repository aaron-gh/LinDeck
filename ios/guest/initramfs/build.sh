#!/bin/bash
# Builds the initramfs of LinDeck's VM (Alpine Linux's busybox, e2fsprogs, GNU tar, zstd, xz, pv, unsquashfs, and
# lindeck-agent) in Docker on an aarch64 host. Usage: build.sh OUTPUT_DIR. Writes OUTPUT_DIR/initramfs.
set -euo pipefail
HERE=$(cd "$(dirname "$0")" && pwd)
OUT=$(mkdir -p "$1" && cd "$1" && pwd)
(cd "$HERE/../agent" && GOOS=linux GOARCH=arm64 CGO_ENABLED=0 go build -trimpath -ldflags='-s -w' -o "$OUT/lindeck-agent" .)
# Colima shares the home folder only: the files go to the container through OUTPUT_DIR.
cp "$HERE/init" "$OUT/init"
rm -rf "$OUT/vm" && cp -R "$HERE/../vm" "$OUT/vm"
docker run --rm --platform linux/arm64 -v "$OUT:/out" alpine:3.23 sh -euc '
	apk add --no-cache -q e2fsprogs tar zstd xz pv acl cpio gzip squashfs-tools pulseaudio >/dev/null
	mkdir /ird && cd /ird
	mkdir -p bin sbin usr/bin usr/sbin lib usr/lib dev proc sys tmp newroot etc
	cp -a /bin/busybox bin/
	for a in $(busybox --list-full); do ln -sf /bin/busybox "$a" 2>/dev/null || true; done
	# The programs and the libraries they load.
	for name in mkfs.ext4 mke2fs tar zstd xz pv unsquashfs; do
		p=$(command -v $name)
		real=$(readlink -f "$p")
		mkdir -p ".${real%/*}" ".${p%/*}"
		rm -f ".$real" ".$p"
		cp "$real" ".$real"
		[ "$real" = "$p" ] || ln -sf "$real" ".$p"
		for lib in $(ldd "$real" 2>/dev/null | awk "/=>/ {print \$3}"; echo /lib/ld-musl-aarch64.so.1); do
			l=$(readlink -f "$lib")
			mkdir -p ".${l%/*}" ".${lib%/*}"
			cp -n "$l" ".$l" 2>/dev/null || true
			[ "$l" = "$lib" ] || ln -sf "$l" ".$lib" 2>/dev/null || true
		done
	done
	# Programs load musl as libc.musl-aarch64.so.1.
	ln -sf ld-musl-aarch64.so.1 lib/libc.musl-aarch64.so.1
	cp /etc/mke2fs.conf etc/ 2>/dev/null || true
	install -m 755 /out/init init
	# /run/lindeck/vm in the installation: lindeck-agent, the VM scripts, and PulseAudio (pulse.sh)
	# with the libraries it loads and its own musl.
	mkdir -p vm
	cp -R /out/vm/. vm/
	install -m 755 /out/lindeck-agent vm/lindeck-agent
	P=vm/pulse
	mkdir -p $P/lib $P/usr/lib $P/usr/bin
	cp /usr/bin/pulseaudio $P/usr/bin/
	cp "$(command -v zstd)" $P/usr/bin/zstd
	cp -R /usr/lib/pulseaudio $P/usr/lib/
	cp /lib/ld-musl-aarch64.so.1 $P/lib/
	ln -sf ld-musl-aarch64.so.1 $P/lib/libc.musl-aarch64.so.1
	for f in /usr/bin/pulseaudio "$(command -v zstd)" $(find /usr/lib/pulseaudio -name "*.so"); do
		ldd "$f" 2>/dev/null | awk "/=>/ {print \$3}"
	done | sort -u | while read -r lib; do
		case "$lib" in /usr/lib/pulseaudio/*|/lib/ld-musl*) continue ;; esac
		cp -L "$lib" "$P/usr/lib/" 2>/dev/null || true
	done
	find . | cpio -o -H newc --quiet | gzip -9 >/out/initramfs
'
rm -rf "$OUT/init" "$OUT/vm"
ls -l "$OUT/initramfs"
