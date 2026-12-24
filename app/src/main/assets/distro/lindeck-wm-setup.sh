#!/bin/bash
# Installs LinDeck Classic's programs: lindeck-wm (the window manager and shell, desktops.sh's
# lindeck desktop), Explorer, Task Manager, Notepad, Calculator, Command Prompt, Picture Viewer and the
# Control Panel (lindeck-explorer, -taskmgr, -notepad, -calc, -cmd, -pictures, -control), which run from
# /run/lindeck/distro, so that they are current with the app. Runs as root; safe to run again.
# image-settings.sh runs it for installations from LinDeck's image, desktops.sh for the others.
# Where the lindeck-classic package is installed (LinDeck OS), the package's programs are used: the
# launchers and entries this script made earlier are removed, and none are made.
# "lindeck-wm-setup.sh remove" (desktops.sh: Remove a Desktop) removes them only.
set -euo pipefail
remove_launchers() {
	local n
	for n in wm explorer taskmgr notepad calc cmd pictures control; do
		grep -qs /run/lindeck/distro "/usr/local/bin/lindeck-$n" && rm -f "/usr/local/bin/lindeck-$n"
		rm -f "/usr/local/share/applications/lindeck-$n.desktop"
	done
	for n in xdg-terminal-exec x-terminal-emulator; do
		grep -qs "exec lindeck-cmd -x" "/usr/local/bin/$n" && rm -f "/usr/local/bin/$n"
	done
	rm -f /etc/xdg/lindeck-mimeapps.list
	if command -v update-desktop-database >/dev/null && [ -d /usr/local/share/applications ]; then
		update-desktop-database -q /usr/local/share/applications || true
	fi
}
if [ "${1:-}" = remove ]; then
	remove_launchers
	echo "LinDeck Classic's programs removed"
	exit 0
fi
if [ -f /usr/lib/lindeck-classic/lindeck-wm.py ]; then
	remove_launchers
	echo "LinDeck Classic is installed as a package"
	exit 0
fi
install -d /usr/local/bin /usr/local/share/applications /etc/xdg
for n in wm explorer taskmgr notepad calc cmd pictures control; do
	rm -f /usr/local/bin/lindeck-$n
	printf '#!/bin/sh\nexec python3 /run/lindeck/distro/lindeck-%s.py "$@"\n' "$n" >/usr/local/bin/lindeck-$n
	chmod 755 /usr/local/bin/lindeck-$n
done
# Programs that open a terminal (desktop entries with Terminal=true, GLib's xdg-terminal-exec): Command Prompt.
for n in xdg-terminal-exec x-terminal-emulator; do
	rm -f /usr/local/bin/$n
	printf '#!/bin/sh\nexec lindeck-cmd -x "$@"\n' >/usr/local/bin/$n
	chmod 755 /usr/local/bin/$n
done
entry() { # file name, then the entry's lines
	local file=/usr/local/share/applications/$1
	shift
	{
		echo "[Desktop Entry]"
		echo "Type=Application"
		echo "Terminal=false"
		echo "OnlyShowIn=LinDeck;"
		printf '%s\n' "$@"
	} >"$file"
}
entry lindeck-explorer.desktop "Name=Explorer" "GenericName=File Manager" "Comment=Browse files and folders, and open compressed folders" \
	"Exec=lindeck-explorer %U" "Icon=system-file-manager" "Categories=GTK;Utility;FileManager;Core;" \
	"MimeType=inode/directory;application/zip;application/x-zip-compressed;application/x-7z-compressed;application/vnd.rar;application/x-rar;application/x-rar-compressed;application/x-tar;application/x-compressed-tar;application/x-bzip-compressed-tar;application/x-xz-compressed-tar;application/x-zstd-compressed-tar;application/x-lz4-compressed-tar;application/x-lzip-compressed-tar;application/x-lzma-compressed-tar;application/x-tarz;application/gzip;application/x-gzip;application/x-bzip;application/x-bzip2;application/x-xz;application/zstd;application/x-zstd;application/x-lz4;application/x-lzma;application/x-lzip;application/x-compress;application/vnd.ms-cab-compressed;application/x-cpio;application/x-rpm;application/vnd.debian.binary-package;application/x-iso9660-image;application/x-arj;application/x-lha;application/x-java-archive;application/x-archive;application/x-cd-image;"
