#!/bin/bash
# Installs braille display support: BRLTTY built with Linux HID support into /usr/local, with the
# driver for displays that follow the USB HID braille standard, and liblindeck-brl.so, through which
# BRLTTY reaches the display SandFly lends (see brailled.py). Debian's brltty package is built
# without HID support, which most braille displays need, and upstream BRLTTY has no driver for the
# HID braille standard; LinDeck adds SandFly's (brltty-hid.c). Runs as root inside proot; safe to
# run again.
set -euo pipefail
. /run/lindeck/distro/distro.sh
step() { echo "== $*"; }
SRC=/opt/brltty-src

step "Install build dependencies"
case "$DISTRO" in
debian | ubuntu)
	pkg_install --no-install-recommends build-essential pkg-config libudev-dev libncurses-dev \
		curl xz-utils ca-certificates libbrlapi0.8 python3-brlapi
	BRLAPI_VERSION=$(dpkg-query -W -f='${Version}' libbrlapi0.8)
	;;
fedora)
	pkg_install gcc make pkgconf-pkg-config systemd-devel ncurses-devel curl xz tar brlapi python3-brlapi
	# brlapi is built from the brltty source package: brltty-6.9.1-9.fc45.src.rpm.
	BRLAPI_VERSION=$(rpm -q --qf '%{SOURCERPM}' brlapi | sed 's/^brltty-//')
	;;
arch)
	pkg_install base-devel pkgconf systemd-libs ncurses curl xz brltty python-brltty
	BRLAPI_VERSION=$(pacman -Q brltty | cut -d' ' -f2)
	;;
esac
# The BRLTTY release of the distribution's libbrlapi, which Orca and LINDA use to reach BRLTTY.
VERSION=${BRLAPI_VERSION%%-*}
VERSION=${VERSION#*:}

step "Download BRLTTY $VERSION"
rm -rf "$SRC"
install -d "$SRC"
curl -fL --retry 3 -o "$SRC/brltty.tar.xz" "https://brltty.app/archive/brltty-$VERSION.tar.xz"
tar -xf "$SRC/brltty.tar.xz" -C "$SRC" --strip-components=1

step "Build BRLTTY"
cd "$SRC"
HID=Drivers/Braille/HID
install -d "$HID"
cp /run/lindeck/distro/brltty-hid.c "$HID/braille.c"
cp /run/lindeck/distro/brltty-hid.h "$HID/brltty-hid.h"
./configure --prefix=/usr/local --sysconfdir=/etc --localstatedir=/var \
	--with-api-socket-path=/var/lib/BrlAPI \
	--disable-java-bindings --disable-ocaml-bindings --disable-python-bindings \
	--disable-tcl-bindings --disable-lisp-bindings --disable-emacs-bindings
# configure picks Linux HID support when it finds libudev; naming the package skips that check.
grep -qx 'HID_PACKAGE = linux' config.mk || { echo "BRLTTY: no Linux HID support"; exit 1; }
make -j"$(nproc)"
# The HID driver isn't in configure's list: its Makefile is HumanWare's, renamed.
sed -e 's/^DRIVER_CODE = hw$/DRIVER_CODE = hid/' -e 's/^DRIVER_NAME = HumanWare$/DRIVER_NAME = HID/' \
	-e 's/^DRIVER_USAGE = .*/DRIVER_USAGE = USB HID braille standard/' -e 's/^DRIVER_DEVELOPERS = .*/DRIVER_DEVELOPERS =/' \
	-e 's#Drivers/Braille/HumanWare#Drivers/Braille/HID#' Drivers/Braille/HumanWare/Makefile >"$HID/Makefile"
: >"$HID/reldeps.mk"
# The driver's make target: braille-driver up to BRLTTY 6.8, module from 6.9.
if grep -q '^braille-driver:' braille.mk; then
	make -C "$HID" braille-driver
else
	make -C "$HID" module
fi
make install
install -m 755 lib/libbrlttybhid.so /usr/local/lib/brltty/
install -d /etc/brltty/Input/hid
install -m 644 /run/lindeck/distro/brltty-hid.ktb /etc/brltty/Input/hid/HID.ktb

step "Build liblindeck-brl.so"
install -d /usr/local/lib/lindeck
gcc -shared -fPIC -O2 -Wall -o /usr/local/lib/lindeck/liblindeck-brl.so /run/lindeck/distro/lindeck-brl.c -ldl

step "Set up BrlAPI"
# The session runs as the app's user, which serves BrlAPI here.
install -d -m 1777 /var/lib/BrlAPI
if [ ! -s /etc/brlapi.key ]; then
	head -c 32 /dev/urandom | od -An -tx1 | tr -d ' \n' >/etc/brlapi.key
fi
# Only LinDeck's own processes reach this file system; BrlAPI clients run as the session user.
chmod 644 /etc/brlapi.key

rm -rf "$SRC"
step "Done"
