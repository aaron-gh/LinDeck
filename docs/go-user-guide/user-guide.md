# LinDeck Go User Guide

LinDeck Go runs a Linux desktop on an Android phone with nothing to set up. It installs Arch Linux ARM with a desktop that works as Windows XP and 7 do, the LINDA screen reader, applications and media codecs, and starts the desktop with LINDA reading it. You use it with a hardware keyboard: the keys go to Linux, so LINDA reads the desktop, apps and web pages the way NVDA does on Windows.

LinDeck Go is the simple version of LinDeck, which installs other distributions, desktops and screen readers and has many more settings. Both can be installed; they have separate files.

## Get started {#getting-started}

### What you need {#getting-started-needs}

- Android 12 or later on a phone with a 64-bit ARM processor.
- A hardware keyboard: Bluetooth, USB, or the built-in keyboard of a keyboard phone.
- About 6 GB of free storage, and a connection for a 1.1 GB download.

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

### LINDA {#keyboard-linda}

LINDA is NVDA for Linux: its commands are NVDA's. The NVDA key is Insert. NVDA+N opens LINDA's menu, NVDA+Ctrl+G opens its general settings, and NVDA+Q exits LINDA; **Stop Desktop** and **Start Desktop** start it again.

## The desktop {#desktop}

The desktop is LinDeck Classic. It works as Windows XP and Windows 7 do: windows with title bars (Minimize, Maximize, Close), a Start menu, a taskbar, the desktop's icons, Explorer and Task Manager, with Windows' keys. LINDA reads it as NVDA reads Windows.

### Windows keys {#desktop-keys}

| Keys | Action |
|---|---|
| Windows, Ctrl+Escape | Open or close the Start menu |
| Alt+Tab, Alt+Shift+Tab | Switch windows: hold Alt and press Tab to move through them; release Alt to switch |
| Ctrl+Alt+Tab | The window list stays open; choose with the arrow keys and Enter |
| Windows+Tab | Switch windows while the Windows key is held |
| Alt+Escape, Alt+Shift+Escape | The next or previous window, without the list |
| Alt+F4 | Close the window. On the desktop: Shut Down |
| Alt+Space | The window's menu: Restore, Move, Size, Minimize, Maximize, Close |
| Windows+D | Show the desktop; again, the windows come back |
| Windows+M, Windows+Shift+M | Minimize all windows, restore them |
| Windows+Home | Minimize all windows but the active one; again, restore them |
| Windows+Up | Maximize the window |
| Windows+Down | Restore a maximized window, or minimize the window |
| Windows+Left, Windows+Right | The window on the left or right half of the screen |
| Windows+E | Explorer, at My Computer |
| Windows+R | Run |
| Windows+F, Windows+S | Search, in Explorer |
| Windows+T, Windows+Shift+T | The next or previous taskbar button |
| Windows+B | The notification area |
| Windows+1 to Windows+9, Windows+0 | The program on the taskbar at that place: start it, or switch to its window. With Shift, start another copy |
| Windows+I | Control Panel |
| Windows+U | Accessibility Options |
| Windows+Pause | System Properties |
| Print Screen, Alt+Print Screen | Copy the screen, or the active window, to the clipboard as a picture |
| Volume keys | Volume up, down, mute |
| Windows+L | Lock the computer |
| Ctrl+Shift+Escape | Task Manager |
| Ctrl+Alt+Delete | LinDeck Security: Lock Computer, Log Off, Shut Down, Change Password, Task Manager |
| Ctrl+Alt+T | Command Prompt |

The Windows key opens the Start menu when it is released without another key.

### The Start menu {#desktop-start}

The Start menu opens with the focus in **Search programs and files**. Type part of a program's name and press Enter to start it; the results also list files and folders of your home folder. The Down and Up arrows move into the list of programs: the programs you started last, then **All Programs**, a tree of folders (Right opens a folder, Left closes it). Right and Left move between the programs and the right column: your folders, Computer, Device storage, Control Panel and Run. **Shut down** is at the bottom; **Shut down options** has Restart. Escape closes the menu and leaves the focus on the Start button.

### The taskbar {#desktop-taskbar}

