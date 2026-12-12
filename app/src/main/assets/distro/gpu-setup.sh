#!/bin/bash
# Install GPU Support: Turnip, Mesa's Vulkan driver for Adreno GPUs, built with support for
# Android's Adreno kernel driver (native/turnip/build.sh, published in LinDeck's "turnip" release),
# into /usr/local/lib/lindeck-turnip with its Vulkan ICD file in /usr/local/share/vulkan/icd.d.
# Vulkan programs, DXVK in Wine and OpenGL programs (Zink) use the GPU through /dev/kgsl-3d0, and
# present their frames through DRI3 in LinDeck's X server, or through Wayland on LinDeck's seat,
# whose compositors draw on the GPU too (desktops.sh). With Xvnc, or LinDeck's X server from a gVisor
# sandbox, frames reach the X server as images and OpenGL stays on the processor (llvmpipe).
# Runs as root inside proot; safe to run again.
#   LINDECK_TURNIP_MANIFEST: turnip.json, a URL or a file, with the archive beside it.
#   LINDECK_TURNIP_ARCHIVE: an archive to install instead of the download.
set -euo pipefail
. /run/lindeck/distro/distro.sh
steps 3
MANIFEST=${LINDECK_TURNIP_MANIFEST:-https://github.com/aaron-gh/LinDeck/releases/download/turnip/turnip.json}

step "Downloading Turnip"
if [ ! -e /dev/kgsl-3d0 ]; then
	echo "This phone has no Adreno GPU (/dev/kgsl-3d0). GPU support is for phones with Snapdragon processors."
	exit 1
fi
DOWNLOAD=
if [ -n "${LINDECK_TURNIP_ARCHIVE:-}" ]; then
	ARCHIVE=$LINDECK_TURNIP_ARCHIVE
else
	case "$MANIFEST" in
	http*) curl -fsSL --retry 3 -o /tmp/turnip.json "$MANIFEST" ;;
	*) cp "$MANIFEST" /tmp/turnip.json ;;
	esac
	read -r FILE SHA256 MESA < <(python3 -c 'import json; m = json.load(open("/tmp/turnip.json")); print(m["file"], m["sha256"], m["mesa"])')
	echo "Turnip from Mesa $MESA"
	ARCHIVE=/tmp/$FILE
	DOWNLOAD=$ARCHIVE
	case "$MANIFEST" in
	http*) curl -fL --retry 3 -o "$ARCHIVE" "${MANIFEST%/*}/$FILE" ;;
	*) cp "${MANIFEST%/*}/$FILE" "$ARCHIVE" ;;
	esac
	echo "$SHA256  $ARCHIVE" | sha256sum -c -
fi

step "Installing the Vulkan loader"
case "$DISTRO" in
debian | ubuntu)
	pkg_install libvulkan1 vulkan-tools zstd libdrm2 libx11-xcb1 libxcb-dri3-0 libxcb-present0 libxcb-xfixes0 \
		libxcb-sync1 libxcb-randr0 libxcb-shm0 libxshmfence1
	;;
fedora) pkg_install vulkan-loader vulkan-tools zstd ;;
arch) pkg_install vulkan-icd-loader vulkan-tools zstd ;;
*)
	echo "GPU support is for Debian, Ubuntu, Fedora and Arch Linux ARM."
	exit 1
	;;
esac

step "Installing Turnip"
rm -rf /usr/local/lib/lindeck-turnip
zstd -dc "$ARCHIVE" | tar -xf - -C /
[ -z "$DOWNLOAD" ] || rm -f "$DOWNLOAD"
install -d /etc/profile.d
cat >/etc/profile.d/lindeck-gpu.sh <<'CONF'
# Turnip on Android's KGSL (gpu-setup.sh). Rendering to system memory instead of the GPU's tile
# memory (GMEM) works on every Adreno GPU Turnip supports.
export TU_DEBUG=${TU_DEBUG:-sysmem}
if [ "${LINDECK_SEAT:-}" = 1 ]; then
	# LinDeck's seat (Wayland desktops): desktops.sh sets it up (desktop_env_seat).
	:
elif [ "${LINDECK_X_SERVER:-}" = lorie ] && [ "${LINDECK_MODE:-}" != gvisor ]; then
	# LinDeck's X server has DRI3: OpenGL programs use the GPU through Zink (OpenGL on Vulkan).
	export MESA_LOADER_DRIVER_OVERRIDE=${MESA_LOADER_DRIVER_OVERRIDE:-zink}
else
	# Xvnc, or LinDeck's X server from a gVisor sandbox, with which no buffers are shared: Vulkan
	# programs present their frames to X as images, OpenGL uses the processor.
	export MESA_VK_WSI_DEBUG=${MESA_VK_WSI_DEBUG:-sw}
fi
CONF
echo "Installed Turnip: $(VK_LOADER_DEBUG= vulkaninfo --summary 2>/dev/null | grep -m1 deviceName | sed 's/.*= //')"
