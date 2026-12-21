#!/bin/bash
# Builds LinDeck's VM kernel (arm64 Image, no modules) in Docker on an aarch64 host (Colima on Apple
# Silicon). Usage: build.sh OUTPUT_DIR. Writes OUTPUT_DIR/Image and OUTPUT_DIR/config.
set -euo pipefail
VERSION=6.18.70
HERE=$(cd "$(dirname "$0")" && pwd)
OUT=$(mkdir -p "$1" && cd "$1" && pwd)
# Colima shares the home folder only: the config goes to the container through OUTPUT_DIR.
cp "$HERE/lindeck-vm.config" "$OUT/lindeck-vm.config"
docker run --rm --platform linux/arm64 -v "$OUT:/out" debian:trixie bash -euc "
	apt-get update -qq
	apt-get install -y -qq build-essential bc bison flex libssl-dev libelf-dev cpio xz-utils curl ca-certificates python3 >/dev/null
	cd /tmp
	[ -f /out/linux-$VERSION.tar.xz ] || curl -fsSL -o /out/linux-$VERSION.tar.xz https://cdn.kernel.org/pub/linux/kernel/v6.x/linux-$VERSION.tar.xz
	tar xf /out/linux-$VERSION.tar.xz
	cd linux-$VERSION
	make -s defconfig
	scripts/kconfig/merge_config.sh -m .config /out/lindeck-vm.config >/dev/null
	make -s olddefconfig
	# Every option of lindeck-vm.config set as asked.
	missing=0
	while read -r line; do
		case \"\$line\" in
		CONFIG_*=*) grep -qx \"\$line\" .config || { echo \"Not set: \$line\"; missing=1; } ;;
		esac
	done </out/lindeck-vm.config
	[ \$missing = 0 ]
	make -s -j\$(nproc) Image
	cp arch/arm64/boot/Image /out/Image
	cp .config /out/config
"
ls -l "$OUT/Image"
