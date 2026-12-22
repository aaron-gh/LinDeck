# LinDeck

LinDeck runs Linux on an Android phone (Debian, Ubuntu, Fedora, Arch Linux ARM, Gentoo or NixOS), with a desktop, a screen reader, sound and Linux apps. You use it with a keyboard: LinDeck sends the keys of a hardware keyboard to Linux, so a desktop screen reader such as LINDA reads the Linux desktop, apps and web pages the way it does on a computer. LinDeck doesn't need root.

The [LinDeck User Guide](docs/user-guide/user-guide.md) describes every feature. The same guide is in the app: choose **User Guide** in the **App** tab.

**LinDeck Go** is a separate app with one screen: it installs LinDeck's Arch Linux ARM image, with LINDA, Orca and Firefox set up, and starts its desktop, LinDeck Classic: a window manager and shell that work as Windows XP and 7 do (Start menu, taskbar, Alt+Tab, Windows' keys), with Explorer (Compressed Folders too), Notepad, Calculator, Command Prompt, Picture Viewer, Task Manager and Control Panel as in Windows XP, and no MATE (`app/src/main/assets/distro/lindeckwm`, tests in `tools/lindeck-wm-test`). Download `lindeck-go.apk` from the [LinDeck Go release](https://github.com/aaron-gh/LinDeck/releases/tag/go-stable). LinDeck installs the same image with **Install the Arch Linux ARM Image**. The image, LinDeck OS, is built with mkosi in the lindeck-os repository, with LinDeck Classic and LINDA as Arch packages; **Update System** puts a newer one in place of an installed system and keeps the user's files and packages.

**LinDeck for iOS** runs the same distributions and desktops on an iPhone, in a virtual machine (iOS 26 or later; in development, `ios/`). AltStore or SideStore installs it from LinDeck's source, `https://github.com/aaron-gh/LinDeck/releases/download/ios-dev/source.json`; StikDebug turns on JIT. See [Install LinDeck on an iPhone](docs/ios-guide/install.md).

## Features

- Three modes for each installation: proot (the fastest desktop and screen reader), hybrid (the desktop under proot; systemd, Docker and system services in a gVisor sandbox) and gVisor (everything in the sandbox, with systemd, Docker, Flatpak, Snap and Linux namespaces).
- Debian 13, Ubuntu 26.04 LTS or Fedora 45, each installed separately, with the MATE, Xfce, LXQt, i3, GNOME Flashback or KDE Plasma (X11) desktop (Plasma X11 on Debian and Ubuntu only), or the Sway, KDE Plasma (Wayland) and GNOME Shell desktops, which run as Wayland display servers on a display, keyboard and pointer LinDeck emulates.
- Arch Linux ARM and Gentoo stage 3 as base systems, for users who build their system themselves, with a root shell in **Terminal**. LinDeck's session starts the desktop you install; on Arch Linux ARM, LinDeck can also install its own desktop.
- NixOS 26.11 in gVisor mode, with NixOS's init and systemd, configured in `/etc/nixos/configuration.nix` with LinDeck's NixOS module. **Install LinDeck's Desktop** adds MATE, Orca and Firefox; **Build LINDA** builds LINDA's own Nix package.
- LINDA, the NVDA screen reader for Linux, downloaded ready to run or built on the phone, or Orca. A console mode runs a shell with the Fenrir screen reader.
- Every key of a hardware keyboard goes to Linux, including Alt+Tab and the Windows key. Meta+Grave, or holding Back, switches the keyboard between Linux and Android.
- Keyboard profiles add commands to keys that are pressed, held or pressed twice. Profiles for phone keyboards add Ctrl, Escape, Tab, numbers and symbols, and other profiles put LINDA commands, navigation keys and desktop shortcuts on single letters.
- Gesture profiles turn touch gestures into keys, such as the browse mode letters for web pages.
- **Type Text** sends text typed or dictated with Android to Linux.
- Braille displays connected to SandFly work in Linux through BRLTTY, with Orca and LINDA.
- USB security keys (FIDO2, U2F) work in Linux browsers and programs for two-step sign-in and passkeys.
- **Terminal**: a root shell whose output the Android screen reader reads, with command history.
- Linux sound plays through Android, and Linux programs record from Android audio input devices, with a choice of device and audio source (Microphone, Camcorder, Unprocessed and others).
- LinDeck's X server is Termux:X11's, built in, in every mode: it draws into **Desktop View** and supports DRI3, so Vulkan and OpenGL (Zink) programs use the GPU with GPU support.
- The Wayland desktops run as display servers on a display, keyboard and pointer LinDeck emulates, in every mode, on the GPU with GPU support (gVisor installations included); LINDA takes their keys through its key helper, linda-keyd, which LinDeck starts with the session.
- **Desktop View** shows the desktop on the phone's screen, with touch as a touchpad or direct pointing, and a connected mouse.
- Android's Files app and file pickers show the Linux home folder. With All files access, Linux has the phone's storage at `/sdcard`.
- Clipboard sync: text copied in Linux goes to the Android clipboard, and Android text goes to Linux.
- The **Software** screen installs the distribution's apps, package files and AppImages. `sudo` works in a terminal.
- x86_64 Linux programs and AppImages run through box64, after **Install x86_64 Support** on the **Software** screen (not on Arch Linux ARM, Gentoo or in gVisor installations).
- Windows programs run in Wine for 64-bit ARM (Hangover), with FEX and box64 for x86 code, after **Install Windows Support** (Debian and Ubuntu). Programs that speak through NVDA's controller library speak through Speech Dispatcher. **Install Audiogame Manager** adds Stormux's installer for Windows audio games.
- Game controllers connected to the phone are Xbox 360 controllers in Linux, for SDL games and Wine.
- On phones with an Adreno GPU, **Install GPU Support** installs Turnip, Mesa's Vulkan driver, for Vulkan programs and DXVK in Wine.
- **Install Steam** installs Valve's Steam client for ARM in Steam Deck mode, readable with LINDA and Orca, with Windows games through Valve's ARM64 Proton and x86 Linux games through FEX.
- An installation exports to one file, with its apps, home folder and settings, and imports on another phone.
- LinDeck updates itself from GitHub releases, with a choice of stable releases or development builds.

## Requirements

- Android 12 or later on a phone with a 64-bit ARM processor.
- A hardware keyboard: Bluetooth, USB, or the built-in keyboard of a keyboard phone.
- About 2.5 GB of storage for each installation with a desktop, and 2.6 GB more while LINDA is built on the phone. The Arch Linux ARM image (LinDeck Go) is a 1.1 GB download and takes about 6 GB.
- An internet connection for the first setup.

## Get started

1. Download `lindeck.apk` from the [latest release](https://github.com/aaron-gh/LinDeck/releases/latest), install it, and open LinDeck.
2. Follow the welcome guide. It turns on LinDeck Keyboard, the accessibility service that sends keys to Linux, and installs the distribution you choose and the desktop.
3. Choose **Install LINDA** to download LINDA (Debian, Ubuntu and Fedora), or **Build LINDA** to build it on the phone (Arch Linux ARM). Until then, Orca reads the desktop.
4. Choose **Start Session**.

See [Get started](docs/user-guide/user-guide.md#getting-started) in the user guide.

## Use LinDeck with SandFly

While keyboard capture is on, LinDeck takes every key from SandFly through SandFly's keyboard input API, in front or in the background, so SandFly runs none of its commands on keys for Linux. See [Use LinDeck with SandFly](docs/user-guide/user-guide.md#setup-sandfly).

## Licences

LinDeck is licensed under the GNU General Public License, version 3 or later. It includes:

- proot from Termux (GPL-2.0-or-later), with LinDeck's changes in `native/proot`.
- gVisor (Apache-2.0), with LinDeck's changes in `native/gvisor`.
- talloc (LGPL-3.0-or-later).
- PulseAudio libraries and modules (LGPL-2.1-or-later), built by GameNative, from VoxDeck.
- zstd-jni (BSD-2-Clause), for the NixOS image.
- The gesture recognizer of VoxDeck, from Portputer (Apache-2.0).
- Termux:X11 (GPL-3.0), LinDeck's X server, built from the source `native/lorie/fetch.sh` fetches, with the X.Org server and libraries it includes.
- The nvdaControllerClient DLLs of nvda2speechd by Rastislav Kish (LGPL-2.1-only), built by `native/wine/build.sh`.

## For developers

LinDeck builds on Windows, macOS and Linux (x86-64). The app needs:

- JDK 21, and the Android SDK with its folder in `ANDROID_HOME`. Gradle downloads the SDK packages it needs once you have accepted their licences.
- Python 3.8 or later and Bison, in `PATH`. On Windows: `winget install Python.Python.3.14 WinFlexBison.win_flex_bison`. On a Mac, Xcode's command line tools have both.
- Go and NDK 27.3.13750724, for gVisor.

On Windows, run the `.sh` scripts in Git Bash, which comes with Git, and use `gradlew.bat` in place of `./gradlew` in PowerShell. Only the first two scripts and Gradle are needed to build the app: the results of the others are in the repository or in releases. `native/gvisor/build.sh` can be left out if you use only proot installations.

To build LinDeck:

```
native/lorie/fetch.sh        # Termux:X11's source (the X server), which Gradle builds with the app
native/gvisor/build.sh       # gVisor for hybrid and gVisor installations (Go and the NDK; see native/gvisor/SOURCES.md)
native/proot/build.sh        # proot and its loader, from third_party/ (see native/proot/SOURCES.md)
native/hid/build.sh          # liblindeck-hid.so: USB security keys as hidraw devices, game controllers as evdev devices, executable page copies for Wine (Docker; see native/hid)
native/wine/build.sh         # nvdaControllerClient32.dll and nvdaControllerClient64.dll for Windows support (Docker)
native/turnip/build.sh       # Turnip with KGSL support for Install GPU Support (Docker; CI: .github/workflows/turnip.yml)
tools/linda-build/build.sh   # LINDA for Install LINDA, in the distribution's arm64 container (CI: .github/workflows/linda.yml)
./gradlew :app:assembleFullDebug     # LinDeck; or :app:assembleFullRelease
./gradlew :app:assembleGoDebug       # LinDeck Go; or :app:assembleGoRelease
./gradlew :app:testFullDebugUnitTest
```

Installation IDs are the distribution (`debian`, `ubuntu`, `fedora`, `arch`, `gentoo`) for proot, with `-hybrid` or `-gvisor` for the other modes; NixOS is `nixos-gvisor` only. The `command` action runs in the installation given with `--es distribution ID` while no session runs. `hostcommand` runs Android's `sh` in the app process, in the app's files folder. In debug builds, `files/run/gvisor-flags` adds `runsc` flags, such as `--debug --strace`, at the next sandbox start; the logs are in `files/gvisor/log`.

Builds are signed with the key in `~/.android/lindeck-release.jks` (or `LINDECK_KEYSTORE`), with its password in `LINDECK_KEY_PASSWORD` or, on a Mac, the Keychain item "LinDeck Android signing key". Without the key, builds are signed with the debug key and don't update published builds.

Each push to `master` publishes a development build as the `dev` pre-release. A tag `v<version>` that matches `lindeckVersion` in `app/build.gradle` publishes a stable release, with notes from `release-notes/<version>.md`.

Debug builds accept these commands from adb:

```
adb shell am start-foreground-service -a start|stop|restart|build_linda -n io.github.aaron_gh.lindeck/.SessionService
adb shell am start-foreground-service -a install|setup|session_setup|remove_distribution --es distribution debian-hybrid -n io.github.aaron_gh.lindeck/.SessionService
adb shell am start-foreground-service -a command --es command 'uname -a' -n io.github.aaron_gh.lindeck/.SessionService
adb shell am start-foreground-service -a usercommand --es command 'id' -n io.github.aaron_gh.lindeck/.SessionService
adb shell am start-foreground-service -a hostcommand --es command 'ls gvisor/log' -n io.github.aaron_gh.lindeck/.SessionService
adb shell am start-foreground-service -a text --es text 'ls\n' -n io.github.aaron_gh.lindeck/.SessionService
adb shell am start-foreground-service -a key --ei key 110 -n io.github.aaron_gh.lindeck/.SessionService
adb shell am start-foreground-service -a clipboard -n io.github.aaron_gh.lindeck/.SessionService
adb shell am start-foreground-service -a software --es op install --esa args thunderbird -n io.github.aaron_gh.lindeck/.SessionService
adb shell am start -n io.github.aaron_gh.lindeck/.DesktopViewActivity
adb shell am start -n io.github.aaron_gh.lindeck/.WelcomeActivity
adb shell am start -n io.github.aaron_gh.lindeck/.UserGuideActivity
adb shell am start -n io.github.aaron_gh.lindeck/.AudioInputActivity
adb shell am start -n io.github.aaron_gh.lindeck/.TerminalActivity
adb shell run-as io.github.aaron_gh.lindeck tail -f files/logs/lindeck.log
```
