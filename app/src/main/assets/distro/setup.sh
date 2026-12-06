#!/bin/bash
# Installs the desktop, the accessibility stack and the LinDeck helpers. Runs as root inside proot.
# Safe to run again.
set -euo pipefail
export DEBIAN_FRONTEND=noninteractive
step() { echo "== $*"; }

step "Configure apt"
cat >/etc/apt/apt.conf.d/90lindeck <<'CONF'
APT::Sandbox::User "root";
Acquire::Retries "3";
Dpkg::Use-Pty "0";
APT::Install-Recommends "0";
CONF
# Units and services do not run under proot.
printf '#!/bin/sh\nexit 101\n' >/usr/sbin/policy-rc.d
chmod 755 /usr/sbin/policy-rc.d

step "Update packages"
# Finishes an installation that was stopped part-way.
dpkg --configure -a || true
apt-get update
apt-get -y full-upgrade

step "Install desktop and accessibility packages"
apt-get install -y \
	locales sudo procps psmisc less nano ca-certificates curl git util-linux \
	dbus dbus-x11 xauth x11-xkb-utils x11-utils xfonts-base fonts-dejavu-core \
	tigervnc-standalone-server \
	mate-desktop-environment-core mate-terminal pluma mate-utils \
	at-spi2-core libatk-adaptor libatk-bridge2.0-0 \
	pulseaudio-utils libpulse0 alsa-utils libasound2-plugins \
	espeak-ng speech-dispatcher speech-dispatcher-espeak-ng orca fenrir \
	python3 python3-venv python3-dev python3-pip python3-xlib python3-gi \
	gir1.2-atspi-2.0 python3-pyatspi python3-wxgtk4.0 python3-dbus python3-brlapi \
	firefox-esr

step "Configure locale"
sed -i 's/^# *en_US.UTF-8/en_US.UTF-8/' /etc/locale.gen
locale-gen

step "Create user"
if ! id user >/dev/null 2>&1; then
	useradd -m -u 1000 -s /bin/bash -G sudo,audio,video user
	passwd -d user
fi
echo 'user ALL=(ALL) NOPASSWD:ALL' >/etc/sudoers.d/lindeck
chmod 440 /etc/sudoers.d/lindeck

step "Configure X"
install -d -m 1777 /tmp/.X11-unix /tmp/.ICE-unix

step "Configure sound"
mkdir -p /etc/pulse/client.conf.d
cat >/etc/pulse/client.conf.d/lindeck.conf <<'CONF'
default-server = unix:/run/lindeck/pulse.sock
autospawn = no
enable-shm = yes
enable-memfd = yes
CONF
# ALSA programs go to PulseAudio.
cat >/etc/asound.conf <<'CONF'
pcm.!default { type pulse }
ctl.!default { type pulse }
CONF

step "Install LinDeck helpers"
bash /run/lindeck/distro/app-compat.sh
install -d /usr/local/lib/lindeck
install -m 755 /run/lindeck/distro/session.sh /run/lindeck/distro/desktop.sh \
	/run/lindeck/distro/keyinject.py /run/lindeck/distro/build-linda.sh /usr/local/lib/lindeck/

step "Done"
echo "Desktop installed. LINDA: run build-linda.sh (Build LINDA in the app)."
