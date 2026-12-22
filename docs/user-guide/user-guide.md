# LinDeck User Guide

## Get started {#getting-started}

LinDeck runs Linux on an Android phone (Debian, Ubuntu, Fedora, Arch Linux ARM, Gentoo or NixOS), with a desktop, a screen reader, sound and Linux apps. You use it with a keyboard: LinDeck sends the keys of a hardware keyboard to Linux, so a desktop screen reader such as LINDA reads the Linux desktop, apps and web pages the way it does on a computer. If you prefer a command line, LinDeck can run a shell with the Fenrir console screen reader instead of a desktop.

LinDeck doesn't need root. It runs Linux with proot, which redirects the files and system calls of Linux programs into the app's own storage, or in a gVisor sandbox, which runs systemd and programs that need Linux namespaces, such as Docker and Flatpak. See [](#setup-mode).

### What you need {#getting-started-needs}

- A phone with Android 12 or later and a 64-bit ARM processor. Nearly every phone sold since 2019 qualifies.
- A hardware keyboard: a Bluetooth or USB keyboard, or the built-in keyboard of a keyboard phone such as the Zinwa Q25.
- Storage: about 2.5 GB for Debian, Ubuntu or Fedora with the MATE desktop, LINDA and Firefox. Arch Linux ARM's base system takes about 2 GB, and 3.5 GB with LinDeck's desktop; Gentoo's stage 3 takes about 1.2 GB. NixOS with LinDeck's desktop takes about 5 GB, and LINDA's Nix package 3 GB more. Each installation takes its own storage. Building LINDA on the phone, instead of installing it, needs about 2.6 GB more until you remove its build files. See [](#screen-readers-clean).
- An internet connection for the first setup, which downloads about 1.5 GB.

Note: Android 12 and later stop apps that run more than 32 child processes. A Linux desktop runs more than that. See [](#setup-child-processes).

### Install LinDeck {#getting-started-install}

1. On the phone, download `lindeck.apk` from the latest release on the [LinDeck releases page](https://github.com/aaron-gh/LinDeck/releases/latest).
2. Open the downloaded file.
3. If Android shows a message about installing unknown apps, allow the browser or file manager to install apps, then go back and open the file again.
4. Choose **Install**.

The first time you open LinDeck, the welcome guide opens. See [](#getting-started-welcome).

### The welcome guide {#getting-started-welcome}

The welcome guide explains what LinDeck does and takes you through the first setup, one page at a time:

1. What LinDeck is.
2. What it needs: storage, a keyboard and an internet connection.
3. Notifications and battery use.
4. The child process limit of Android.
5. LinDeck Keyboard, the accessibility service that sends keys to Linux.
6. The keyboard capture shortcut.
7. The session type, desktop and screen reader.
8. The keyboard mode.
9. Choosing a distribution and its mode, installing it, and installing LINDA.

Choose **Next** and **Back** to move between pages, and **Skip** to close the guide. Every setting in the guide is also in the tabs of the main screen. To open the guide again, choose **Welcome Guide** in the **App** tab.

### The main screen {#getting-started-main-screen}

The status of the session is at the top of the main screen, above the tabs. It is the same in every tab.

### Tasks and progress {#getting-started-tasks}

Installing, building LINDA, installing packages and other tasks that take time show below the status on the main screen, at the top of the **Software** screen, and in the LinDeck notification:

- The task's name, such as **Installing Braille Display Support**.
- The current step, such as "Step 3 of 9: Installing the desktop and the accessibility packages", for tasks that have steps.
- A progress bar.

While a task runs, its button shows the task's name and can't be chosen. A task started while another one runs waits for it, and shows "Waiting for the running task."

When a task ends, a message says whether it succeeded, such as "Braille display support is installed." If it failed, the **Log** tab shows the details. The message stays until the next task starts.

To cancel a task that runs without a session, choose **Cancel** in the **Session** tab or **Stop Session** in the notification.

The tabs:

- **Session**: **Start Session**, **Restart Session**, **Distribution** (with more than one distribution installed), **Desktop View**, **Type Text**, **Open Gesture Pad** and **Keyboard Capture**.
- **Settings**: **Keyboard layout**, **Screen size** and **Clipboard Sync**. Changes take effect the next time a session starts.
- **Input**: the state of LinDeck Keyboard, **Accessibility Settings**, **Keyboard Capture in Other Apps**, **Keyboard and Gesture Profiles** and **Audio Input**.
- **Linux**: **Software**, **Open Linux Files**, **Storage Access**, **Install LINDA**, **Build LINDA**, **Remove LINDA Build Files**, **Terminal** and **Root command**. They apply to the distribution used for sessions.
- **Distributions**: the installed distributions, and **Install** for the others, in each mode. Choose an installed distribution to set its **Session type**, **Desktop** and **Screen reader in session**, run **Run Desktop Setup Again** or **Remove a Desktop**, or remove it. Arch Linux ARM, Gentoo and NixOS have **Set Up LinDeck's Session** instead, and Arch Linux ARM and NixOS also **Install LinDeck's Desktop**.
- **App**: **User Guide**, **Welcome Guide**, **Battery Optimization Exemption** and **Updates**.
- **Log**: the output of sessions, installs and commands. See [](#log).

## Set up {#setup}

### Install Linux and the desktop {#setup-install}

1. In the **Distributions** tab, under **Not installed**, choose **Install** followed by the distribution's name and mode, such as **Install Debian 13 (proot) and Desktop**. See [](#setup-distribution) and [](#setup-mode).

LinDeck downloads the distribution (about 50 MB), then installs the desktop, the accessibility packages, Orca, Fenrir and Firefox (about 1.5 GB). Arch Linux ARM (an 830 MB download), Gentoo (250 MB) and NixOS (280 MB) are installed as base systems without a desktop; see [](#setup-distribution). This takes 15 to 30 minutes, depending on the connection and the phone. The main screen and the notification show each step with a progress bar, and the **Log** tab shows the output. See [](#getting-started-tasks).

You can turn off the screen while LinDeck installs.

If an installation stops, such as when the connection drops, choose the distribution in the **Distributions** tab, then **Run Desktop Setup Again**. It continues where it stopped. A download that stopped shows the distribution as partly installed; choose **Install** again.

### Install the Arch Linux ARM Image {#setup-image}

The Arch Linux ARM image, LinDeck OS, is Arch Linux ARM in proot mode, ready to use: LinDeck Classic (a desktop that works as Windows XP and 7 do, with Explorer, Notepad, Calculator, Command Prompt, Picture Viewer, Task Manager and Control Panel), LINDA, Orca and Fenrir, Firefox, Thunderbird, LibreOffice, VLC, mpv, Audacity, Transmission and yt-dlp, GStreamer's and FFmpeg's media codecs, fonts, and yay for the AUR (see [](#software-aur)). LinDeck Classic and LINDA are packages of the image. The image installs in one step, without the desktop setup, Install LINDA or Build LINDA.

1. In the **Distributions** tab, choose **Install the Arch Linux ARM Image**. The welcome guide's install page has the same button.

The image is a 1.1 GB download in two parts and takes about 6 GB of storage. LinDeck extracts it as it downloads; a dropped connection continues where it stopped. The files are put in place only once every part matches its SHA-256 checksum. The image is an installation of its own, **Arch Linux ARM Image**: it can be installed beside Arch Linux ARM (proot), each with its own files and settings. Choose the one for sessions in the **Session** tab.

The image's desktop has the keyboard shortcuts of Windows; see [](#lindeck-go-shortcuts).

### Update the system {#setup-image-update}

A new image is published each month. When one is newer than the installed system, the **Distributions** tab shows **Update System** under **Arch Linux ARM Image**. It is also shown for an image installed before LinDeck OS. Arch Linux ARM installations that aren't from the image are updated with pacman instead, and don't show it.

1. Stop the session.
2. In the **Distributions** tab, choose **Update System**.

Update System records the packages you installed with pacman or yay, downloads the image, and puts it in place of the system. Your home folder, your password, LinDeck's settings, and programs you put in `/opt` or `/usr/local/bin` stay. The packages you installed are then installed again: those from Arch Linux ARM's repositories as root, those from the AUR with yay. A package that can't be installed again is named when the update ends. Without a connection, they are installed at the next session start. Other changes to system files, such as edited files in `/etc`, are not kept. Installations with MATE as their desktop get LinDeck Classic; other desktops you installed are installed again with your packages.

The update needs about 6 GB of free storage: the previous system stays until a session in the updated one has run for 5 minutes. Until then, **Return to the Previous System** puts it back, with your home folder.

LinDeck Go is a separate app that installs only this image and starts its desktop. See [](#lindeck-go).

### Choose a distribution {#setup-distribution}

The **Distributions** tab offers:

- **Debian 13**: the distribution LinDeck is tested with most.
- **Ubuntu 26.04 LTS**: Debian-based, with newer packages. Firefox comes from Mozilla's package repository; Ubuntu's own Firefox, Thunderbird and Chromium packages install Snaps, which run only in gVisor installations.
- **Fedora 45**: newer packages, installed with dnf.
- **Arch Linux ARM**: the newest packages, updated continuously, installed with pacman. LinDeck installs the base system, sets up pacman's keyring and adds the user account `user`; **Terminal** is a root shell, read by the Android screen reader. To add LinDeck's desktop (MATE), screen reader and apps, choose Arch Linux ARM in the **Distributions** tab, then **Install LinDeck's Desktop**. To use a desktop you install yourself instead, see [](#setup-own-desktop). The **Software** screen works without the desktop. Arch Linux ARM installations made by earlier versions of LinDeck keep their desktop.
- **Gentoo stage 3**: Gentoo's arm64 base system with systemd (about 250 MB to download). LinDeck installs it, checks Gentoo's release signature, and adds the user account `user`; it doesn't install a desktop, a screen reader or software. **Terminal** is a root shell, read by the Android screen reader, for following the Gentoo Handbook: set the profile, locale and time zone, then install software with emerge. To start a desktop you install with emerge, see [](#setup-own-desktop). The **Software** screen isn't available for Gentoo. See the Gentoo Handbook for ARM64 at <https://wiki.gentoo.org/wiki/Handbook:ARM64>.

- **NixOS 26.11**: NixOS's container image (about 280 MB to download), in gVisor mode only. LinDeck checks the image's signature (the linuxcontainers.org image key), starts NixOS's own init and systemd in the gVisor sandbox, and builds the system with LinDeck's NixOS module, which adds the user account `user` and the settings the sandbox needs. **Terminal** is a root shell. The system is described in `/etc/nixos/configuration.nix`: add programs to `environment.systemPackages` and run `nixos-rebuild switch`. **Install LinDeck's Desktop** adds MATE, Orca, Speech Dispatcher with eSpeak NG and Firefox to the system; **Set Up LinDeck's Session** adds only what LinDeck's session needs, for a desktop you add to the configuration yourself. The **Software** screen and console mode aren't available for NixOS. See [](#setup-nixos).

Each distribution is installed in its own folder, with its own desktop, LINDA build, home folder, session type, desktop choice and screen reader choice. Installing another distribution doesn't change the ones already installed, or the one used for sessions.

With more than one distribution installed, the **Session** tab shows **Distribution**, which lists the installed distributions. To switch, stop the session, choose the other distribution, and start a session. **Install LINDA**, **Build LINDA**, the **Software** screen, **Open Linux Files**, **Terminal** and **Root command** apply to the distribution chosen there.

Differences between distributions:

- LINDA runs on Python 3.13. Debian 13 has it, with wxPython and PyGObject. Ubuntu 26.04 and Arch Linux have Python 3.14 and Fedora 45 has 3.15, so there **Build LINDA** also installs Python 3.13 (Fedora's python3.13 package, otherwise a standalone Python 3.13 in `/opt/python`), builds PyGObject for it, and downloads LinDeck's wxPython for Python 3.13 (about 20 MB) from LinDeck's releases.

- KDE Plasma is available on Debian and Ubuntu only. Fedora 45 and Arch Linux have Plasma 6.8, which has no X11 session.
- x86_64 support isn't available on Arch Linux ARM and Gentoo, which have no box64 package, or in gVisor installations (including NixOS).
- Windows support is available on Debian and Ubuntu, in proot and hybrid installations.
- LinDeck builds Fenrir from its source into `/opt/fenrir`, with a change that lets it read LinDeck's keys without an X server, and with the Go toolchain its build script downloads (about 70 MB, deleted after the build). On Gentoo, install dev-vcs/git, dev-libs/libevdev, x11-libs/libX11, dev-libs/libvterm, media-libs/alsa-lib, x11-libs/libxkbcommon, x11-misc/xkeyboard-config and app-accessibility/speech-dispatcher with emerge first.
- **Build LINDA** isn't available on Gentoo. On NixOS it builds LINDA's own Nix package; see [](#screen-readers-build).
- Console mode isn't available on NixOS: nixpkgs has no package of the Fenrir screen reader.
- The Arch Linux ARM download is checked against the signature of the Arch Linux ARM Build System key.

### Choose a mode {#setup-mode}

Each distribution can be installed in three modes. Each installation has its own folder, home folder and settings, so the same distribution can be installed in all three.

- **proot**: everything runs under proot. The desktop and the screen reader respond fastest. There is no systemd, Docker, Flatpak, Snap or other program that needs Linux namespaces.
- **Hybrid**: the desktop, the screen reader and desktop apps run under proot, at proot's speed. Flatpak and Snap apps don't run in a hybrid installation. systemd and the system services (the D-Bus system bus, polkit, udisks, Docker) run in a gVisor sandbox. Desktop programs use the sandbox's system bus, so `systemctl` works in a terminal. Package installs (`sudo`, the **Software** screen, **Terminal** and **Root command**) run in the sandbox, so file owners are real and package scripts start their services.
- **gVisor**: everything runs in a gVisor sandbox with systemd, Linux namespaces and cgroups: Docker, `sudo`, bubblewrap and Snap work as on a computer. The screen reader responds more slowly: on a Galaxy Z Fold7, speech for a menu starts about 130 ms after Alt+F1, against 85 ms with proot.

| | proot | Hybrid | gVisor |
|---|---|---|---|
| Desktop and screen reader | fastest | fastest | slower |
| systemd and system services | no | yes | yes |
| Docker | no | yes | yes |
| Flatpak apps | no | no | yes |
| Snap packages (Ubuntu) | no | no | yes |
| x86_64 programs (box64) | yes | in the desktop | no |
| Windows programs (Wine) | yes | in the desktop | no |
| Game controllers | yes | in the desktop | no |
| GPU (Turnip) | yes | in the desktop | Wayland desktops |
| Steam | yes | yes | yes |

The sandbox runs while a session runs, and for tasks such as package installs. Stopping the session stops systemd and its services.

In a hybrid installation, a systemd service can run a program in the desktop session: in the unit, use `ExecStart=/run/lindeck/distro/desktop-run.py -- ` followed by the command. The program's output goes to the journal, and stopping the service ends it.

Flatpak apps run in a gVisor installation, in their own sandbox (bubblewrap). Android doesn't allow apps to make hard links, so Flatpak's installed files are copies of the files in its repository: Flatpak takes about twice the storage it takes on a computer. To keep the locale data small, set your languages before installing apps, for example `flatpak config --set languages en` (or `--user` for your own installation).

On Ubuntu in a gVisor installation, install Snap with `sudo apt install snapd squashfuse`: snaps are mounted with squashfuse. Programs in snaps are loaded into memory when they start, so they use more memory than on a computer.

Docker stores image layers with the `vfs` storage driver, which keeps a full copy of each layer, and containers use the phone's network (`docker run --network host`); the Docker settings are in `/etc/docker/daemon.json`.

### NixOS {#setup-nixos}

NixOS runs in gVisor mode only: its programs are in `/nix/store`, and its init makes `/etc`, the users and `/bin/sh` at each start, which proot can't run.

- `/etc/nixos/configuration.nix` is yours. It imports `/etc/nixos/lindeck.nix`, LinDeck's module, which LinDeck replaces when it sets up the system; `/etc/nixos/lindeck-local.nix` has the IDs of the user account, which are those of LinDeck's Android app, and what **Install LinDeck's Desktop** and **Set Up LinDeck's Session** turned on. Keep the import when you edit the configuration.
- Packages come from cache.nixos.org. Nix builds as root in its build sandbox. Old system generations and builds go each week (`nix.gc`).
- LinDeck's module turns off what doesn't work in the sandbox: networking set-up (the sandbox uses Android's network; the name servers are 1.1.1.1 and 8.8.8.8), udev, kernel variables (sysctl) and the firewall.
- The image's first start registers its store and unpacks nixpkgs; installing then builds the system with LinDeck's module. **Install LinDeck's Desktop** downloads about 1.5 GB; the system then takes about 5 GB.
- To start another desktop, add it to the configuration, run `nixos-rebuild switch`, then choose it under **Desktop** in the distribution's settings. See [](#setup-own-desktop).

### Use your own desktop on Arch Linux ARM, Gentoo or NixOS {#setup-own-desktop}

On Arch Linux ARM, Gentoo and NixOS, LinDeck can start a desktop you installed yourself.

1. In **Terminal**, install the desktop and the programs LinDeck's session needs: xkbcomp, xauth, xdpyinfo, setxkbmap, D-Bus, Python with Python Xlib, and Orca for speech. On Arch Linux ARM: `pacman -S xorg-xkbcomp xorg-xauth xorg-xdpyinfo xorg-setxkbmap dbus python python-xlib orca`. On Gentoo, the packages are `x11-apps/xkbcomp`, `x11-apps/xauth`, `x11-apps/xdpyinfo`, `x11-apps/setxkbmap`, `sys-apps/dbus`, `dev-python/python-xlib` and `app-accessibility/orca`. On NixOS, **Set Up LinDeck's Session** adds these to the system; add the desktop to `/etc/nixos/configuration.nix`, for example `services.xserver.desktopManager.xfce.enable = true;`, and Orca with `services.orca.enable = true;`.
2. In the **Distributions** tab, choose the distribution, then **Set Up LinDeck's Session**. On Arch Linux ARM and Gentoo it installs no packages: it sets up the user, sound and LinDeck's session scripts, and lists any programs that are missing. Install those, then choose the button again. On NixOS it adds LinDeck's session to the system and rebuilds it.
3. Start the session.

LinDeck starts MATE, Xfce, LXQt, i3, GNOME Flashback or KDE Plasma (X11), whichever is installed; **Desktop** in the distribution's settings lists the installed ones. For another desktop or window manager, make `/home/user/.xsession` an executable file that starts it, for example `exec openbox-session`, and choose **Your session (~/.xsession)**.

### Remove a distribution {#setup-remove-distribution}

Removing a distribution deletes its folder: the system, the desktop, the apps, LINDA and the home folder with your files. The files can't be recovered.

1. Stop the session.
2. In the **Distributions** tab, choose the distribution, or the entry that says it's partly installed.
3. Choose **Remove** followed by the distribution's name, then choose **Remove**.

The main screen shows the progress. To install the distribution again, choose **Install** in the same screen or in the **Distributions** tab.

### Export and import an installation {#setup-export}

An export is one file that holds an installation: the system, the desktop, the apps, LINDA, the home folder with your files, and the installation's session type, desktop and screen reader. Importing the file on another phone, or on the same one, restores the installation in the same mode (proot, hybrid or gVisor).

To export an installation:

1. Stop the session.
2. In the **Distributions** tab, choose the installation.
3. Choose **Export** followed by the installation's name, then choose a folder for the file, `lindeck-ID-DATE.tar.zst`.

The main screen shows the progress. The file is about a quarter of the installation's size. Copy it to the other phone over USB, on an SD card, with Quick Share or through cloud storage.

The file is not encrypted. It holds everything in the home folder, including saved passwords, browser profiles and SSH keys.

To import an installation:

1. Install LinDeck on the other phone. The welcome guide doesn't need to install a distribution first.
2. Stop the session.
3. In the **Distributions** tab, choose **Import Installation**, then choose the file.
4. LinDeck shows the installation, the date of the export and its size. To also use the other phone's LinDeck settings, check **Import LinDeck settings**: input profiles, key remapping, keyboard layout, display size, Desktop View touch mode, clipboard sync, Terminal output reading, and the default session type, desktop and screen reader.
5. Choose **Import**.

When the installation is already installed, the import replaces it, with its apps and home folder. The installed files are deleted only once the whole file is extracted, so a damaged or incomplete file leaves the installation as it was. The import needs free storage for the whole installation, in addition to the installation it replaces; when there isn't enough, remove the installation first.

Not in an export: the files in `/tmp`, and the settings that belong to the phone: keyboard capture, game controllers, the audio input device and update settings. Turn on LinDeck Keyboard and allow LinDeck to run in the background on each phone.

NixOS: NixOS has LinDeck's user and group IDs in its configuration, and they differ between phones. After importing NixOS on another phone, choose **Set Up LinDeck's Session** in its screen to rebuild the system with this phone's IDs.

### Turn on LinDeck Keyboard {#setup-keyboard-service}

LinDeck Keyboard is an accessibility service. It receives the keys of hardware keyboards before Android does, so keys such as Alt+Tab and the Windows key reach Linux instead of Android.

1. In the **Input** tab, choose **Accessibility Settings**.
2. Choose **LinDeck Keyboard**. On some phones, it is in a subsection such as **Installed apps** or **Downloaded apps**.
3. Turn on the switch, then confirm.

LinDeck Keyboard doesn't read the screen and doesn't replace your screen reader. It takes keys only while a Linux session runs and keyboard capture is on. See [](#keyboard-capture).

Note: On Android 13 and later, Android can block accessibility services that were installed from a browser or file manager. If LinDeck Keyboard can't be turned on, open the app info for LinDeck in the Android settings, open the **More** menu, and choose **Allow restricted settings**.

### Allow LinDeck to run in the background {#setup-battery}

Android can slow down or stop apps that run in the background. To keep the Linux session running while you use other apps or the screen is off, choose **Battery Optimization Exemption** in the **App** tab, then allow it.

On Samsung phones, also open the app info for LinDeck, choose **Battery**, and choose **Unrestricted**.

### Turn off the child process limit {#setup-child-processes}

Android 12 and later end apps that run more than 32 child processes. A Linux desktop, its apps and the screen reader run more than that, and Android then stops parts of the session, such as the sound server.

On Android 14 and later, the setting is in Developer options:

1. Turn on Developer options: open **Settings** > **About phone**, and choose **Build number** seven times. On Samsung phones, **Build number** is in **Settings** > **About phone** > **Software information**. On Xiaomi phones, choose **OS version** or **MIUI version** instead.
2. Open Developer options. On most phones it's in **Settings** > **System** > **Developer options**. On Samsung phones it's at the end of **Settings**, and on Xiaomi phones in **Settings** > **Additional settings**.
3. Turn on **Disable child process restrictions**.

To find the setting, you can also search for "child process" in Settings.

Some phone makers remove the setting, and Android 12 and 13 don't have it. Then turn off the limit with adb commands, from a computer or from LinDeck. See [](#setup-child-processes-adb).

On the welcome guide's child process page, LinDeck shows whether the limit is on.

#### Turn off the limit with adb {#setup-child-processes-adb}

On Android 12L, 13 and later, run:

```
adb shell settings put global settings_enable_monitor_phantom_procs false
```

On Android 12, run:

```
adb shell device_config set_sync_disabled_for_tests persistent
adb shell device_config put activity_manager max_phantom_processes 2147483647
```

The setting stays off after a restart. To run the commands from a computer, connect the phone with USB debugging or Wireless debugging, both in Developer options.

To run them without a computer, use adb in LinDeck's Linux, connected to the phone's Wireless debugging:

1. Connect the phone to Wi-Fi. In Developer options, turn on **Wireless debugging**.
2. In the LinDeck **Linux** tab, in **Root command**, enter the command for your distribution, and choose **Run as Root**: `apt-get install -y adb` on Debian and Ubuntu, `dnf -y install android-tools` on Fedora, or `pacman -S --noconfirm android-tools` on Arch Linux ARM.
3. In Developer options, choose **Wireless debugging** > **Pair device with pairing code**. Note the pairing code, and the IP address and port. Keep the pairing dialog open: use split screen or a pop-up window to go to LinDeck, since leaving the dialog cancels pairing.
4. In **Root command**, enter `adb pair ADDRESS CODE`, with the IP address and port as shown, such as `adb pair 192.168.1.20:37099 482913`, and choose **Run as Root**. The **Log** tab shows "Successfully paired".
5. On the **Wireless debugging** screen, note the address under **IP address & Port**. It has a different port from the pairing dialog.
6. In **Root command**, enter `adb connect ADDRESS && ` followed by the commands for your Android version from the start of this section, joined with ` && `, and choose **Run as Root**. For Android 13, for example: `adb connect 192.168.1.20:41235 && adb shell settings put global settings_enable_monitor_phantom_procs false`.
7. Turn off **Wireless debugging**.

### Use LinDeck with SandFly {#setup-sandfly}

SandFly and LinDeck Keyboard both receive the keys of hardware keyboards. While a session runs and keyboard capture is on, LinDeck takes every key from SandFly through SandFly's keyboard input API, also while another app is in front unless **Keyboard Capture in Other Apps** is off. SandFly then runs none of its commands on keys for Linux. SandFly says "Keyboard input to LinDeck" when capture starts and "SandFly keyboard input on" when it stops.

- This needs a SandFly version with **Keyboard shortcuts** > **Keyboard input to apps**. LinDeck must be checked there.
- **Turn SandFly keyboard input on or off** in SandFly takes the keys back from LinDeck. Pressed again, it gives them back.
- While the phone is locked, LinDeck takes keys from SandFly only while LinDeck is in front.
- The LinDeck script for SandFly, `lindeck-pass-keys.lua`, is no longer needed. Delete it in SandFly settings under **Scripts**.

## LinDeck Go {#lindeck-go}

LinDeck Go is a separate app for a desktop that works without setup. It has one screen: it installs the Arch Linux ARM image with MATE and LINDA, and starts its desktop with keyboard capture on. LinDeck Go and LinDeck are separate apps with separate files; both can be installed. Download `lindeck-go.apk` from the [LinDeck Go release](https://github.com/aaron-gh/LinDeck/releases/tag/go-stable). LinDeck Go has its own user guide, in the app and in [docs/go-user-guide](https://github.com/aaron-gh/LinDeck/blob/master/docs/go-user-guide/user-guide.md).

### LinDeck Classic {#lindeck-go-shortcuts}

The Arch Linux ARM image's desktop is LinDeck Classic (`lindeck-wm`): a window manager and shell that work as Windows XP and Windows 7 do, with title bars, a Start menu, a taskbar with the notification area's icons, a lock screen (Windows+L) and Ctrl+Alt+Delete's security dialog, the desktop's icons, Alt+Tab's window list, Explorer (a file manager as Windows XP's) and Task Manager, and Windows' keys. LINDA reads them as NVDA reads Windows. LinDeck Go's user guide lists the keys: [LinDeck Go User Guide](https://github.com/aaron-gh/LinDeck/blob/master/docs/go-user-guide/user-guide.md#desktop).

Installations from the image choose LinDeck Classic unless another desktop is chosen for them in **Distribution**. Installations from earlier images get it at the next session start (`image-settings.sh`), with the home folder unchanged. Debian, Ubuntu and Fedora installations can choose **LinDeck Classic** as their desktop; LinDeck installs its packages (`desktops.sh install lindeck`). The image has no MATE: LinDeck Classic's own Explorer (with Compressed Folders), Notepad, Calculator, Command Prompt, Picture Viewer, Task Manager and Control Panel replace MATE's programs, and installations from earlier images have MATE's packages removed at the next session start (`image-settings.sh`), the home folder unchanged.

## Sessions {#sessions}

A session is a running Linux system: the X server, the desktop or console, the screen reader, sound and the apps you open.

### Start, stop and restart a session {#sessions-start}

- To start a session, choose **Start Session** in the **Session** tab. The desktop and the screen reader start in about 30 seconds.
- To stop a session, choose **Stop Session**, in the **Session** tab or in the LinDeck notification. Every Linux program ends.
- To restart a session, choose **Restart Session**. LinDeck stops every Linux program, clears the temporary files in `/tmp` as a computer does when it restarts, and starts the session again.

Your files and settings in Linux stay between sessions: the home folder, the desktop and screen reader settings, and the apps you installed.

### Choose a session type {#sessions-type}

In the **Distributions** tab, choose the distribution, and under **Session type**, choose:

- **Desktop**: a graphical desktop with LINDA, Orca or Cthulhu. See [](#sessions-desktop).
- **Console**: a shell with the Fenrir console screen reader. See [](#console).

The session type takes effect the next time a session starts.

### Choose a desktop {#sessions-desktop}

In the **Distributions** tab, choose the distribution, and under **Desktop**, choose one of these desktops. On Debian, Ubuntu and Fedora, LinDeck installs a desktop the first time you start a session with it. On Arch Linux ARM, Gentoo and NixOS, the list shows the desktops that are installed; install others with pacman, emerge or the NixOS configuration. See [](#setup-own-desktop).

- **MATE**: a traditional desktop with a menu bar and panels. LINDA is developed on MATE.
- **Xfce**: a light desktop similar to MATE.
- **LXQt**: a light desktop built with Qt.
- **i3**: a tiling window manager controlled from the keyboard.
- **GNOME Flashback**: the GNOME panels and apps with the Metacity window manager.
- **KDE Plasma (X11 session)**: the Plasma desktop. It needs more storage and memory than the others. Debian and Ubuntu only.
- **Sway**: a tiling Wayland desktop, controlled from the keyboard like i3, with its configuration in `~/.config/sway/config`.
- **KDE Plasma (Wayland session)**: Plasma on Wayland, on every distribution LinDeck installs; Fedora 45 and Arch Linux ARM have only this Plasma.
- **GNOME Shell**: the standard GNOME desktop: GNOME 48 on Debian 13, and the GNOME of Ubuntu 26.04, Fedora 45 and Arch Linux ARM.

The Wayland desktops (Sway, KDE Plasma (Wayland session) and GNOME Shell) run as the display server, as on a PC, in proot, hybrid and gVisor installations: LinDeck gives them a display, a keyboard and a pointer of their own (`/dev/dri/card0` and `/dev/input`), and Desktop View shows the display. With GPU support they and their programs draw on the GPU, in every mode (see [](#gpu)); without it, with the processor. X11 programs run in them through Xwayland. The other desktops run on LinDeck's X server in every mode.

Keys reach the screen reader on the Wayland desktops:

- **LINDA**: LinDeck starts LINDA's key helper, linda-keyd, with the session. LINDA takes the keyboard through it, keeps its own commands and passes the other keys on to the desktop, as on a computer.
- **Orca**: on GNOME Shell, GNOME passes keys to Orca.

The clipboard is shared with Android as on the other desktops.

In proot installations, the session of GNOME Shell and KDE Plasma has a D-Bus system bus of its own, without system services such as NetworkManager or UPower, so the network, power and user settings in their panels and settings don't work. In hybrid and gVisor installations, LinDeck's own logind takes the place of systemd-logind in the sandbox, for every desktop. In hybrid installations, GNOME Shell and KWin themselves use a bus of their own too, since the sandbox's can't pass them their devices: GNOME Shell's panel has no network or power settings there, while the programs they start, KDE Plasma's panel among them, use the sandbox's.

### Remove a desktop {#sessions-remove-desktop}

On Debian, Ubuntu and Fedora:

1. In the **Distributions** tab, choose the distribution, then choose **Remove a Desktop**. The list shows the desktops that are installed, except the one chosen under **Desktop**.
2. Choose a desktop, then choose **Remove**.

LinDeck removes the packages that installing the desktop added, except those another installed package depends on and those desktop setup, LINDA or another installed desktop also installs. Packages installed before the desktop stay. For a desktop installed before LinDeck 0.3.3, LinDeck has no list of the packages its install added: it removes only the desktop's own packages, not their dependencies.

## Screen readers {#screen-readers}

In the **Distributions** tab, choose the distribution, and under **Screen reader in session**, choose:

- **LINDA**: NVDA for Linux. Its commands, settings and add-ons are those of NVDA. Until LINDA is installed, Orca starts instead.
- **Orca**: the GNOME screen reader.
- **Cthulhu**: Stormux's desktop screen reader, written in Go. LinDeck builds it from its source into `/opt/cthulhu` when a session starts with Cthulhu chosen and it isn't installed (not on Gentoo and NixOS). Until it is installed, Orca starts instead. Cthulhu+Space opens its preferences; `cthulhu -l` in a terminal selects the laptop layout (Caps Lock as the Cthulhu key).
- **None**: no screen reader in Linux.

The screen reader speaks through Linux, with eSpeak NG. Your Android screen reader keeps reading Android.

### Install LINDA {#screen-readers-install}

On Debian 13, Ubuntu 26.04 and Fedora 45, LinDeck downloads LINDA built for the distribution.

1. Install Linux and the desktop first. See [](#setup-install).
2. In the **Linux** tab, choose **Install LINDA**.

It downloads 60 to 120 MB, installs the distribution packages LINDA needs, and takes a few minutes. When it ends, start or restart a session. To update LINDA, choose **Install LINDA** again: LinDeck's LINDA builds are updated each week when LINDA changes.

If the distribution's packages are older than the ones LINDA was built with, **Install LINDA** says so: update the packages (**Update All Packages** on the **Software** screen) and try again, or build LINDA.

### Build LINDA {#screen-readers-build}

**Build LINDA** builds LINDA from its source on the phone, with the newest LINDA source. On Arch Linux ARM and NixOS, it is the way to get LINDA. It isn't available on Gentoo. On the Arch Linux ARM image, LINDA is part of the system and is updated with it (see [](#setup-image-update)): **Install LINDA**, **Build LINDA** and **Remove LINDA Build Files** aren't shown.

On NixOS, **Build LINDA** builds LINDA's own Nix package (the flake at github:getlinda/linda, at its newest commit) into the Nix profile `/nix/var/nix/profiles/linda`. It downloads about 1.7 GB from cache.nixos.org, builds LINDA's engine and Python code, and takes about two hours on a Galaxy Z Fold7. LINDA's package doesn't run its tests here: the tests of its key capture helper need a socket feature the gVisor sandbox doesn't have, and LinDeck doesn't use that helper on NixOS.

1. Install Linux and the desktop first. See [](#setup-install).
2. In the **Linux** tab, choose **Build LINDA**.

The build downloads LINDA, the Rust compiler and the build packages, and takes about an hour and a half on a phone such as the Zinwa Q25. When it ends, start or restart a session.

If LINDA's setting **Start after I sign in** is on, LINDA starts with the desktop. LinDeck starts it either way.

### Remove LINDA's build files {#screen-readers-clean}

After **Build LINDA**, LINDA's source, the Rust compiler and the build packages are no longer needed. They take about 2.6 GB. On NixOS, **Remove LINDA Build Files** runs `nix-collect-garbage`, which deletes the store paths no profile uses, such as the compilers and sources of the build.

1. In the **Linux** tab, choose **Remove LINDA Build Files**.
2. Choose **Remove**.

LINDA keeps working. **Build LINDA** downloads the build files again when you need a new build.

## Keyboard {#keyboard}

### Keyboard capture {#keyboard-capture}

While a session runs and keyboard capture is on, every key of a hardware keyboard goes to Linux, except the phone keys: Back, Home, Call, App Switch, power and volume. A binding or a remap can use the phone keys of a keyboard phone such as the Zinwa Q25. See [](#keyboard-phone-keys). While capture is off, keys go to Android.

To switch keyboard capture, press the keyboard capture shortcut, or hold Back. The default shortcut is Meta+Grave: the Windows key with the key left of 1. LinDeck plays a rising tone and your Android screen reader says "Keyboard: Linux" when capture turns on, and plays a falling tone and says "Keyboard: Android" when it turns off. The **Keyboard Capture** switch in the **Session** tab does the same. While no session is running, the shortcut and Back go to Android.

To change the shortcut, open the **Welcome Guide** in the **App** tab, go to the **Keyboard Capture Shortcut** page, choose **Record Shortcut** and press the new shortcut. **Restore Default Shortcut** sets Meta+Grave again. The capture shortcut is also a global binding under **Keyboard and Gesture Profiles**. LinDeck 0.1.0 used Meta+Escape. Keyboard settings made with it keep Meta+Escape and also get Meta+Grave.

Keyboard capture also applies while another app is in front. To limit it to LinDeck, turn off **Keyboard Capture in Other Apps** in the **Input** tab. Keys then go to Linux only while LinDeck is in front.

The keys of an on-screen keyboard always go to Android. To type into Linux with the on-screen keyboard or with dictation, use **Type Text**. See [](#keyboard-type-text).

### Keyboard modes {#keyboard-modes}

In the **Input** tab, go to **Keyboard and Gesture Profiles** > **Keyboard mode**, and choose:

- **Direct**: every key goes to Linux as you press it. Choose this for a full keyboard.
- **Profile**: the active keyboard profile adds commands to keys. Choose this for a phone keyboard without Ctrl, Escape, Tab or number keys, or to run commands with single keys.

Press Meta+Home to switch between the two modes.

### Keyboard profiles {#keyboard-profiles}

A keyboard profile gives keys an action when they are pressed, held or pressed twice, alone or with other keys. Keys without an action in the profile type as usual.

LinDeck has these profiles:

- **Keyboard Phone**: for phone keyboards such as the Zinwa Q25's, for typing, moving and shortcuts without changing profile. Letters, Space, Enter and Backspace type at once; holding a letter types its capital.
  - Left Alt types the numbers and symbols printed on the keys: hold it with a key, or press it once for the next key, twice to lock it, and three times to unlock it. With a key that has no symbol, such as Space, Enter, Call or the trackpad's arrows, it is Alt: hold Left Alt and press Call repeatedly to switch windows with Alt+Tab.
  - Sym (Right Alt) is Insert, the LINDA key, and Right Shift is Ctrl. Pressed alone, they apply to the next key; held, to every key pressed until they are released. Right Shift pressed twice applies Alt to the next key.
  - Call is Tab, and Shift+Call is Shift+Tab. Back is Escape. App Switch is the Menu key.
  - Space held with a key: I, K, J and L are the arrow keys, U and O are Home and End, Y and H are Page Up and Page Down, Backspace is Delete, the keys with the digits 1 to 9 (W, E, R, S, D, F, Z, X, C) and the 0 key are F1 to F10, and T and G are F11 and F12. A key pressed and released while Space is held, or both held for the hold time, gives its key. Released after Space, as when rolling from Space to the next letter, or followed by a third key, it types after the space.
  - The trackpad's arrow keys move once per swipe: further presses less than 0.15 seconds after the last, in any direction, such as the second direction of a diagonal swipe, are dropped.
- **Fenrir (console)**: the console review keys on letters. See [](#console).
- **Full Keyboard**: no actions; every key types.

To switch to the next keyboard profile, hold App Switch, or press Meta+Page Down. Meta+Page Up switches to the previous profile. Your Android screen reader says the name of the profile.

#### Change a profile {#keyboard-profiles-edit}

1. In the **Input** tab, go to **Keyboard and Gesture Profiles**, and choose a profile.
2. Choose **Add Binding**, then press the key. To bind a combination, hold the other keys while you press it.
3. Choose **Press**, **Hold** or **Double press**.
4. Choose an action, such as **Send keys**, **Type text**, **Modifier key** or **Switch to profile**. A key with **Modifier key**, pressed alone, applies the modifier to the next key; held, it applies the modifier to every key pressed until it is released.

To change or remove a binding, choose it in the list. **Hold time** and **Double press time** under **Timing** set how long a hold and a double press take.

**Global Bindings** work in both keyboard modes. While capture is off, only the bindings that switch keyboard capture work; every other key goes to Android.

#### Phone keys {#keyboard-phone-keys}

The Back, Home, App Switch and Call keys of a keyboard phone, such as the Zinwa Q25, can be bound like other keys: pressed, held, pressed twice, or held while another key is pressed. The bindings apply while keyboard capture is on. While it is off, the keys do their Android actions, such as going home or opening Recent Apps, except for a binding that switches capture.

- With a binding for **Press**, the key runs the action instead of its Android action.
- With a binding for **Hold** or **Double press** only, a short press still runs the Android action: Back, Home, Recent Apps, or the phone app for Call.
- To bind a combination, choose **Add Binding**, hold the phone key, and press the other key, such as Home+J. While the phone key is held, other keys with a binding for the combination run it, and the phone key does nothing of its own. Released without another key, it runs its own binding or its Android action. A key without a binding for the combination ends the wait: the phone key acts first, then the key types.
- A combination in **Global Bindings** that switches keyboard capture, with Back, Home, App Switch or Call held, also works while capture is off.

Any key can be held for a combination in the same way. A key held for a combination waits until it is released, or until another key is pressed, before it types.

#### Key remapping {#keyboard-remap}

A remap changes which key a key sends, such as Right Alt sending Insert, the LINDA key. Go to **Keyboard and Gesture Profiles** > **Key Remapping**, choose **Add Remap**, press the key, and choose the key it sends. Remaps apply in direct mode and to keys that the active profile doesn't bind. A remapped phone key, such as App Switch sending Insert, goes to Linux while capture is on.

### Type text with Android {#keyboard-type-text}

**Type Text** opens a text field that uses the Android keyboard layout, the on-screen keyboard and dictation. What you type there goes to Linux.

1. Choose **Type Text** in the **Session** tab, or swipe up with three fingers on the gesture pad.
2. Type or dictate the text.
3. Press Enter, or choose **Send**. **Send and Press Enter** also presses Enter in Linux. Shift+Enter starts a new line in the field.

## Braille displays {#braille}

With SandFly, Linux uses the braille display that SandFly is connected to, through Bluetooth or USB. While keyboard capture is active, the display is Linux's: BRLTTY in Linux runs the display's own driver and key tables, as on a Linux computer, and Orca and LINDA use their own braille key bindings. While capture is off, the display is SandFly's.

To set it up:

1. In the **Linux** tab, choose **Software**, then choose **Install Braille Display Support**. It builds BRLTTY, at the release of the distribution's BrlAPI library, with support for HID braille displays, which the distributions' brltty packages lack, and takes a few minutes.
2. Restart the session.
3. Turn keyboard capture on. The first time, SandFly shows a notification that asks whether LinDeck may use the braille display. Open it and choose **Allow**.
4. In Orca, turn braille on in **Preferences** > **Braille**.

- This needs a SandFly version with **Braille display** > **Apps that use the braille display**.
- While the phone is locked, SandFly has the display.

## Security keys {#security-keys}

While a session runs, USB security keys (FIDO2 and U2F keys such as YubiKey, Google Titan, SoloKeys and Nitrokey) work in Linux for two-step sign-in and passkeys: in Firefox, Chromium and other browsers, and in programs that use libfido2, such as `ssh` with `-sk` keys and `fido2-token`. They work in proot, hybrid, gVisor and NixOS installations, and in Flatpak apps and snaps in gVisor installations.

Connect the key to the phone's USB port, through an adapter if it has a USB-A plug.

- For keys from Yubico, Google, Feitian, SoloKeys, Nitrokey and other makers LinDeck knows, Android asks whether to open LinDeck for the key. Allow it. If you also choose to always open LinDeck for the key, Android doesn't ask again.
- For other keys, connect the key while a session runs. Android asks whether LinDeck may access the key. Allow it. Android asks each time the key is connected.

To sign in, touch the key when the site or program asks. While a session runs, Android apps can't use the key; Android has it again when the session stops or the key is disconnected.

- In Linux, the first key is `/dev/hidraw64`, the next `/dev/hidraw65`.
- In gVisor installations, LinDeck sets a Flatpak override for every app (`flatpak override --system --show` lists it), so that Flatpak apps get the keys.
- NFC and Bluetooth security keys, and a phone as a passkey (sign-in with a QR code), don't work in Linux.

## Game controllers {#game-controllers}

While a session runs and keyboard capture is on, game controllers connected to the phone (Bluetooth or USB) are Xbox 360 controllers in Linux: SDL games, Wine (XInput and DirectInput) and other programs see them in `/dev/input`. The first controller is `/dev/input/event64`, the next `/dev/input/event65`.

- The buttons, the d-pad, both sticks and both triggers work. Controllers whose triggers are buttons press the trigger all the way.
- On Android 14 and later, sticks and triggers reach Linux while any app is in front. On Android 12 and 13, they reach Linux only while Desktop View is in front; buttons reach Linux in every app.
- While keyboard capture is off, or with **Game Controllers to Linux** off in the **Input** tab, controllers go to Android.
- Programs that use udev to find controllers don't find these; SDL looks in `/dev/input`, which LinDeck sets with `SDL_JOYSTICK_DISABLE_UDEV=1` in the session.
- Rumble and the controller's lights don't work.

## Gestures {#gestures}

The Gesture Pad turns touch gestures into keys and commands for Linux. It covers the whole screen, and touches reach it while TalkBack or SandFly is on.

To open the Gesture Pad, choose **Open Gesture Pad** in the **Session** tab. To close it, swipe down with three fingers, or press Back.

LinDeck has these gesture profiles:

- **Navigation**: swipe right and left for Tab and Shift+Tab, swipe down and up for the arrow keys, double-tap for Enter, triple-tap for Space, and tap with two fingers to stop speech.
- **Web**: browse mode letters. Swipe down and up for the next and previous heading, swipe right and left for the next and previous link, and swipe down and up with two fingers for form fields. Other swipes move by landmark, table, list, button, edit field and graphic.
- **Review Cursor**: the LINDA review keys of the numeric keypad.

In every gesture profile, swipe right and left with three fingers for the next and previous profile, swipe up with three fingers for **Type Text**, and tap with three fingers to hear the profile name. To change a gesture profile, go to **Keyboard and Gesture Profiles** in the **Input** tab and choose it.

## Desktop View {#desktop-view}

Desktop View shows the Linux desktop on the phone's screen, for sighted help or for people who use the screen. Linux runs the same whether Desktop View is open or not.

To open it, choose **Desktop View** in the **Session** tab. **Desktop View Touch**, below it, switches between:

- **View only**: touches go to your Android screen reader.
- **Touchpad**: drag to move the pointer. Tap to click, tap with two fingers to right-click, and drag with two fingers to scroll. To drag, touch and hold, then move.
- **Direct pointing**: tap to click where you touch. Drag to drag, touch and hold to right-click, and drag with two fingers to scroll.

A Bluetooth or USB mouse works over the picture: move the pointer, click with any button and scroll with the wheel.

Linux apps receive touch as a mouse. Gestures for touch screens, such as pinch to zoom, aren't available.

The desktop has the size of the **Screen size** setting, 1920×1080 by default, whatever the size of the phone's screen; Desktop View scales it to fit. To leave Desktop View, use Android's Back gesture or button.

LinDeck's X server is Termux:X11's, built into LinDeck. It draws the desktop into Desktop View and lets programs use the GPU (see [](#gpu)). It serves gVisor installations too, where programs draw with the processor. The Wayland desktops have no X server: Desktop View shows their display and has a **Touch** button at the top (see [](#sessions-desktop)).

## Files and clipboard {#files}

### Linux files in Android {#files-android}

The home folder of each installed distribution, `/home/user`, is a document provider named **LinDeck** in Android. Android's Files app and the file pickers of other apps list it, so files can be copied, moved, opened, renamed and deleted from Android, with or without a session.

To open it, choose **Open Linux Files** in the **Linux** tab. It opens the chosen distribution's home folder in Android's Files app. To attach a Linux file in another app, or save a file to Linux, choose **LinDeck** in that app's file picker.

File managers that don't use Android's document providers don't list LinDeck.

### Device storage in Linux {#files-storage}

With All files access, Linux programs use the phone's storage:

- `/sdcard`: shared storage, the folder Android's Files app calls internal storage (Download, Documents, DCIM and the others).
- `/storage/emulated/0`: the same folder, at its Android path.
- `/storage/XXXX-XXXX`: each SD card or USB drive, while it is mounted.

To turn it on, choose **Device Storage Access** in the **Linux** tab and turn on **Allow access to manage all files** for LinDeck. The change applies at the next session start. Desktop file managers and file dialogs show **Device storage** as a bookmark.

Android's storage doesn't keep Linux file permissions or symbolic links. Keep programs and their settings in the home folder.

### Clipboard {#files-clipboard}

**Clipboard Sync**, in the **Settings** tab, copies text between the Android clipboard and the Linux clipboard. It's on by default, and works in desktop sessions, not in console mode.

- Text copied in Linux (Ctrl+C, **Copy** in a menu) goes to the Android clipboard at once.
- Text copied in Android goes to the Linux clipboard when keyboard capture turns on, and when a LinDeck screen opens. Android lets apps read the clipboard only while one of their windows is in front, so when keyboard capture turns on with another app in front, LinDeck opens an empty window for a moment to read it.

Selected text in Linux (the primary selection, pasted with the middle mouse button) isn't copied. Text that an Android app marks as sensitive, such as a password from a password manager, stays in Android. Images and files aren't copied.

## Software {#software}

Each distribution has thousands of apps. To install and remove them, choose **Software** in the **Linux** tab. It uses the package manager of the chosen distribution: apt on Debian and Ubuntu, dnf on Fedora, pacman on Arch Linux ARM. On Gentoo, install software with emerge in **Terminal**. On NixOS, add it to `environment.systemPackages` in `/etc/nixos/configuration.nix` and run `nixos-rebuild switch` in **Terminal**.

- To find an app, type a word in the search field and choose **Search**. With no search, the list shows suggested apps such as Firefox, Thunderbird and LibreOffice.
- To install or remove an app, choose it in the list. The **Install** and **Remove** actions of your screen reader, and double tap and hold, do the same.
- **Installed Applications** lists the apps with a menu entry. Choose one to open it in the running session. To remove one, use the **Remove** action of your screen reader, or double tap and hold: LinDeck finds the app's package and asks before removing it.
- **Install .deb File** (Debian and Ubuntu), **Install .rpm File** (Fedora) or **Install .pkg.tar.zst File** (Arch Linux ARM) installs a package file from the phone's storage.
- **Install AppImage** installs an AppImage for 64-bit ARM or x86_64. An x86_64 AppImage installs x86_64 support first if it isn't installed.
- **Install x86_64 Support** installs box64, and on Debian and Ubuntu adds amd64 packages to apt. The button is hidden once box64 is installed, on Arch Linux ARM, and in gVisor installations.
- **Install Windows Support** installs Wine for Windows programs. See [](#windows).
- **Install Audiogame Manager** installs Audiogame Manager, which installs and starts Windows audio games, and Windows support first if it isn't installed. See [](#audiogame-manager).
- **Install GPU Support** installs the Vulkan driver for the phone's GPU. See [](#gpu).
- **Update All Packages** updates the distribution and every app.
- **Search the AUR** (Arch Linux ARM) adds the Arch User Repository's packages to search results, under **AUR Results**. See [](#software-aur).

On Debian, Ubuntu and Fedora, an install or update that leaves LibreOffice without its GTK 3 plugin also installs `libreoffice-gtk3`: without it, screen readers read only LibreOffice's window titles. A LibreOffice installed with `sudo apt install` or `sudo dnf install` in a terminal needs `libreoffice-gtk3` installed the same way.

Installs and removals show at the top of the **Software** screen with a progress bar. While a package installs or is removed, the list shows it as "installing" or "removing". See [](#getting-started-tasks).

You can also install apps in a terminal: `sudo apt install`, `sudo dnf install` or `sudo pacman -S` followed by the package name. `sudo` doesn't ask for a password.

### The AUR {#software-aur}

The Arch User Repository (AUR) has build scripts for programs that Arch Linux's repositories don't have. They are written and uploaded by users, and the Arch Linux team doesn't vet them: anything from the AUR is installed at your own risk.

1. In the **Software** screen of an Arch Linux ARM installation, turn on **Search the AUR**. A warning opens; choose **Search the AUR** to turn it on.
2. Search. AUR packages are listed under **AUR Results**, after the repositories' packages, with "(AUR)" after their names.
3. Choose a package, then **Install from the AUR**.

LinDeck builds AUR packages on the phone with yay, as the Linux user, and installs them with `sudo`. The first AUR install also installs yay and the build tools (base-devel and git), unless they are installed, as in the Arch Linux ARM image. Building takes longer than installing from the repositories, and packages with no build for 64-bit ARM fail to build. **Remove** removes an AUR package as it does other packages. In a terminal, `yay -S` followed by the package name does the same.

### x86_64 programs {#x86-64}

With x86_64 support installed, programs for 64-bit x86 computers run through box64, which translates x86_64 code to ARM. They start like other programs: from a terminal, a menu entry or a script.

- On Debian and Ubuntu, `sudo apt install <package>:amd64` installs a package for x86_64, usually a library a program needs. Fedora has no x86_64 packages for ARM computers; x86_64 programs there need to bring their libraries, as AppImages do.
- x86_64 programs run slower than ARM programs. Large programs, such as Electron apps, can be slow or fail.
- Programs for 32-bit x86 don't run.
- With x86_64 support, `apt update` also downloads the amd64 package lists, about 10 MB.

Flatpak apps, and Snap packages on Ubuntu, run only in gVisor installations (see [](#setup-mode)).

### Windows programs {#windows}

**Install Windows Support** in the **Software** screen installs Wine from the Hangover project, built for 64-bit ARM: Wine itself runs without translation, and only the Windows program's code is translated, by FEX. It also installs the libraries Wine recommends and those Audiogame Manager's dependency lists name for Wine (GStreamer for games' music and video, MP3, OpenAL), Wine Mono for .NET programs, and winetricks. It's available on Debian 13 and Ubuntu 26.04, in proot and hybrid installations, and takes about 1.2 GB.

- To start a Windows program, run `wine program.exe` in a terminal, or open the `.exe` file in the file manager. Installers run the same way.
- The first Windows program creates the Wine folder `~/.wine` (drive C:), which takes about 30 seconds.
- To run a 32-bit program with box64 instead of FEX, start it with `HODLL=wowbox64.dll wine program.exe`.
- Windows programs that speak through NVDA (many audio games, with their `nvdaControllerClient.dll`) speak through Speech Dispatcher: Wine loads LinDeck's version of the library in place of the program's own. Restart the session after **Install Windows Support** for this.
- Windows programs that use SAPI, the Windows text-to-speech, need a SAPI voice in Wine. Audiogame Manager installs one.
- winetricks' Visual C++ runtimes (`vcrun2019` and the like) replace DLLs that Wine's own programs need; LinDeck's `winetricks` puts Wine's copies back afterwards (`lindeck-wine-fix`). After installing a runtime some other way, run `lindeck-wine-fix` (with `WINEPREFIX` for a folder other than `~/.wine`).
- Game controllers work in Windows programs as Xbox 360 controllers (XInput). See [](#game-controllers).
- Without GPU support, Windows programs draw with the processor, and 3D games run slowly or not at all. See [](#gpu).

### Audiogame Manager {#audiogame-manager}

Audiogame Manager, from the Stormux project, installs and starts Windows audio games in Wine. **Install Audiogame Manager** in the **Software** screen downloads it into `/opt/audiogame-manager` and adds it to the applications menu, after Windows support.

- Open **Audiogame Manager** from the applications menu, or run `audiogame-manager` in a terminal. It shows its menus in yad windows.
- The first time, it creates its own Wine folder, `~/.local/wine64`, with the Windows text-to-speech and a voice. This takes several minutes.
- It also installs the programs Audiogame Manager uses: xdotool and xclip for installers, w3m for game documentation, translate-shell for translations, qjoypad for playing keyboard games with a controller, and ocrdesktop, which reads a window's text with OCR when a screen reader can't.
- Audiogame Manager is under the Common Public Attribution License. LinDeck downloads it from its Git repository; choosing **Install Audiogame Manager** again updates it.


### GPU {#gpu}

On phones with a Snapdragon processor (an Adreno GPU), **Install GPU Support** in the **Software** screen installs Turnip, Mesa's Vulkan driver for Adreno GPUs, built with support for Android's GPU driver. It downloads about 3 MB from LinDeck's releases. It's available on Debian, Ubuntu, Fedora and Arch Linux ARM, in proot, hybrid and gVisor installations. Restart the session after the install.

- Vulkan programs use the GPU. `vulkaninfo --summary` shows it, such as "Adreno (TM) 830".
- In Wine, DXVK runs Direct3D 8, 9, 10 and 11 on the GPU. Turn it on for a Wine folder with `lindeck-dxvk` in a terminal: for `~/.wine`, or for another folder with `WINEPREFIX=~/.local/wine64 lindeck-dxvk`. `lindeck-dxvk off` turns it off.
- OpenGL programs use the GPU through Zink, Mesa's OpenGL on Vulkan: `glxinfo -B` shows "zink Vulkan 1.4(Adreno ...)". To run a program with the processor instead, start it with `MESA_LOADER_DRIVER_OVERRIDE=llvmpipe`.
- The Wayland desktops (see [](#sessions-desktop)) draw on the GPU, and so do their programs: OpenGL, Vulkan, and X11 programs through Xwayland. This works in gVisor installations too.
- In gVisor installations, programs on LinDeck's X server can't share GPU memory with it: Vulkan programs there present their frames as images, and OpenGL programs draw with the processor.
- Phones with other GPUs (Mali, PowerVR, Xclipse) don't have this button.

### Steam {#steam}

**Install Steam** in the **Software** screen installs Valve's Steam client for 64-bit ARM Linux, the one SteamOS uses on ARM, and LinDeck's launcher for it. It's available on Debian, Ubuntu, Fedora and Arch Linux ARM, in every mode, and downloads about 360 MB; the client then updates itself at its first start, about 670 MB more.

- Open **Steam** from the applications menu, or run `lindeck-steam` in a terminal. Steam starts in the interface of the Steam Deck (Big Picture), full screen. To use Steam's desktop interface instead, put `LINDECK_STEAM_UI=desktop` in `~/.config/lindeck/steam.conf`.
- Sign in with your account name and password, or with the QR code and the Steam Mobile App.
- Screen readers read Steam's interface: LINDA and Orca find its text, buttons and fields. Steam's own screen reader settings (**Settings**, **Accessibility**) control Orca, as on SteamOS: turning Steam's screen reader on starts Orca when no screen reader runs, and Steam's screen reader controls (stop talking, next and previous word, heading and landmark, browse and focus mode) go to Orca.
- Windows games run through Valve's Proton for ARM ("Proton Experimental (ARM64)"), which Steam downloads after you sign in: Wine runs without translation and FEX translates the game's code. LinDeck sets it as Steam's compatibility tool for every game without one of its own.
- Linux games for x86 processors run through FEX: in a game's **Properties**, **Compatibility**, choose **Linux x86 (FEX)**. Steam downloads FEX and the Steam Linux Runtime the first time.
- Games draw on the GPU with GPU support (see [](#gpu)); Steam's own interface draws with the processor.
- Game controllers work in games as Steam's virtual Xbox 360 controllers. Steam Input's remapping of controllers doesn't work: Android doesn't let Steam create virtual devices.
- Games with anti-cheat software that needs Windows or VAC don't run.

## Audio input {#audio-input}

**Audio Input** in the **Input** tab adds the phone's microphones and other Android input devices to Linux as the PulseAudio source **Android Audio Input**, the default source.

1. Choose **Audio Input** and turn on **Audio Input**.
2. Allow the Microphone permission.

Android records only while a Linux program records from the source, and stops about a second after. The Android microphone indicator shows when it records.

Settings:

- **Input device**: **System default**, or a connected input device such as the built-in microphone, a wired, USB or Bluetooth headset. If the chosen device is not connected, System default is used.
- **Audio source**: the Android audio processing.
  - **Microphone**: standard processing.
  - **Camcorder**: tuned for video recording; on some phones, stereo from two microphones.
  - **Voice recognition**: tuned for speech recognition, with little processing.
  - **Voice communication**: echo cancellation and noise suppression, for calls.
  - **Voice performance**: low latency, for live monitoring.
  - **Unprocessed (raw)**: no processing. Not every phone supports it.
- **Channels**: **Mono** or **Stereo**. A mono input is sent as two identical channels.

The source is 48 kHz, 16-bit stereo. Changes apply during a session. While Linux records from a Bluetooth headset, Android uses the headset's call audio (SCO or LE audio), which also carries sound output.

## Console mode {#console}

In console mode, LinDeck runs a shell with the Fenrir console screen reader instead of a desktop, on a terminal of 80 columns by 25 lines, with no X server. Keys are typed with the layout of **Keyboard layout** in the **Settings** tab. In the **Distributions** tab, choose the distribution, choose **Console** under **Session type**, then start a session. LinDeck builds Fenrir the first time, and again after an installation with an earlier Fenrir. Console mode isn't available on NixOS. On Arch Linux ARM and Gentoo, choose **Set Up LinDeck's Session** or **Install LinDeck's Desktop** first; on Gentoo, also see [](#setup-distribution).

The review keys are on the numeric keypad:

- 7, 8 and 9: previous, current and next line.
- 4, 5 and 6: previous, current and next word.
- 1, 2 and 3: previous, current and next character.
- Period: the cursor position. Enter: speech off until the next key.

The Fenrir key is Insert, Meta or the keypad 0. Fenrir key+keypad 5 reads the screen. Fenrir key+keypad 7 and Fenrir key+keypad 9 move to the top and bottom of the screen. Fenrir key+keypad period returns to the cursor. Ctrl stops speech. Fenrir key+H lists the commands, Fenrir key+F1 starts the tutorial, Fenrir key+F opens the Fenrir menu, and Fenrir key+Q exits Fenrir and ends the session. Fenrir saves its settings in `~/.local/share/stormux/fenrirscreenreader`; the laptop layout (Caps Lock as the Fenrir key) is under **Keyboard** in the Fenrir menu.

On a keyboard without a keypad, use the **Fenrir (console)** keyboard profile, which puts the review keys on Y, U and I, H, J and K, and B, N and M; O reads the screen, P is the cursor position, T and G move to the top and bottom, R and F read the screen before and after the cursor, A returns to the cursor, L turns speech off until the next key, Q starts the tutorial and Space stops speech. A **Speakup (console)** profile from an earlier version of LinDeck is replaced unless you changed it.

## Terminal {#terminal}

**Terminal**, in the **Linux** tab under **Commands**, opens a root shell (bash) in the chosen distribution, with or without a session. It works with or without a desktop, for example to repair a distribution whose session doesn't start. Keyboard capture is paused while **Terminal** is open.

- The output is a list of lines, as in the **Log** tab, with the same **Start Selection**, **End Selection** and **Copy** actions. The last line is the prompt, the working directory followed by `#`.
- **Read New Output**: the Android screen reader reads new output as it arrives.
- **Command**: Enter runs the command. While a command runs, Enter sends the line to it, such as `y` to a question. Up and Down go through earlier commands.
- **Send Ctrl+C**, or Ctrl+C in **Command**: stops the running command.
- Ctrl+D in an empty **Command**: ends the input of the running command, such as `cat` or `python3`.
- **Command History**: the last 500 commands, newest first. Choosing one puts it in **Command**.
- **End Shell** and **Start Shell**. **Copy Output** copies every line.

A command that ends with an error shows its exit status. The shell keeps running when you leave **Terminal** or stop a session, until you choose **End Shell** or enter `exit`.

The shell runs on a terminal with the type `dumb`, 80 columns wide. Questions such as those of `dpkg-reconfigure` are asked as lines of text (the Readline frontend of debconf). Programs that draw the whole screen, such as `nano` and `top`, don't work. Pagers are turned off: commands such as `git log` print their text. Without Python in the distribution, the shell reads a pipe instead of a terminal, and programs that need a terminal don't work. To run a command as the session user, use `su user -c 'COMMAND'`.

## Update LinDeck {#updates}

LinDeck checks GitHub for updates once a day when you open it, and shows the new version and its changes. To check now, choose **Check for Updates** in the **App** tab, under **Updates**, which also shows the installed version and build.

- **Check for Updates Automatically**: turns the daily check on or off.
- **Development Builds**: also offers development builds, which include each change before it's in a stable release. Development builds are tested less than stable releases.

To install an update, choose **Install**. If Android shows a message about installing unknown apps, allow LinDeck to install apps, go back, and choose **Install** again. Installing an update stops a running session. Linux, LINDA and your files stay installed.

## Log {#log}

The **Log** tab shows the output of sessions, installs, LINDA builds and root commands, one line per item. The tab shows the last 400 lines. New lines are added at the end. The list moves to new lines only while it is at the end and no line has accessibility focus.

**Copy Log** copies every line.

Each line has the actions **Start Selection**, **End Selection** and **Copy**. With TalkBack, they are in the actions menu. Without a screen reader, touch and hold a line.

- **Copy** copies the line.
- **Start Selection** marks the line as the start of a selection.
- **End Selection** copies every line from the selection start to this line, both included. The end can be before or after the start.

## Troubleshooting {#troubleshooting}

### The session doesn't start {#troubleshooting-start}

- Check the **Log** tab for the last step.
- Choose **Restart Session**.
- If the log says that Android ended a process, turn off the child process limit. See [](#setup-child-processes).

### Keys don't reach Linux {#troubleshooting-keys}

- Check that LinDeck Keyboard is on. The **Input** tab says whether it is.
- Check that keyboard capture is on. Press the keyboard capture shortcut or hold Back, and listen for the rising tone.
- Check the **Log** tab. "LinDeck Keyboard connected" shows that the service runs. "Keys from" a device "go to Android" shows that LinDeck Keyboard doesn't treat that device as a hardware keyboard. "Key injector not connected" shows that no session receives keys.
- If you use SandFly, check that LinDeck is checked in SandFly under **Keyboard shortcuts** > **Keyboard input to apps**. See [](#setup-sandfly).
- If the log says "SandFly keyboard input: permission not granted", install LinDeck again. See [](#setup-sandfly).

### Braille doesn't reach Linux {#troubleshooting-braille}

- Check that keyboard capture is on, and that the session was started after **Install Braille Display Support** finished.
- In SandFly, check that LinDeck is allowed under **Braille display** > **Apps that use the braille display**.
- The log shows "Braille display: Linux" when Linux has the display. Lines that start with "brailled:" show how BRLTTY was started.

### A security key doesn't work in Linux {#troubleshooting-security-keys}

- Check that a session runs, then disconnect the key and connect it again.
- If you refused Android's question, disconnect the key and connect it again, then allow it.
- If Android opens another app when the key is connected, start the session with the key connected: LinDeck then asks for access.
- The log shows "Security key:" with the key's name and its hidraw device when Linux has the key.
- In a terminal, `fido2-token -L` lists the keys Linux has. It is in the fido2-tools package (Debian, Ubuntu), or libfido2 (Fedora, Arch Linux ARM).

### Linux is slow {#troubleshooting-slow}

- On phones with a few fast cores, such as the Zinwa Q25, LinDeck runs the screen reader on the fast cores. Apps such as Firefox use the same cores, so the screen reader can be slower while a page loads.
- Close apps you aren't using.
- Turn off the child process limit. See [](#setup-child-processes).

### Send a log {#troubleshooting-log}

In the **Log** tab, choose **Copy Log**, then paste the log into a message or an issue. To send only some lines, use **Start Selection** and **End Selection**. See [](#log).
