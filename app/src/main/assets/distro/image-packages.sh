#!/bin/bash
# The programs the user installed with pacman and yay, across a system update (ArchImage.update).
# Runs as root.
#   image-packages.sh record: in the current system, writes the packages the user installed:
#     /var/lib/lindeck/user-packages (from the repositories) and /var/lib/lindeck/user-aur-packages
#     (from the AUR). The user's are the explicitly installed packages that pacman's log shows
#     installed in this installation: the image's own were installed before its log was emptied.
#   image-packages.sh reinstall: in the updated system, installs those from the repositories again
#     and deletes the list; the AUR list stays for software.py aur-install, which builds as the user.
#     Packages that can't be installed are listed in /var/lib/lindeck/user-packages.failed.
set -uo pipefail
DIR=/var/lib/lindeck
LIST=$DIR/user-packages
AUR_LIST=$DIR/user-aur-packages
FAILED=$DIR/user-packages.failed
case "${1:-}" in
record)
	install -d "$DIR"
	tmp=$(mktemp -d)
	pacman -Qqe | sort -u >"$tmp/explicit"
	grep -oE '\[ALPM\] installed [^ ]+' /var/log/pacman.log 2>/dev/null | cut -d' ' -f3 | sort -u >"$tmp/installed"
	# MATE was the desktop of LinDeck's earlier images and of setup.sh: LinDeck OS has LinDeck Classic.
	# LINDA's build and yay come with LinDeck OS.
	comm -12 "$tmp/explicit" "$tmp/installed" |
		grep -vE '^(mate-.*|marco|caja|caja-.*|python-caja|pluma|pluma-.*|atril|engrampa|eom|mozo|libmate.*|yay|yay-bin|linda|linda-.*)$' \
			>"$tmp/user" || true
	pacman -Qqm | sort -u >"$tmp/foreign"
	comm -23 "$tmp/user" "$tmp/foreign" >"$LIST"
	comm -12 "$tmp/user" "$tmp/foreign" >"$AUR_LIST"
	rm -rf "$tmp"
	echo "Programs to install again: $(wc -l <"$LIST") from the repositories, $(wc -l <"$AUR_LIST") from the AUR"
	;;
reinstall)
	[ -s "$LIST" ] || { rm -f "$LIST"; exit 0; }
	pacman -Sy --noconfirm || exit 1
	mapfile -t pkgs <"$LIST"
	if ! pacman -S --needed --noconfirm "${pkgs[@]}"; then
		# One at a time: a package the repositories no longer have doesn't stop the others.
		for p in "${pkgs[@]}"; do
			pacman -S --needed --noconfirm "$p" || echo "$p" >>"$FAILED"
		done
	fi
	rm -f "$LIST"
	;;
*)
	echo "Usage: image-packages.sh record|reinstall"
	exit 2
	;;
esac
