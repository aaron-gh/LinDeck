#!/bin/bash
# In the container: an X server, a session bus with AT-SPI, then the tests.
set -u
export DISPLAY=:1 HOME=/root LANG=C.UTF-8 XDG_RUNTIME_DIR=/tmp/runtime
mkdir -p "$XDG_RUNTIME_DIR" /root/Desktop /root/Documents && chmod 700 "$XDG_RUNTIME_DIR"
bash /run/lindeck/distro/lindeck-wm-setup.sh >/dev/null
# As LinDeck's user (session-base.sh: passwd -d): no password.
passwd -d root >/dev/null
Xvfb :1 -screen 0 1280x800x24 -nolisten tcp >/tmp/xvfb.log 2>&1 &
for _ in $(seq 50); do xdpyinfo >/dev/null 2>&1 && break; sleep 0.1; done
export GTK_MODULES=gail:atk-bridge NO_AT_BRIDGE=0 GTK_A11Y=atspi
# As desktops.sh starts LinDeck Classic.
export XDG_CURRENT_DESKTOP=LinDeck:MATE XDG_SESSION_DESKTOP=lindeck
exec dbus-run-session -- bash -c '
gsettings set org.gnome.desktop.interface toolkit-accessibility true 2>/dev/null
/usr/lib/at-spi-bus-launcher --launch-immediately >/dev/null 2>&1 &
sleep 1
python3 /test/test.py "$@"
' bash "$@"
