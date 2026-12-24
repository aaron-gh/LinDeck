#!/bin/bash
# Builds LinDeck with automatic signing (the team's development certificate and profiles, which Xcode
# makes: Xcode > Settings > Accounts) and installs it on an iPhone with devicectl, over USB or over the
# network once the iPhone has been paired. With a pairing file, places it where LinDeck's JIT helper
# reads it (Documents/StikJIT/pairingFile.plist).
#
#   install-device.sh [DEVICE] [PAIRING_FILE]
# DEVICE: devicectl's identifier or name; default the first paired iPhone.
# PAIRING_FILE: default ~/Developer/lindeck-ios-build/pairing/pairingFile.plist when it exists.
set -euo pipefail
HERE=$(cd "$(dirname "$0")/.." && pwd)
DEVICE=${1:-$(xcrun devicectl list devices 2>/dev/null | awk '/iPhone/ && (/available/ || /connected/) {for (i = 1; i <= NF; i++) if ($i ~ /^[0-9A-F]{8}-[0-9A-F]{4}-/) {print $i; exit}}')}
PAIRING=${2:-$HOME/Developer/lindeck-ios-build/pairing/pairingFile.plist}
[ -n "$DEVICE" ] || { echo "No paired iPhone"; exit 1; }
DD=$HERE/build/dd-device
cd "$HERE"
# A free Apple ID's Personal Team can't have the memory entitlements.
ENTITLEMENTS=()
if defaults read com.apple.dt.Xcode IDEProvisioningTeamByIdentifier 2>/dev/null | grep -q 'isFreeProvisioningTeam = 1'; then
	ENTITLEMENTS=(CODE_SIGN_ENTITLEMENTS=LinDeck/LinDeck-PersonalTeam.entitlements)
fi
xcodegen generate >/dev/null
xcodebuild -project LinDeck.xcodeproj -scheme LinDeck -configuration Release \
	-destination "generic/platform=iOS" -derivedDataPath "$DD" -allowProvisioningUpdates "${ENTITLEMENTS[@]}" build \
	| grep -E ' error: |BUILD (SUCCEEDED|FAILED)'
APP=$DD/Build/Products/Release-iphoneos/LinDeck.app
codesign -d --entitlements - "$APP" 2>/dev/null | grep -o -E 'get-task-allow|increased-memory-limit|extended-virtual-addressing' | sort -u
xcrun devicectl device install app --device "$DEVICE" "$APP"
# The pairing file needs the Remote Pairing record StikJIT reads (public_key): made over USB by
# tools/pairing-file when missing.
TOOL=$HERE/tools/pairing-file/target/release/lindeck-pairing-file
if ! plutil -extract public_key raw "$PAIRING" >/dev/null 2>&1; then
	[ -x "$TOOL" ] || (cd "$HERE/tools/pairing-file" && cargo build --release -q)
	UDID=$(xcrun devicectl device info details --device "$DEVICE" 2>/dev/null | awk '/udid:/ {print $NF; exit}')
	mkdir -p "$(dirname "$PAIRING")"
	"$TOOL" "$UDID" "$PAIRING" && chmod 600 "$PAIRING"
fi
if [ -f "$PAIRING" ]; then
	xcrun devicectl device copy to --device "$DEVICE" --domain-type appDataContainer \
		--domain-identifier net.aaronhewitt.lindeck --source "$PAIRING" \
		--destination Documents/StikJIT/pairingFile.plist
	echo "Pairing file placed"
fi