entry lindeck-notepad.desktop "Name=Notepad" "GenericName=Text Editor" "Comment=Edit text files" \
	"Exec=lindeck-notepad %F" "Icon=accessories-text-editor" "Categories=GTK;Utility;TextEditor;" "MimeType=text/plain;text/x-log;text/x-readme;text/markdown;application/x-shellscript;text/x-python;text/csv;application/json;application/xml;text/xml;"
entry lindeck-calc.desktop "Name=Calculator" "Comment=Arithmetic and scientific calculations" "Exec=lindeck-calc" \
	"Icon=accessories-calculator" "Categories=GTK;Utility;Calculator;"
entry lindeck-cmd.desktop "Name=Command Prompt" "GenericName=Terminal" "Comment=Run commands in a shell" "Exec=lindeck-cmd" \
	"Icon=utilities-terminal" "Categories=GTK;Utility;TerminalEmulator;"
entry lindeck-pictures.desktop "Name=Picture Viewer" "GenericName=Image Viewer" "Comment=View pictures" \
	"Exec=lindeck-pictures %F" "Icon=image-x-generic" "Categories=GTK;Graphics;Viewer;" "MimeType=image/png;image/jpeg;image/gif;image/bmp;image/tiff;image/webp;image/svg+xml;image/x-icon;image/avif;image/heic;image/jxl;"
entry lindeck-control.desktop "Name=Control Panel" "Comment=Change the computer's settings" "Exec=lindeck-control" \
	"Icon=preferences-system" "Categories=GTK;Settings;"
entry lindeck-taskmgr.desktop "Name=Task Manager" "Comment=See and end running programs and processes" \
	"Exec=lindeck-taskmgr" "Icon=utilities-system-monitor" "Categories=GTK;System;Monitor;"
# LinDeck Classic's sessions (XDG_CURRENT_DESKTOP=LinDeck:MATE): folders and compressed files in Explorer,
# text in Notepad, pictures in Picture Viewer, PDF documents in Firefox.
{
	echo "[Default Applications]"
	for m in inode/directory $(echo "application/zip;application/x-zip-compressed;application/x-7z-compressed;application/vnd.rar;application/x-rar;application/x-rar-compressed;application/x-tar;application/x-compressed-tar;application/x-bzip-compressed-tar;application/x-xz-compressed-tar;application/x-zstd-compressed-tar;application/x-lz4-compressed-tar;application/x-lzip-compressed-tar;application/x-lzma-compressed-tar;application/x-tarz;application/gzip;application/x-gzip;application/x-bzip;application/x-bzip2;application/x-xz;application/zstd;application/x-zstd;application/x-lz4;application/x-lzma;application/x-lzip;application/x-compress;application/vnd.ms-cab-compressed;application/x-cpio;application/x-rpm;application/vnd.debian.binary-package;application/x-iso9660-image;application/x-arj;application/x-lha;application/x-java-archive;application/x-archive;application/x-cd-image;" | tr ';' ' '); do echo "$m=lindeck-explorer.desktop"; done
	for m in $(echo "text/plain;text/x-log;text/x-readme;text/markdown;application/x-shellscript;text/x-python;text/csv;application/json;application/xml;text/xml;" | tr ';' ' '); do echo "$m=lindeck-notepad.desktop"; done
	for m in $(echo "image/png;image/jpeg;image/gif;image/bmp;image/tiff;image/webp;image/svg+xml;image/x-icon;image/avif;image/heic;image/jxl;" | tr ';' ' '); do echo "$m=lindeck-pictures.desktop"; done
	echo "application/pdf=firefox.desktop"
} >/etc/xdg/lindeck-mimeapps.list
command -v update-desktop-database >/dev/null && update-desktop-database -q /usr/local/share/applications || true
echo "LinDeck Classic installed"
