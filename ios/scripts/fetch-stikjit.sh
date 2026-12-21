#!/bin/bash
# Downloads StikJIT 2.0.1 (MPL-2.0; StikDebug's JIT enabler as an XCFramework) for the JIT helper to
# ios/build/StikJIT.xcframework, checked by SHA-256.
set -euo pipefail
VERSION=2.0.1
SHA256=c376687326a785f5ed1da8caca08adc709b56919019dd751bca059b92b175d95
HERE=$(cd "$(dirname "$0")/.." && pwd)
DEST=$HERE/build/StikJIT.xcframework
[ -f "$DEST/Info.plist" ] && { echo "$DEST is there"; exit 0; }
TMP=$(mktemp -d)
trap 'rm -rf "$TMP"' EXIT
curl -fsSL -o "$TMP/StikJIT.zip" "https://github.com/StikDebug/StikJIT/releases/download/$VERSION/StikJIT.xcframework.zip"
echo "$SHA256  $TMP/StikJIT.zip" | shasum -a 256 -c -
unzip -q "$TMP/StikJIT.zip" -d "$TMP/x"
mkdir -p "$HERE/build"
rm -rf "$DEST"
mv "$(find "$TMP/x" -type d -name StikJIT.xcframework -print -quit)" "$DEST"
echo "StikJIT $VERSION at $DEST"
