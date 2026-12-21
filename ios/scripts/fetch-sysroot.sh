#!/bin/bash
# Downloads UTM's iOS sysroots (QEMU and its libraries, built for iOS devices by UTM's CI): with TCG's
# JIT to ~/Developer/utm-ios-sysroot, with TCG's interpreter (TCI) to ~/Developer/utm-ios-tci-sysroot.
# Needs gh, signed in. The artifacts are those of UTM's release v5.0.9; GitHub keeps CI artifacts for
# 90 days, so later ones may be needed (JIT_ARTIFACT=ID, TCI_ARTIFACT=ID).
set -euo pipefail
fetch() {
	local artifact=$1 dest=$2 name=$3
	[ -d "$dest/$name/Frameworks" ] && { echo "$dest is there"; return; }
	mkdir -p "$dest"
	(cd "$dest" && gh api "repos/utmapp/UTM/actions/artifacts/$artifact/zip" >sysroot.zip \
		&& unzip -q sysroot.zip && rm sysroot.zip && tar xzf sysroot.tgz && rm sysroot.tgz)
	ls "$dest/$name/Frameworks/qemu-aarch64-softmmu.framework"
}
fetch "${JIT_ARTIFACT:-14412813611}" "$HOME/Developer/utm-ios-sysroot" sysroot-ios-arm64
fetch "${TCI_ARTIFACT:-14413078719}" "$HOME/Developer/utm-ios-tci-sysroot" sysroot-ios-tci-arm64
