#!/bin/bash
# Xcode build phase: copies QEMU (qemu-aarch64-softmmu.framework from UTM's iOS sysroot) and the
# frameworks it loads into the app, signed, and the guest's files into its resources: the kernel
# (Image), the initramfs, LinDeck's distro scripts and QEMU's data files.
set -euo pipefail
SYSROOT=${LINDECK_SYSROOT:?}
TCI_SYSROOT=${LINDECK_TCI_SYSROOT:?}
GUEST=${LINDECK_GUEST:?}
FW_SRC="$SYSROOT/Frameworks"
APP="$TARGET_BUILD_DIR/$WRAPPER_NAME"
FW_DST="$APP/Frameworks"
mkdir -p "$FW_DST"
for f in "$FW_SRC/qemu-aarch64-softmmu.framework" "$GUEST/Image" "$GUEST/initramfs"; do
	[ -e "$f" ] || { echo "error: $f is missing (scripts/fetch-sysroot.sh, guest/build.sh)"; exit 1; }
done

# The frameworks qemu-aarch64-softmmu loads, and theirs.
closure() {
	local src=$1 todo=(qemu-aarch64-softmmu) seen=" " n dep
	while [ ${#todo[@]} -gt 0 ]; do
		n=${todo[0]}
		todo=("${todo[@]:1}")
		case "$seen" in *" $n "*) continue ;; esac
		seen="$seen$n "
		for dep in $(otool -L "$src/$n.framework/$n" | sed -n 's|.*@rpath/\([^/]*\)\.framework/.*|\1|p'); do
			todo+=("$dep")
		done
	done
	echo $seen
}

sign() {
	if [ "${CODE_SIGNING_ALLOWED:-YES}" = YES ] && [ -n "${EXPANDED_CODE_SIGN_IDENTITY:-}" ]; then
		codesign --force --sign "$EXPANDED_CODE_SIGN_IDENTITY" --preserve-metadata=identifier,flags --timestamp=none "$1"
	fi
}

# QEMU with TCG's JIT, used while a debugger has enabled JIT.
for n in $(closure "$FW_SRC"); do
	src="$FW_SRC/$n.framework"
	dst="$FW_DST/$n.framework"
	if [ ! -d "$dst" ] || [ "$src/$n" -nt "$dst/$n" ]; then
		rm -rf "$dst"
		cp -R "$src" "$dst"
	fi
	sign "$dst"
done

# QEMU with TCG's interpreter (TCI), used without JIT, and the libraries of its own build, in
# Frameworks/TCI. Each finds the others through @loader_path/.. (its own folder first), so the JIT
# build's libraries of the same names are not used.
TCI_SRC="$TCI_SYSROOT/Frameworks"
TCI_DST="$FW_DST/TCI"
mkdir -p "$TCI_DST"
for n in $(closure "$TCI_SRC"); do
	src="$TCI_SRC/$n.framework"
	dst="$TCI_DST/$n.framework"
	if [ ! -d "$dst" ] || [ "$src/$n" -nt "$dst/$n" ]; then
		rm -rf "$dst"
		cp -R "$src" "$dst"
		install_name_tool -add_rpath @loader_path/.. "$dst/$n" 2>/dev/null
	fi
	sign "$dst"
done

RES="$APP/Guest"
mkdir -p "$RES"
cp "$GUEST/Image" "$GUEST/initramfs" "$RES/"
# The distro scripts, as LinDeck on Android has them in its assets (/run/lindeck/distro).
rsync -a --delete "$SRCROOT/../app/src/main/assets/distro/" "$RES/distro/"
# QEMU's data files: the keymaps of its VNC server.
mkdir -p "$APP/qemu"
rsync -a --delete "$SYSROOT/share/qemu/keymaps" "$APP/qemu/"
