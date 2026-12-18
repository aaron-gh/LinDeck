#!/bin/bash
# Builds the LinDeck Arch Linux ARM image: Arch Linux ARM with LinDeck's desktop (setup.sh: MATE,
# Orca, Fenrir, Firefox, the LinDeck helpers), LINDA (build-linda.sh), the applications, codecs and
# fonts of packages.txt and yay for the AUR, as an installation export (InstallationArchive) that
# LinDeck Go and Install the Arch Linux ARM Image download and import. Nothing is left to set up.
#
# Runs as root on an arm64 Linux host (GitHub's ubuntu-24.04-arm), in a chroot made from the archive
# LinDeck itself installs (RootfsInstaller), with LinDeck's scripts at /run/lindeck/distro as on the
# phone. Needs curl, gpg, bsdtar, zstd and python3.
#
# Usage: build.sh OUTPUT_DIR. Writes lindeck-arch-image-<DATE>.tar.zst in parts of 1 GiB (.001, .002
# and so on) and image.json (each part's file, size and SHA-256, the build date, LINDA's commit). WORK: the build folder (default /var/tmp/lindeck-image).
set -euo pipefail
OUT=$(realpath -m "${1:?output directory}")
HERE=$(cd "$(dirname "$0")" && pwd)
ASSETS=$(cd "$HERE/../../app/src/main/assets/distro" && pwd)
WORK=${WORK:-/var/tmp/lindeck-image}
ROOT=$WORK/root
# The mirrors and the signing key RootfsInstaller uses.
MIRRORS="https://fl.us.mirror.archlinuxarm.org https://de3.mirror.archlinuxarm.org https://ca.us.mirror.archlinuxarm.org"
ARCHIVE=/os/ArchLinuxARM-aarch64-latest.tar.gz
KEY_FINGERPRINT=68B3537F39A313B3E574D06777193F152BDBE6A6
DATE=$(date -u +%Y-%m-%d)
NAME=lindeck-arch-image-$DATE.tar.zst

