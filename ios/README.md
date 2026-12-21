# LinDeck for iOS

LinDeck for iOS runs each installation in a virtual machine: QEMU (aarch64, TCG with JIT or with its interpreter) in the app's process. iOS allows no ptrace, seccomp, fork or exec, so proot and gVisor can't run there. The VM runs the same distributions and the same scripts (`app/src/main/assets/distro`) as LinDeck on Android.

Sideload only. LinDeck runs on the phone alone, with no computer connected. Each VM start chooses QEMU's engine, in this order:

1. **A debugger already attached** (StikDebug, Xcode): JIT.
2. **LinDeck's JIT helper** (`LinDeckJIT`, an ExtensionKit extension, in `LinDeck-JITHelper.ipa`): it runs StikJIT (StikDebug's JIT enabler, MPL-2.0) in a process of its own and attaches a debugger to LinDeck over LocalDevVPN's tunnel to the phone's own debug service. With TXM (A15 and later on iOS 26 and later), StikJIT's legacy script prepares the code buffer QEMU asks for with `brk #0x69`, then detaches. LinDeck opens LocalDevVPN when its tunnel is down.
3. **StikDebug**, opened with `stikdebug://enable-jit` (LinDeck's process ID, `legacy.js`): it attaches and returns to LinDeck. AltStore and SideStore don't install apps with an `Extensions` folder yet, so `LinDeck.ipa` has no helper and uses this.
4. **The interpreter**: QEMU with TCG's interpreter (UTM SE's build), which needs no JIT and starts every time, offline too. Measured on a Mac with the same Debian session, it is 7 to 10 times slower than JIT: the MATE panel up in 34 s instead of 5 s, Speech Dispatcher in 40 s instead of 5 s.

JIT needs a pairing file: LinDeck makes one on the phone (JIT Settings > Create Pairing File, iOS 27), or imports one (`Documents/StikJIT/pairingFile.plist`). The first VM start of a process decides the engine: QEMU's two builds can't both load in one process (Quit LinDeck changes it).

## Architecture

