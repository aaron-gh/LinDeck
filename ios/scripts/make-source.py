#!/usr/bin/env python3
"""Writes LinDeck's AltStore source (source.json), which AltStore Classic and SideStore both read: they
install LinDeck.ipa and update it on the phone. The format is AltStore's
(https://faq.altstore.io/developers/make-a-source). appPermissions lists the IPA's entitlements
exactly (AltStore refuses an IPA whose entitlements differ), from make-ipa.sh's entitlements.plist.

  make-source.py IPA ENTITLEMENTS_PLIST DOWNLOAD_URL SOURCE_URL VERSION BUILD OUTPUT
"""
import datetime
import json
import os
import plistlib
import sys

ipa, entitlements_plist, url, source_url, version, build, out = sys.argv[1:8]
with open(entitlements_plist, "rb") as f:
    entitlements = plistlib.load(f) if os.path.getsize(entitlements_plist) else {}
# AltStore adds these itself.
skip = {"application-identifier", "com.apple.developer.team-identifier"}
icon = "https://raw.githubusercontent.com/aaron-gh/LinDeck/master/ios/LinDeck/Assets.xcassets/AppIcon.appiconset/icon-1024.png"
description = ("LinDeck runs Linux on the iPhone in a virtual machine: Debian, Ubuntu, Fedora, Arch Linux ARM, "
               "Gentoo or NixOS, with a desktop, the LINDA or Orca screen reader, sound and the hardware keyboard. "
               "JIT (StikDebug, with a pairing file and LocalDevVPN) makes it fast; without JIT it runs slower, "
               "with QEMU's interpreter.")
now = datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")
source = {
    "name": "LinDeck",
    "identifier": "net.aaronhewitt.lindeck.source",
    "sourceURL": source_url,
    "subtitle": "Linux with a screen reader, in a VM",
    "description": description,
    "iconURL": icon,
    "website": "https://github.com/aaron-gh/LinDeck",
    "tintColor": "#1E3A5F",
    "featuredApps": ["net.aaronhewitt.lindeck"],
    "apps": [{
        "name": "LinDeck",
        "bundleIdentifier": "net.aaronhewitt.lindeck",
        "developerName": "LinDeck",
        "subtitle": "Linux with a screen reader, in a VM",
        "localizedDescription": description,
        "iconURL": icon,
        "tintColor": "#1E3A5F",
        "category": "utilities",
        "versions": [{
            "version": version,
            "buildVersion": build,
            "marketingVersion": f"{version} ({build})",
            "date": now,
            "localizedDescription": f"Development build {build}.",
            "downloadURL": url,
            "size": os.path.getsize(ipa),
            "minOSVersion": "26.0",
        }],
        "appPermissions": {
            "entitlements": sorted(k for k in entitlements if k not in skip),
            "privacy": {
                "NSMicrophoneUsageDescription": "Audio input for Linux programs.",
                "NSLocalNetworkUsageDescription": "Finds the device's Remote Pairing service to enable JIT.",
            },
        },
    }],
    "news": [],
}
with open(out, "w") as f:
    json.dump(source, f, indent=2)