mounts=()
cleanup() {
	local i
	for ((i = ${#mounts[@]} - 1; i >= 0; i--)); do umount -l "${mounts[i]}" 2>/dev/null || true; done
}
trap cleanup EXIT
bind() {
	mkdir -p "$ROOT$2"
	mount --bind "$1" "$ROOT$2"
	mounts+=("$ROOT$2")
}

echo "== Download Arch Linux ARM"
rm -rf "$WORK"
mkdir -p "$WORK" "$ROOT" "$OUT"
export GNUPGHOME=$WORK/gnupg
mkdir -m 700 "$GNUPGHOME"
gpg --batch --keyserver hkps://keyserver.ubuntu.com --recv-keys "$KEY_FINGERPRINT"
ok=
for mirror in $MIRRORS; do
	if curl -fsSL --retry 3 -o "$WORK/arch.tar.gz" "$mirror$ARCHIVE" &&
		curl -fsSL --retry 3 -o "$WORK/arch.tar.gz.sig" "$mirror$ARCHIVE.sig" &&
		gpg --batch --status-fd 1 --verify "$WORK/arch.tar.gz.sig" "$WORK/arch.tar.gz" 2>/dev/null |
		grep -q "^\[GNUPG:\] VALIDSIG $KEY_FINGERPRINT "; then
		ok=1
		break
	fi
	echo "Arch Linux ARM from $mirror failed"
done
[ -n "$ok" ] || { echo "No verified Arch Linux ARM archive"; exit 1; }
bsdtar -xpf "$WORK/arch.tar.gz" -C "$ROOT"
rm -f "$WORK/arch.tar.gz" "$WORK/arch.tar.gz.sig"

echo "== Set up the chroot"
bind /dev /dev
bind /dev/pts /dev/pts
bind /proc /proc
bind /sys /sys
bind "$ASSETS" /run/lindeck/distro
mkdir -p "$ROOT/tmp"
chmod 1777 "$ROOT/tmp"
rm -f "$ROOT/etc/resolv.conf"
cp -L /etc/resolv.conf "$ROOT/etc/resolv.conf"
in_root() {
	chroot "$ROOT" /usr/bin/env -i HOME=/root TERM=dumb LANG=C.UTF-8 \
		PATH=/usr/local/sbin:/usr/local/bin:/usr/bin:/usr/sbin "$@"
}

echo "== Install LinDeck's desktop"
in_root bash /run/lindeck/distro/setup.sh
echo "== Install the applications, codecs and fonts"
sed 's/#.*//' "$HERE/packages.txt" | tr -s ' \n' '\n\n' | grep . >"$ROOT/tmp/image-packages"
in_root bash -c 'pacman -S --needed --noconfirm $(cat /tmp/image-packages)'
rm -f "$ROOT/tmp/image-packages"
echo "== Install yay"
# As the user, as on the phone (makepkg refuses root); the chroot's sudo installs the package.
as_user() {
	in_root runuser -u user -- env HOME=/home/user USER=user "$@"
}
as_user python3 /run/lindeck/distro/software.py aur-setup
as_user xdg-user-dirs-update

echo "== Windows shortcuts"
# dconf's system database: defaults users can change (files/windows-keys.dconf).
install -d "$ROOT/etc/dconf/profile" "$ROOT/etc/dconf/db/local.d" "$ROOT/etc/lindeck"
printf 'user-db:user\nsystem-db:local\n' >"$ROOT/etc/dconf/profile/user"
install -m 644 "$HERE/files/windows-keys.dconf" "$ROOT/etc/dconf/db/local.d/50-lindeck-windows-keys"
in_root dconf update
# The Windows key alone opens the main menu (keyinject.py).
: >"$ROOT/etc/lindeck/super-opens-menu"

echo "== Build LINDA"
in_root bash /run/lindeck/distro/build-linda.sh
LINDA_COMMIT=$(git -C "$ROOT/opt/linda-src" rev-parse HEAD)
# The source, the Rust toolchain and the build-only packages.
in_root bash /run/lindeck/distro/clean-linda-build.sh

echo "== Clean up"
cleanup
mounts=()
# Each phone makes its own: pacman's keyring (its private master key), the machine ID
# (image-firstboot.sh at the first session start).
rm -rf "$ROOT/etc/pacman.d/gnupg" "$ROOT/root/.gnupg"
rm -f "$ROOT/etc/machine-id" "$ROOT/var/lib/dbus/machine-id"
rm -rf "$ROOT"/var/cache/pacman/pkg/* "$ROOT"/var/log/* "$ROOT"/root/.cache "$ROOT"/home/user/.cache "$ROOT"/home/user/go
find "$ROOT/tmp" "$ROOT/var/tmp" -mindepth 1 -delete
install -d "$ROOT/var/lib/lindeck"
: >"$ROOT/var/lib/lindeck/image-firstboot"
# What RootfsInstaller.configure writes, and its marker of a complete installation.
printf 'nameserver 1.1.1.1\nnameserver 8.8.8.8\n' >"$ROOT/etc/resolv.conf"
printf '127.0.0.1 localhost\n::1 localhost ip6-localhost ip6-loopback\n127.0.1.1 lindeck\n' >"$ROOT/etc/hosts"
echo lindeck >"$ROOT/etc/hostname"
echo "${NAME%.tar.zst}" >"$ROOT/.lindeck-installed"
cat >"$ROOT/etc/lindeck-image.json" <<JSON
{"distribution": "arch", "built": "$DATE", "linda": "$LINDA_COMMIT"}
JSON

echo "== Write the archive"
# A 128 MiB window (--long=27): the most zstd decoders accept without a setting of their own.
# In parts of 1 GiB (GitHub release assets are at most 2 GiB): NAME.001, NAME.002 and so on, which
# ArchImage downloads one after the other as one stream.
python3 "$HERE/pack.py" "$ROOT" | zstd -T0 -19 --long=27 -q | split -b 1G -d -a 3 --numeric-suffixes=1 - "$OUT/$NAME."
python3 - "$OUT" "$NAME" "$DATE" "$LINDA_COMMIT" <<'PY'
import glob, hashlib, json, os, sys
out, name, date, commit = sys.argv[1:]
parts = []
for path in sorted(glob.glob(os.path.join(out, name + ".[0-9][0-9][0-9]"))):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for block in iter(lambda: f.read(1 << 20), b""):
            h.update(block)
    parts.append({"file": os.path.basename(path), "size": os.path.getsize(path), "sha256": h.hexdigest()})
if not parts:
    sys.exit("No archive parts")
info = {"parts": parts, "size": sum(p["size"] for p in parts), "built": date, "linda": commit}
with open(os.path.join(out, "image.json"), "w") as f:
    json.dump(info, f, indent=1)
print(json.dumps(info))
PY
