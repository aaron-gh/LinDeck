# Install LinDeck on an iPhone

LinDeck for iOS runs Linux in a virtual machine on the iPhone. It isn't in the App Store: a sideloading app installs it, and keeps it up to date, on the phone. No computer is needed with iOS 27.

LinDeck runs Linux fast with JIT, which StikDebug turns on. Without JIT, LinDeck runs Linux with an interpreter, 7 to 10 times slower: a desktop with a screen reader is hard to use that way, console mode with Fenrir less so.

## What you need

- iOS 26 or later. iOS 27 for making pairing files on the phone.
- A hardware keyboard.
- About 3 GB of storage for each installation with a desktop.
- Wi-Fi for the first setup.

## 1. A sideloading app

Install AltStore Classic (2.3 or later) or SideStore, as their websites describe:

- AltStore Classic: [altstore.io](https://altstore.io). Its Remote AltServer installs and refreshes apps over Wi-Fi; on iOS 27 its pairing is made on the phone. A remote server signs the apps with your Apple ID.
- SideStore: [sidestore.io](https://sidestore.io). It signs apps on the phone.

With a free Apple ID, sideloaded apps run for 7 days: the sideloading app refreshes them. With a paid developer account, for a year.

## 2. Developer Mode

Turn on Settings > Privacy & Security > Developer Mode, and restart the iPhone when iOS asks. The option appears once a sideloaded app is installed. StikDebug needs it.

## 3. LinDeck

1. In AltStore or SideStore, add LinDeck's source:
   `https://github.com/aaron-gh/LinDeck/releases/download/ios-dev/source.json`
2. Install LinDeck from the source. The sideloading app updates it from the same source.

## 4. StikDebug, for JIT

StikDebug attaches a debugger to LinDeck, which is what turns JIT on. LinDeck opens it when a session starts.

1. In AltStore or SideStore, add StikDebug's source, `https://stikdebug.xyz/index.json`, and install StikDebug.
2. Make StikDebug's pairing file: in StikDebug, choose Settings > Pair a Device > Pair iPhone or iPad, and follow the steps (iOS 27). The pairing file stops working when the iPhone's passcode changes: make it again then. On iOS 26, a computer makes it with [iloader](https://iloader.app).
3. Set up the loopback VPN: in StikDebug, choose Settings > Set Up Loopback VPN. It installs Clash Mi from the App Store and imports the `loopback.yaml` profile. In Clash Mi, choose `loopback.yaml` and turn the VPN on.

The VPN must be on when LinDeck starts a session.

## 5. Install Linux and start a session

1. Open LinDeck and choose an installation: LinDeck OS (Arch Linux ARM with LinDeck Classic and LINDA), Debian, Ubuntu, Fedora, Arch Linux ARM, Gentoo or NixOS, each in Standard or systemd mode.
2. Choose Install. LinDeck downloads the distribution and sets it up.
3. Choose Start Session. LinDeck opens StikDebug, which turns on JIT and returns to LinDeck; the desktop and the screen reader start.

The main screen shows the engine: "Engine: JIT" or "Engine: interpreter". The keyboard goes to Linux while the session runs; Command+Grave switches it between Linux and iOS.

LinDeck starts one VM per launch: one installation's. Sessions of that installation stop and start again as often as needed. To start or install another installation, close LinDeck in the App Switcher and open it again.

## Without StikDebug

Without StikDebug, or when JIT can't be turned on (the VPN is off, the pairing file no longer works), LinDeck starts Linux with the interpreter. To use JIT afterwards, choose Quit LinDeck, turn the VPN on, and open LinDeck again: a running LinDeck can't change its engine.

To always use the interpreter, turn off JIT Settings > Use JIT.

## LinDeck with its own JIT helper

`LinDeck-JITHelper.ipa`, on the same release, has a JIT helper inside LinDeck and doesn't need StikDebug. AltStore and SideStore can't install it yet (they don't install apps with an Extensions folder); an app signed with a development certificate, or installed from Xcode, can. Then:

1. In LinDeck, choose JIT Settings > Create Pairing File. In Settings, open Privacy & Security > Developer Mode, choose LinDeck, and type the PIN LinDeck shows (also in a notification). On iOS 26, choose Import Pairing File instead.
2. Set up the loopback VPN: in LinDeck, choose JIT Settings > Set Up Loopback VPN. It opens Clash Mi in the App Store; install it, then choose Set Up Loopback VPN again to import the `loopback.yaml` profile. In Clash Mi, choose `loopback.yaml` and turn the VPN on. LinDeck turns it on by itself later when it is off.
3. Start Session. The first time, the helper downloads the Developer Disk Image and mounts it.

## When JIT doesn't turn on

- Check that the loopback VPN is on.
- Make StikDebug's pairing file again (after a passcode change, or a restore).
- Restart the iPhone: the Developer Disk Image is mounted again.
- With the JIT helper: JIT Settings > Reset Developer Disk Image.
- LinDeck's Log, on the main screen, shows each step of turning on JIT and why it failed.
