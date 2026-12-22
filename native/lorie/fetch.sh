#!/bin/sh
# Fetches Termux:X11 (GPL-3.0-or-later) at the pinned commit, with its submodules (the X.Org server
# and libraries), into third_party/termux-x11, for the :lorie module: LinDeck's X server
# (libXlorie.so), which draws into Desktop View and supports DRI3 for Turnip. Gradle builds it with
# the app. Safe to run again.
set -eu
# LF line endings, also where Git is set to convert them (Windows): the patches need them.
export GIT_CONFIG_COUNT=1 GIT_CONFIG_KEY_0=core.autocrlf GIT_CONFIG_VALUE_0=false
commit=1a7f6db789323674bcc80e989601d304bb490001
here=$(cd "$(dirname "$0")" && pwd)
root=$(cd "$here/../.." && pwd)
dir="$root/third_party/termux-x11"
if [ "$(git -C "$dir" rev-parse HEAD 2>/dev/null)" != "$commit" ]; then
	rm -rf "$dir"
	git init -q "$dir"
	git -C "$dir" remote add origin https://github.com/termux/termux-x11.git
	git -C "$dir" fetch -q --depth 1 origin "$commit"
	git -C "$dir" -c advice.detachedHead=false checkout -q FETCH_HEAD
fi
git -C "$dir" submodule update -q --init --depth 1 --jobs 8
# Termux:X11's patches to its submodules, applied here to submodules without changes: CMake applies
# them only where a reverse dry run of patch(1) fails, and macOS's patch reports success for it.
cpp="$dir/lorie/src/main/cpp"
for pair in xserver:xserver libepoxy:libepoxy pixman:pixman libxtrans:Xtrans xkbcomp:xkbcomp libxkbfile:xkbfile \
	libx11:x11; do
	sub=${pair%%:*} patch="$cpp/patches/${pair#*:}.patch"
	[ -z "$(git -C "$cpp/$sub" status --porcelain)" ] || continue
	patch -s -p1 -N -d "$cpp/$sub" -i "$patch"
done
# LinDeck's changes to lorie (patches/), with paths from lorie/src/main/cpp.
for patch in "$here"/patches/*.patch; do
	git -C "$dir" apply --directory=lorie/src/main/cpp --reverse --check "$patch" 2>/dev/null ||
		git -C "$dir" apply --directory=lorie/src/main/cpp "$patch"
done
# :lorie finds the loader from the root project, which is LinDeck's here.
sed -i.orig 's|\$rootDir/shell-loader/src/main/c/loader.cpp|${projectDir}/../shell-loader/src/main/c/loader.cpp|' \
	"$dir/lorie/build.gradle"
# CMake and C++ read the backslashes of Windows paths as escapes.
sed -i.orig -e 's|-DLOADER=${projectDir}/|-DLOADER=${projectDir.path.replace((char) 92, (char) 47)}/|' \
	-e 's|-DAIDL_HEADERS=$aidlHeaders"|-DAIDL_HEADERS=${aidlHeaders.path.replace((char) 92, (char) 47)}"|' "$dir/lorie/build.gradle"
rm -f "$dir/lorie/build.gradle.orig"
[ "$(grep -o '(char) 92' "$dir/lorie/build.gradle" | wc -l)" -eq 2 ]
# LinDeck extracts its native libraries (proot runs from them): the X server loads libXlorie.so from
# the file LORIE_LIBRARY names instead of from inside the APK.
sed -i.orig 's|String libPath = res != null ? res.getFile().replace("file:", "") : null;|String libPath = System.getenv("LORIE_LIBRARY") != null ? System.getenv("LORIE_LIBRARY") : res != null ? res.getFile().replace("file:", "") : null;|' \
	"$dir/lorie/src/main/java/com/termux/x11/CmdEntryPoint.java"
rm -f "$dir/lorie/src/main/java/com/termux/x11/CmdEntryPoint.java.orig"
grep -q LORIE_LIBRARY "$dir/lorie/src/main/java/com/termux/x11/CmdEntryPoint.java"
# LinDeck and LinDeck Go share this build, whose APPLICATION_ID is LinDeck's: the app's own package
# (LorieApp), and the package the X server's broadcasts go to from LORIE_PACKAGE, which XServer sets.
java="$dir/lorie/src/main/java/com/termux/x11"
sed -i.orig 's|BuildConfig.APPLICATION_ID|getPackageName()|g' "$java/LorieApp.java"
for f in CmdEntryPoint LoriePreferences; do
	sed -i.orig 's|setPackage(BuildConfig.APPLICATION_ID)|setPackage(System.getenv("LORIE_PACKAGE") != null ? System.getenv("LORIE_PACKAGE") : BuildConfig.APPLICATION_ID)|' \
		"$java/$f.java"
done
rm -f "$java"/*.java.orig
! grep -q BuildConfig.APPLICATION_ID "$java/LorieApp.java"
grep -q LORIE_PACKAGE "$java/CmdEntryPoint.java"
grep -q LORIE_PACKAGE "$java/LoriePreferences.java"
# On a file system that ignores case (macOS), the NDK's <xlocale.h> finds libX11's X11/Xlocale.h through
# xkbcomp's libx11/include/X11 include folder: xkbcomp gets an xlocale.h before it that includes the
# NDK's.
grep -q case-shim "$cpp/recipes/xkbcomp.cmake" || cat >>"$cpp/recipes/xkbcomp.cmake" <<'CMAKE'
file(WRITE "${CMAKE_CURRENT_BINARY_DIR}/case-shim/xlocale.h" "#include \"${CMAKE_SYSROOT}/usr/include/xlocale.h\"\n")
target_include_directories(xkbcomp BEFORE PRIVATE "${CMAKE_CURRENT_BINARY_DIR}/case-shim")
CMAKE
# The port the display activity knocks on (to have the X server send its start broadcast again)
# listens on the loopback interface only, not on every network.
sed -i.orig 's|struct sockaddr_in address = { .sin_family = AF_INET, .sin_port = htons(port), .sin_addr = { .s_addr = INADDR_ANY } };|struct sockaddr_in address = { .sin_family = AF_INET, .sin_port = htons(port), .sin_addr = { .s_addr = htonl(INADDR_LOOPBACK) } };|' \
	"$cpp/lorie/cmdentrypoint.cpp"
rm -f "$cpp/lorie/cmdentrypoint.cpp.orig"
grep -q 'htonl(INADDR_LOOPBACK)' "$cpp/lorie/cmdentrypoint.cpp"
echo "Termux:X11 $commit in $dir"
