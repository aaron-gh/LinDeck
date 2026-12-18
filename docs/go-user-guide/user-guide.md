# LinDeck Go User Guide

LinDeck Go runs a Linux desktop on an Android phone with nothing to set up. It installs Arch Linux ARM with the MATE desktop, the LINDA screen reader, applications and media codecs, and starts the desktop with LINDA reading it. You use it with a hardware keyboard: the keys go to Linux, so LINDA reads the desktop, apps and web pages the way NVDA does on Windows.

LinDeck Go is the simple version of LinDeck, which installs other distributions, desktops and screen readers and has many more settings. Both can be installed; they have separate files.

## Get started {#getting-started}

### What you need {#getting-started-needs}

- Android 12 or later on a phone with a 64-bit ARM processor.
- A hardware keyboard: Bluetooth, USB, or the built-in keyboard of a keyboard phone.
- About 6 GB of free storage, and a connection for a 1.3 GB download.

### Install LinDeck Go {#getting-started-install}

1. On the phone, download `lindeck-go.apk` from the [LinDeck Go release](https://github.com/aaron-gh/LinDeck/releases/tag/go-stable).
2. Open the downloaded file. If Android shows a message about installing unknown apps, allow the browser or file manager to install apps, then open the file again.
3. Choose **Install**.

### Install Linux {#getting-started-linux}

1. Open LinDeck Go and choose **Download and Install**.

LinDeck Go downloads the Arch Linux ARM image in two parts and extracts it as it downloads. The button shows the progress, and the notification shows it while LinDeck Go is in the background. A dropped connection continues where it stopped. Each part is checked against its SHA-256 checksum, and nothing is installed unless every part matches. It takes 10 to 30 minutes, depending on the connection and the phone. You can turn off the screen.

### Turn on LinDeck Go Keyboard {#getting-started-keyboard}

LinDeck Go Keyboard is an accessibility service. It receives the keys of hardware keyboards before Android does, so keys such as Alt+Tab and the Windows key reach Linux. It doesn't read the screen and doesn't replace your screen reader.

1. While it is off, LinDeck Go's screen shows **Accessibility Settings**. Choose it.
2. Choose **LinDeck Go Keyboard**. On some phones, it is in a subsection such as **Installed apps** or **Downloaded apps**.
3. Turn on the switch, then confirm.

On Android 13 and later, Android can block accessibility services of apps installed from a browser or file manager. If LinDeck Go Keyboard can't be turned on, open the app info for LinDeck Go in the Android settings, open the **More** menu, and choose **Allow restricted settings**.

If LinDeck is also installed, turn off LinDeck Keyboard while you use LinDeck Go: both take the keys of hardware keyboards.

### Start the desktop {#getting-started-start}

1. Choose **Start Desktop**.

The desktop starts with LINDA, which speaks through the phone's audio output. The first start takes longer: LinDeck Go sets up the system's package keys. **Stop Desktop** ends the desktop and every Linux program.

## The keyboard {#keyboard}

### Keyboard capture {#keyboard-capture}

While the desktop runs, the keys of the hardware keyboard go to Linux. To switch the keyboard between Linux and Android, press Meta+Grave (the Windows key with the key left of 1), or hold Back. A rising tone means Linux, and a falling tone means Android. While no desktop runs, every key goes to Android.

Keyboard capture stays as you left it when you switch apps: to type in an Android app while the desktop runs, switch the keyboard to Android first.

### Windows shortcuts {#keyboard-shortcuts}

The desktop has the shortcuts of Windows:

| Keys | Action |
|---|---|
| Windows | Open the main menu |
| Windows+R | Run Application |
| Windows+D | Show the desktop |
| Windows+E | The home folder |
| Windows+I | Control Center |
| Windows+S | Search for Files |
| Windows+Up | Maximize the window |
| Windows+Down | Minimize the window |
| Windows+Left, Windows+Right | The window on the left or right half of the screen |
| Ctrl+Shift+Escape | System Monitor |
| Ctrl+Alt+T | Terminal |
| Alt+Tab, Alt+F4 | Switch windows, close the window |
| Print | Take a screenshot |

The Windows key opens the menu when it is released without another key. To change a shortcut, open **Keyboard Shortcuts** in **Control Center**.

### LINDA {#keyboard-linda}

LINDA is NVDA for Linux: its commands are NVDA's. The NVDA key is Insert. NVDA+N opens LINDA's menu, NVDA+Ctrl+G opens its general settings, and NVDA+Q exits LINDA; **Stop Desktop** and **Start Desktop** start it again.

## The applications {#applications}

The desktop has:

- Firefox for the web, and Thunderbird for email.
- LibreOffice: Writer, Calc, Impress and the other programs, with an English spelling dictionary.
- VLC and mpv for video and music, and Audacity for recording and editing sound.
- Transmission for torrents, and yt-dlp, in a terminal, for downloading video and audio.
- MATE's file manager (Caja), text editor (Pluma), PDF viewer (Atril), archive manager (Engrampa), image viewer, calculator, terminal and system monitor.
- GStreamer's and FFmpeg's media codecs, for common audio and video formats, and DVDs.

Open them from the main menu (the Windows key), or with Windows+R and the program's name.

## Software {#software}

**Software** installs and removes Arch Linux ARM's packages.

- To find an app, type a word in the search field and choose **Search**.
- To install or remove an app, choose it in the list. The **Install** and **Remove** actions of your screen reader, and double tap and hold, do the same.
- **Installed Applications** lists the apps with a menu entry. Choose one to open it on the running desktop. To remove one, use the **Remove** action of your screen reader, or double tap and hold: LinDeck Go finds the app's package and asks before removing it.
- **Update All Packages** updates the system and every app.

In a terminal, `sudo pacman -S` followed by the package name installs it. `sudo` doesn't ask for a password.

### The AUR {#software-aur}

The Arch User Repository (AUR) has build scripts for programs that Arch Linux's repositories don't have. They are written and uploaded by users, and the Arch Linux team doesn't vet them: anything from the AUR is installed at your own risk.

1. In **Software**, turn on **Search the AUR**. A warning opens; choose **Search the AUR** to turn it on.
2. Search. AUR packages are listed under **AUR Results**, after the repositories' packages, with "(AUR)" after their names.
3. Choose a package, then **Install from the AUR**.

LinDeck Go builds AUR packages on the phone with yay. Building takes longer than installing from the repositories, and packages without a build for 64-bit ARM fail to build. In a terminal, `yay -S` followed by the package name does the same.

## Desktop View {#desktop-view}

**Desktop View**, shown while the desktop runs, shows the desktop on the phone's screen, for sighted help or for people who use the screen. Linux runs the same whether Desktop View is open or not. Touches go to your Android screen reader; a Bluetooth or USB mouse works over the picture. To leave Desktop View, use Android's Back gesture or button.

## Keep the desktop running {#background}

### Battery limits {#background-battery}

Android can stop apps that run in the background. While it limits LinDeck Go, the screen shows **Battery Optimization Exemption**: choose it, then allow it. On Samsung phones, also open the app info for LinDeck Go, choose **Battery**, and choose **Unrestricted**.

### The child process limit {#background-child-processes}

Android 12 and later end apps that run more than 32 child processes. The desktop, its apps and LINDA run more than that, and Android then stops parts of the desktop, such as the sound.

On Android 14 and later, turn the limit off in Developer options:

1. Turn on Developer options: open **Settings** > **About phone**, and choose **Build number** seven times. On Samsung phones, **Build number** is in **Settings** > **About phone** > **Software information**.
2. Open Developer options, in **Settings** > **System**, or at the end of **Settings** on Samsung phones.
3. Turn on **Disable child process restrictions**.

On Android 12 and 13, and on phones without the setting, run this from a computer with adb, with USB debugging or Wireless debugging on:

```
adb shell settings put global settings_enable_monitor_phantom_procs false
```

On Android 12 itself, run instead:

```
adb shell device_config set_sync_disabled_for_tests persistent
adb shell device_config put activity_manager max_phantom_processes 2147483647
```

## Updates {#updates}

LinDeck Go checks for a new version when it opens, and **Check for Updates** checks at once. An update keeps Linux and your files. **Update All Packages** in **Software** updates Linux and its apps.

## Remove LinDeck Go {#remove}

Uninstalling LinDeck Go deletes Linux and every file in its home folder. Copy files you want to keep first: Android's Files app lists the home folder as **LinDeck Go**.