The taskbar has the Start button, Quick Launch (Firefox, Explorer, Terminal), a button for each window, the notification area (other programs' icons, Volume and the clock) and Show desktop. On a program's icon in the notification area, Enter is a click and the Applications key opens its menu. Windows+T moves to the window buttons and Windows+B to the notification area. The arrow keys move within a toolbar, Tab to the next toolbar and then to the desktop, Enter activates a button, and the Applications key or Shift+F10 opens a window button's menu. Escape returns to the window that had the focus.

### The desktop's icons {#desktop-icons}

The desktop lists Computer, Documents, the Recycle Bin and the files of the Desktop folder. Enter opens the item, F2 renames it, Delete sends it to the Recycle Bin, Ctrl+C, Ctrl+X and Ctrl+V copy, cut and paste, Ctrl+Z undoes the last change, and typing a name moves to it. The Applications key opens the item's menu. Files can be dragged onto the desktop, onto its folders and onto the Recycle Bin.

### Lock and security {#desktop-lock}

Windows+L locks the computer: a screen over the desktop that takes every key. The Linux user has no password, so Enter unlocks it. After a password is set with **Change Password** (Ctrl+Alt+Delete), the lock screen asks for it.

Ctrl+Alt+Delete opens **LinDeck Security**: **Lock Computer**, **Log Off** (ends the session, as **Shut down** does), **Shut Down**, **Change Password** and **Task Manager**.

### Shut Down {#desktop-shut-down}

Alt+F4 on the desktop opens Shut Down. **Shut down** closes every program and ends the session, as **Stop Desktop** does; **Restart** ends the session and starts it again. A program that asks to save your work stops the shutdown: answer it, or choose **Shut down anyway**.

## Explorer {#explorer}

Explorer is the file manager. It works as Windows XP's Explorer: the menu bar, Back, Forward, Up, Search and Folders, the Address bar, and the folder's contents. **View** has Thumbnails, Tiles, Icons, List and Details (Name, Size, Type, Date Modified); LINDA reads each item with its columns in Details, and with its type and size in the other views. As in Windows XP, the extensions of known file types are hidden: **Tools** > **Folder Options** shows them.

| Keys | Action |
|---|---|
| Enter | Open the file or folder |
| Backspace, Alt+Up | Up one level |
| Alt+Left, Alt+Right | Back, Forward |
| Alt+D, F4 | The Address bar (F4 opens its list) |
| F6 | The next pane: Address bar, Folders, the folder's contents |
| F2 | Rename |
| F3, Ctrl+F | Search |
| F5 | Refresh |
| Delete, Shift+Delete | Send to the Recycle Bin, delete permanently |
| Ctrl+C, Ctrl+X, Ctrl+V | Copy, cut, paste |
| Ctrl+Z | Undo: rename, copy, move, delete or new item |
| Ctrl+A | Select all |
| Ctrl+Shift+N | New folder |
| Alt+Enter | Properties |
| Applications key, Shift+F10 | The item's menu: Open, Open With, Cut, Copy, Delete, Rename, Properties |
| Ctrl+N, Ctrl+W | New window, close the window |

Files and folders can be dragged to a folder, to another Explorer window, to the desktop or to the Recycle Bin: on the same drive they move, to another they are copied; Shift moves and Ctrl copies.

**My Computer** lists your folders, the file system and Device storage. In the **Recycle Bin**, **File** > **Restore** puts an item back, and **Empty Recycle Bin** deletes everything in it. **Tools** > **Folder Options** shows hidden files and file extensions (hidden for known file types, as in Windows XP). **View** > **Explorer Bar** > **Folders** shows the folder tree.

### Compressed Folders {#explorer-compressed}

Explorer opens ZIP, 7z, RAR, tar (also .tar.gz, .tar.xz, .tar.bz2 and .tar.zst), CAB, ISO and other archives as folders, as Windows XP opens ZIP files: Enter opens a file in it, Copy and dragging take files out, and files pasted into a ZIP file are added to it. **File** > **Extract All** (also on the item's menu) runs the Extraction Wizard, which extracts everything to a folder named after the archive. Single compressed files (.gz, .xz, .bz2, .zst, .lz4) open as a folder with the file inside. An archive with a password asks for it. **File** > **Send To** > **Compressed (zipped) Folder** makes a ZIP file of the selected files and folders.

## Notepad {#notepad}

Notepad edits text files. As in Windows: Ctrl+N, Ctrl+O, Ctrl+S, Ctrl+P (new, open, save, print); Ctrl+Z undo (Ctrl+Y redo), Ctrl+F find, F3 find next, Ctrl+H replace, Ctrl+G go to line, F5 the time and date; **Format** > **Word Wrap** and **Font**; **View** > **Status Bar** shows the line and column. It keeps a file's encoding and line endings; **Save As** chooses the encoding. Closing a changed file asks whether to save it.

## Calculator {#calculator}

Calculator has Windows XP's **Standard** and **Scientific** views (**View** menu). Type the numbers and operators; Enter or = gives the result, Escape clears, Delete clears the entry, Backspace removes the last digit. LINDA reads the number shown after each key. Other keys: F9 changes the sign, R the reciprocal, @ the square root, % percent; Ctrl+M, Ctrl+R, Ctrl+P and Ctrl+L store, recall, add to and clear the memory; Ctrl+C and Ctrl+V copy and paste. The Scientific view adds parentheses, sin, cos, tan (S, O, T, with Inv and Hyp), ln and log (N, L), x^y (Y), n! (!), Hex, Dec, Oct and Bin (F5 to F8), Degrees, Radians and Grads (F2 to F4), and And, Or, Xor, Not and Mod.

## Command Prompt {#command-prompt}

Command Prompt (Ctrl+Alt+T) runs the Linux shell. LINDA reads it as a terminal. Ctrl+Shift+C and Ctrl+Shift+V copy and paste; Ctrl+plus and Ctrl+minus change the text size.

## Picture Viewer {#picture-viewer}

Picture Viewer shows pictures, as Windows Picture and Fax Viewer: Right and Left the next and previous picture of the folder, Ctrl+B best fit, Ctrl+A actual size, plus and minus zoom, Ctrl+K and Ctrl+L rotate, F11 slide show, Delete. LINDA reads each picture's name, size in pixels and place in the folder.

## Control Panel {#control-panel}

The Control Panel (Windows+I, or **Control Panel** in the Start menu) is a folder in Explorer, as in Windows XP. Its items open property sheets with OK, Cancel and Apply:

- **Accessibility Options**: StickyKeys, FilterKeys, ToggleKeys (a tone for Caps Lock and Num Lock), MouseKeys, High Contrast, and the shortcuts that turn them on (Shift five times).
- **Add or Remove Programs**: removes the programs in the Start menu, and finds and installs others.
- **Date and Time**: the time zone. The date and time come from Android.
- **Default Programs**: the programs that open web pages, e-mail, text, pictures, music, video and PDF documents.
- **Display**: the colours (also High Contrast), the font size and the desktop's colour.
- **Folder Options**: how Explorer opens folders, hidden files and file extensions.
- **Fonts**, **Keyboard** (character repeat, cursor blink rate), **Mouse** (buttons, double-click and pointer speed), **Sounds and Audio Devices** (volume, playback and recording devices), **System** (the system, processor and memory), **Taskbar and Start Menu** (Quick Launch, the clock and the volume icon) and **User Accounts** (the password).

Programs' notifications appear as balloons above the notification area, which LINDA reads as they appear.

## Task Manager {#task-manager}

Task Manager (Ctrl+Shift+Escape) has three tabs, as in Windows XP:

- **Applications**: the open windows. **End Task** (or Delete) closes one, **Switch To** (or Enter) activates it, **New Task** runs a program.
- **Processes**: the programs that run, with their CPU and memory use. **End Process** (or Delete) ends one, after a question. **Show processes from all users** adds the system's processes.
- **Performance**: CPU usage, the number of processes and threads, memory and up time.

The status bar shows the number of processes, CPU usage and memory in use. Task Manager reads its figures only while its window is open; **View** > **Update Speed** sets how often.

## The applications {#applications}

The desktop has:

- Firefox for the web, and Thunderbird for email.
- LibreOffice: Writer, Calc, Impress and the other programs, with an English spelling dictionary.
- VLC and mpv for video and music, and Audacity for recording and editing sound.
- Transmission for torrents, and yt-dlp, in a terminal, for downloading video and audio.
- LinDeck Classic's own programs, as Windows XP's: Explorer, Notepad, Calculator, Command Prompt, Picture Viewer, Task Manager and the Control Panel. Firefox opens PDF documents.
- GStreamer's and FFmpeg's media codecs, for common audio and video formats, and DVDs.

Open them from the Start menu (the Windows key), or with Windows+R and the program's name.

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

LinDeck Go checks for a new version when it opens, and **Check for Updates** checks at once. An update keeps Linux and your files. The desktop, Explorer and Task Manager come with the app: an update of LinDeck Go updates them at the next **Start Desktop**, with nothing to download again. Linux installed by an earlier version gets the desktop of the current one the same way; your files and settings stay. **Update All Packages** in **Software** updates Linux and its apps.

### Update the system {#updates-system}

A new Linux system is published each month. When one is newer than the installed one, LinDeck Go's screen shows **Update System**. It is also shown for Linux installed by LinDeck Go 0.1.2 or earlier.

1. Choose **Stop Desktop** if the desktop is running.
2. Choose **Update System**.

Update System records the packages you installed with **Software** or pacman and yay, downloads the new system, and puts it in place of the installed one. Your home folder, your password, and programs you put in `/opt` or `/usr/local/bin` stay. The packages you installed are then installed again; one that can't be is named when the update ends. Without a connection, they are installed at the next **Start Desktop**. Other changes to system files, such as edited files in `/etc`, are not kept.

The update needs about 6 GB of free storage: the previous system stays until the desktop has run for 5 minutes in the updated one. Until then, **Return to the Previous System** puts it back, with your home folder.

## Remove LinDeck Go {#remove}

Uninstalling LinDeck Go deletes Linux and every file in its home folder. Copy files you want to keep first: Android's Files app lists the home folder as **LinDeck Go**.
