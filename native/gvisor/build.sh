#!/bin/sh
# Builds LinDeck's gVisor for Android arm64 into the app's jniLibs: librunsc.so (runsc),
# libgvisor_sentry.so (the Sentry) and libgvisor_sentry_prewarmer.so (the Sentry's pre-start helper),
# named lib*.so so that Android installs them in nativeLibraryDir, the only app path it allows to execute.
# Source: third_party/gvisor (the go branch at REVISION) with patches/, see SOURCES.md.
set -eu
# LF line endings, also where Git is set to convert them (Windows): the patches need them.
export GIT_CONFIG_COUNT=1 GIT_CONFIG_KEY_0=core.autocrlf GIT_CONFIG_VALUE_0=false
here=$(cd "$(dirname "$0")" && pwd)
root=$(cd "$here/../.." && pwd)
sdk=${ANDROID_HOME:-$HOME/Library/Android/sdk}
ndk=${ANDROID_NDK:-$sdk/ndk/27.3.13750724}
src="$root/third_party/gvisor"
out="$root/app/src/main/jniLibs/arm64-v8a"
rev=$(cat "$here/REVISION")

if [ ! -d "$src/.git" ]; then
	git clone -q --filter=blob:none --branch go --single-branch https://github.com/google/gvisor.git "$src"
fi
if [ "$(git -C "$src" rev-parse HEAD)" != "$rev" ]; then
	git -C "$src" fetch -q origin "$rev"
	git -C "$src" checkout -q -f "$rev"
	git -C "$src" clean -q -fd
fi
# LinDeck's patches (see patches/), applied once.
for p in "$here"/patches/*.patch; do
	if git -C "$src" apply --check "$p" 2>/dev/null; then
		git -C "$src" apply "$p"
		echo "Applied $(basename "$p")"
	elif ! git -C "$src" apply --reverse --check "$p" 2>/dev/null; then
		echo "$(basename "$p") doesn't apply to $src" >&2
		exit 1
	fi
done

mkdir -p "$out"
cd "$src"
GOOS=linux GOARCH=arm64 CGO_ENABLED=0 go build -trimpath -ldflags "-s -w" -o "$out/librunsc.so" ./runsc
GOOS=linux GOARCH=arm64 CGO_ENABLED=0 go build -trimpath -ldflags "-s -w" -o "$out/libgvisor_sentry.so" ./runsc/cmd/sentry
host=$(ls -d "$ndk"/toolchains/llvm/prebuilt/* | head -1)
"$host/bin/clang" --target=aarch64-linux-android31 -O2 -static -nostdlib -ffreestanding -fno-stack-protector \
	-fno-builtin -Wl,-z,max-page-size=16384 -s -o "$out/libgvisor_sentry_prewarmer.so" runsc/prewarmer/prewarmer.c
echo "Installed librunsc.so, libgvisor_sentry.so and libgvisor_sentry_prewarmer.so in $out"
