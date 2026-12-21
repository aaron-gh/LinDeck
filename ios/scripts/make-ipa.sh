#!/bin/bash
# Builds LinDeck (Release, unsigned) and packs two IPAs to OUTPUT_DIR (default build/ipa):
#   LinDeck.ipa            without the JIT helper, for AltStore and SideStore, which don't install
#                          apps with an Extensions folder yet: JIT comes from StikDebug, or the
#                          interpreter runs
#   LinDeck-JITHelper.ipa  with the JIT helper (Extensions/LinDeckJIT.appex), for signers that keep
#                          ExtensionKit extensions (a development signature, Xcode)
# The signer must keep get-task-allow (a development signature) for JIT.
set -euo pipefail
HERE=$(cd "$(dirname "$0")/.." && pwd)
OUT=${1:-$HERE/build/ipa}
DD=$HERE/build/dd
cd "$HERE"
xcodegen generate >/dev/null
# LINDECK_VERSION and LINDECK_BUILD (the workflow: the commit count) set the app's version.
xcodebuild -project LinDeck.xcodeproj -scheme LinDeck -destination 'generic/platform=iOS' -configuration Release \
	CODE_SIGNING_ALLOWED=NO -derivedDataPath "$DD" \
	${LINDECK_VERSION:+MARKETING_VERSION=$LINDECK_VERSION} ${LINDECK_BUILD:+CURRENT_PROJECT_VERSION=$LINDECK_BUILD} build | grep -E 'error:|BUILD (SUCCEEDED|FAILED)'
APP=$DD/Build/Products/Release-iphoneos/LinDeck.app
# An ad-hoc signature with LinDeck's entitlements, which re-signers (SideStore) read and request:
# get-task-allow for JIT, the increased memory limit and extended virtual addressing for QEMU.
ENT=$(mktemp)
/usr/libexec/PlistBuddy -x -c 'Merge LinDeck/LinDeck.entitlements' -c 'Add :get-task-allow bool true' "$ENT" >/dev/null 2>&1 \
	|| { cp LinDeck/LinDeck.entitlements "$ENT"; /usr/libexec/PlistBuddy -c 'Add :get-task-allow bool true' "$ENT"; }
find "$APP/Frameworks" "$APP/Extensions" -name '*.framework' -type d -prune -print0 2>/dev/null | xargs -0 -I{} codesign --force --sign - {} >/dev/null
APPEX_ENT=$(mktemp)
printf '<?xml version="1.0" encoding="UTF-8"?><plist version="1.0"><dict><key>get-task-allow</key><true/></dict></plist>' >"$APPEX_ENT"
for appex in "$APP"/Extensions/*.appex; do
	[ -d "$appex" ] && codesign --force --sign - --entitlements "$APPEX_ENT" "$appex"
done
rm -f "$APPEX_ENT"
codesign --force --sign - --entitlements "$ENT" "$APP"
rm -f "$ENT"
codesign -d --entitlements - "$APP" 2>/dev/null | grep -o -E 'get-task-allow|increased-memory-limit|extended-virtual-addressing' | sort -u
mkdir -p "$OUT"
TMP=$(mktemp -d)
trap 'rm -rf "$TMP"' EXIT
mkdir -p "$TMP/helper/Payload" "$TMP/plain/Payload"
cp -R "$APP" "$TMP/helper/Payload/"
cp -R "$APP" "$TMP/plain/Payload/"
rm -rf "$TMP/plain/Payload/LinDeck.app/Extensions"
rm -f "$OUT/LinDeck-SideStore.ipa"
(cd "$TMP/helper" && rm -f "$OUT/LinDeck-JITHelper.ipa" && zip -qry "$OUT/LinDeck-JITHelper.ipa" Payload)
(cd "$TMP/plain" && rm -f "$OUT/LinDeck.ipa" && zip -qry "$OUT/LinDeck.ipa" Payload)
# The entitlements of LinDeck.ipa, for the source's appPermissions (AltStore checks they match).
codesign -d --entitlements - --xml "$TMP/plain/Payload/LinDeck.app" 2>/dev/null >"$OUT/entitlements.plist"
ls -l "$OUT"
