#!/bin/sh
# Builds Turnip, Mesa's Vulkan driver for Adreno GPUs, with KGSL support (Android's Adreno kernel
# driver, /dev/kgsl-3d0), for Install GPU Support (gpu-setup.sh): lindeck-turnip-MESA.tar.zst
# with /usr/local/lib/lindeck-turnip/libvulkan_freedreno.so and its Vulkan ICD file in
# /usr/local/share/vulkan/icd.d. The distributions' Turnip supports only Linux's msm driver. X11 and
# Wayland windows: Mesa needs newer wayland-protocols (protocol files, at build time) than Debian 13
# has, installed here from their source.
# With the changes in patches/. Built in an arm64 Debian 13 container (glibc 2.41: Debian 13, Ubuntu 26.04 and later).
# Needs Docker (on an arm64 host, or with arm64 emulation). Output in native/turnip/out.
set -eu
here=$(cd "$(dirname "$0")" && pwd)
mesa=${MESA:-26.3.2}
out="$here/out"
mkdir -p "$out"
rm -f "$out/lindeck-turnip-$mesa.tar.zst"
# The patches go in and the archive comes out as tar streams: Docker hosts in virtual machines share
# only some host folders.
COPYFILE_DISABLE=1 tar -C "$here" -cf - patches | docker run -i --rm --platform linux/arm64 debian:trixie sh -euc '
	exec 3>&1 1>&2
	tar -C / -xf - <&0
	apt-get update -qq
	DEBIAN_FRONTEND=noninteractive apt-get install -y -qq --no-install-recommends git ca-certificates meson \
		ninja-build pkg-config python3-mako python3-yaml python3-packaging glslang-tools bison flex libdrm-dev \
		libx11-dev libx11-xcb-dev libxcb1-dev libxcb-dri3-dev libxcb-present-dev libxcb-shm0-dev \
		libxcb-randr0-dev libxcb-xfixes0-dev libxcb-sync-dev libxshmfence-dev libxrandr-dev libxext-dev \
		libxfixes-dev libxxf86vm-dev libexpat1-dev zlib1g-dev libzstd-dev libwayland-dev \
		gcc g++ zstd >/dev/null
	# The protocol files and their pkg-config file as wayland-protocols installs them, without its
	# own build, which checks them with a newer wayland-scanner than Debian 13 has.
	git -c advice.detachedHead=false clone -q --depth 1 -b 1.49 \
		https://gitlab.freedesktop.org/wayland/wayland-protocols.git /wayland-protocols
	mkdir -p /usr/local/share/wayland-protocols /usr/local/share/pkgconfig
	cp -r /wayland-protocols/stable /wayland-protocols/staging /wayland-protocols/unstable \
		/usr/local/share/wayland-protocols/
	printf "%s\n" "prefix=/usr/local" "datarootdir=\${prefix}/share" "pkgdatadir=\${datarootdir}/wayland-protocols" \
		"Name: Wayland Protocols" "Description: Wayland protocol files" "Version: 1.49" \
		>/usr/local/share/pkgconfig/wayland-protocols.pc
	git -c advice.detachedHead=false clone -q --depth 1 -b "mesa-$1" https://gitlab.freedesktop.org/mesa/mesa.git /mesa
	cd /mesa
	for p in /patches/*.patch; do git apply "$p"; done
	meson setup build --prefix=/usr/local --libdir=lib/lindeck-turnip -Dbuildtype=release -Db_ndebug=true \
		-Dstrip=true -Dvulkan-drivers=freedreno -Dfreedreno-kmds=kgsl,msm -Dgallium-drivers= \
		-Dplatforms=x11,wayland -Dglx=disabled -Degl=disabled -Dgbm=disabled -Dopengl=false \
		-Dgles1=disabled -Dgles2=disabled -Dllvm=disabled -Dvalgrind=disabled -Dlibunwind=disabled \
		-Dvulkan-layers= -Dtools= >/tmp/meson.log 2>&1 || { tail -40 /tmp/meson.log; exit 1; }
	# Few jobs: the C++ files take more memory than a Docker VM may have.
	ninja -C build -j 3 >/tmp/ninja.log 2>&1 || { grep -B2 -A20 -E "error|FAILED" /tmp/ninja.log | head -80; exit 1; }
	DESTDIR=/out ninja -C build install >/dev/null
	cd /out
	# The ICD file under its own name, beside the distribution'"'"'s freedreno_icd.aarch64.json.
	icd=$(find usr/local/share/vulkan/icd.d -name "freedreno_icd*.json")
	mv "$icd" usr/local/share/vulkan/icd.d/lindeck_turnip_icd.aarch64.json
	# The driver alone: Mesa'"'"'s build also installs its libxml2 and libarchive subprojects.
	tar -cf - usr/local/lib/lindeck-turnip/libvulkan_freedreno.so usr/local/share/vulkan usr/local/share/drirc.d |
		zstd -19 -q -c >&3
' sh "$mesa" >"$out/.lindeck-turnip-$mesa.tar.zst" || { rm -f "$out/.lindeck-turnip-$mesa.tar.zst"; exit 1; }
mv "$out/.lindeck-turnip-$mesa.tar.zst" "$out/lindeck-turnip-$mesa.tar.zst"
ls -l "$out/lindeck-turnip-$mesa.tar.zst"