- **QEMU**: `qemu-aarch64-softmmu.framework` from UTM's iOS sysroots: with TCG's JIT (UTM's QEMU 10, which asks for its code buffer with `brk #0x69` in `tcg_region_init` while traced), and with TCG's interpreter in `Frameworks/TCI` with the libraries of its own build (`@loader_path/..`). `QEMURunner.m` loads one with `dlopen` and runs it on its own thread, as UTM does on iOS; `JITController.swift` chooses.
- **Guest kernel** (`guest/kernel`): Linux 6.18 LTS, the arm64 defconfig without modules, with virtio, 9p, DRM (virtio-gpu), netfilter and namespaces built in.
- **initramfs** (`guest/initramfs`): Alpine Linux's busybox, e2fsprogs, GNU tar, zstd, xz, pv and unsquashfs. On an installation's first boot (`lindeck.install=1`) it formats the disk and extracts the archives the app downloaded (`install.list`: tar archives, Docker Hub layers with whiteouts, squashfs). On every boot it mounts the disk, the distro scripts (9p, `/run/lindeck/distro`) and the network, then starts the agent.
- **lindeck-agent** (`guest/agent`, Go, static): PID 1, or a systemd service with `lindeck.init=systemd`. It runs commands for the app as root or as the Linux user, as `proot.run` does on Android. It listens on and connects to Unix sockets in `/run/lindeck` for the app (`keys.sock`, `vnc.sock`), and copies sound between PulseAudio's FIFOs and the audio port.
- **Ports** (virtio-serial; QEMU's Unix sockets in the app's tmp folder): `lindeck.control` carries streams in frames (`frame.go`, `ControlChannel.swift`); `lindeck.audio` carries s16le, 48000 Hz, stereo PCM in both directions.
- **Sound**: Alpine Linux's PulseAudio with its own musl (`guest/vm/pulse.sh`), so it runs in every distribution. Programs connect to `/run/lindeck/pulse.sock` as on Android. The pipe sink goes to the app (`AudioOutput.swift`, AVAudioEngine); the pipe source takes audio input.
- **Keys**: the hardware keyboard's HID usages are mapped to evdev codes (Linux's `hid_keyboard` table) and sent to `keyinject.py` through `keys.sock`, with Android's record format.
- **Desktop View**: an RFB client (`RFBClient.swift`) on Xvnc's `vnc.sock` through the agent, or on QEMU's VNC server (virtio-gpu) for Wayland desktops. Touch points directly; keys go to Linux.
- **Wayland desktops** (Sway, Plasma, GNOME Shell): on virtio-gpu, with the virtio tablet and LinDeck Keyboard, a uinput device the agent makes and the app's keys feed; `guest/vm/seat.sh` starts udev for libinput and gives the Linux user the devices.
- **Clipboard**: `clipboard.py` on Xvnc's display, connected to the app through `clipboard.sock`.
- **Shared folder**: LinDeck's folder in the Files app (`Documents/Shared`) is `/sdcard` in Linux (9p, Linux owners in extended attributes).
- **Terminal**: a root bash on a pseudo-terminal (`terminal-pty.py`), as on Android.
- **Keyboard and gesture profiles**: Android's key engine and gesture recognizer, ported (`Input/`), with the same profiles and `input.json` format.
- **Game controllers**: each one an Xbox 360 controller in Linux (a uinput device the agent makes, fed from the GameController framework).
- **Export and import**: `guest/vm/export.sh` streams the installation as Android's archive layout (zstd tar with `lindeck-export.json` and `rootfs/`) to LinDeck's Exports folder; Import Installation installs one.
- **Updates**: the workflow publishes the pre-release `ios-dev` with `source.json`, a SideStore source that installs and updates LinDeck on the phone.
- **Init modes**: Standard (the agent is init; as proot mode) and systemd (the distribution's systemd boots; as gVisor mode, for systemd, Docker, Flatpak and Snap). NixOS uses systemd only.

## Build

```
scripts/fetch-sysroot.sh     # UTM's iOS sysroots, JIT and TCI, to ~/Developer (gh, signed in)
scripts/fetch-stikjit.sh     # StikJIT 2.0.1 to build/StikJIT.xcframework
scripts/build-pairing.sh     # pairing/ (Rust, idevice) for on-device pairing
guest/build.sh               # kernel and initramfs to ~/Developer/lindeck-ios-build (Docker, Go)
xcodegen                     # LinDeck.xcodeproj from project.yml
```

`scripts/make-ipa.sh` builds `build/ipa/LinDeck.ipa` (for AltStore and SideStore) and `build/ipa/LinDeck-JITHelper.ipa` (with the JIT helper), ad-hoc signed with LinDeck's entitlements for the signer to request. The signer must keep `get-task-allow` (a development signature) for JIT. Xcode 26.5 builds them; installing from Xcode on iOS 27 needs Xcode 27, which needs macOS 26.6.

The workflow `.github/workflows/ios.yml` builds the same IPAs on GitHub's runners (arm64 Linux for the guest, the Xcode 27 image for the app). UTM's CI keeps the sysroot artifacts for 90 days; after that, `fetch-sysroot.sh` needs newer artifact IDs, or a copy of the sysroots in a LinDeck release.

## Install on the phone

The workflow publishes LinDeck's AltStore source at
`https://github.com/aaron-gh/LinDeck/releases/download/ios-dev/source.json`. AltStore Classic and SideStore both read it: add the source, install LinDeck from it, and they update it on the phone. They install `LinDeck.ipa` (no JIT helper: they don't install apps with an `Extensions` folder yet). AltStore checks that the IPA's entitlements match the source's `appPermissions`; `make-source.py` takes them from the built app.

- **AltStore Classic** (2.3 and later): its Remote AltServer installs and refreshes apps over Wi-Fi with no computer, through a remote server and LocalDevVPN; on iOS 27 the pairing is made on the phone. The remote server signs the app with your Apple ID.
- **SideStore**: signs on the phone, with LocalDevVPN; a pairing file once.
- **Xcode or a development signature**: `LinDeck-JITHelper.ipa`, with the JIT helper.

## Set up JIT on the phone

1. Turn on Developer Mode.
2. Install LocalDevVPN, and StikDebug for `LinDeck.ipa`.
3. In LinDeck, choose JIT Settings > Create Pairing File. In Settings, open Privacy & Security > Developer Mode, choose LinDeck, and type the PIN LinDeck shows (also in a notification). Or import a pairing file from StikDebug or idevice_pair.
4. Start Session. The first time, the Developer Disk Image is downloaded and mounted.

## Test the guest on a Mac

`tools/vm-host.py` runs the same VM with Homebrew's QEMU (HVF, or TCG as on the iPhone) and acts as the app:

```
tools/fetch-rootfs.py debian /tmp/rootfs-debian
tools/vm-host.py install --disk /tmp/debian.img --install /tmp/rootfs-debian --exec 'bash /run/lindeck/distro/setup.sh'
tools/vm-host.py run --disk /tmp/debian.img --exec 'cat /etc/os-release'
```

## Status

Done and tested on a Mac (Homebrew QEMU with the same devices): the VM (install, boot, agent), Android's setup.sh unchanged, the session (MATE, Orca), sound, the shared folder, the Terminal, Desktop View's RFB connection through the agent, clipboard sync both ways, Sway on virtio-gpu with LinDeck Keyboard, game controllers (Xbox 360 uinput devices), export and import (round trip), software.py search. The key engine and the gesture recognizer pass their self-tests on the Mac (`KeyEngineSelfTest.swift`, `GestureRecognizerSelfTest.swift`).

Done, not tested: the distribution downloads with digest, SHA-256 and signature checks, audio input, Type Text, console mode, installing and removing desktops, Install and Build LINDA, keyboard profiles in the app, the Gesture Pad, on-device pairing, the SideStore source and the iOS workflow.

Not tested on a device yet: anything on the iPhone, including the JIT helper (and whether iOS asks to approve it), StikDebug's return, LocalDevVPN's return, on-device pairing, and the interpreter build.

Not possible on iOS: braille displays (iOS gives them to VoiceOver only) and USB security keys (no USB HID access for apps). Not ported: importing Android exports (their owners are the Android app's UID), editing profiles in the app (Android's profile editor), the key log.
