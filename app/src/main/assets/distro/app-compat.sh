#!/bin/bash
# Settings that let common applications run under proot. Runs as root; safe to run again.

# Chromium's sandbox needs user namespaces or a setuid helper; proot provides neither.
# Debian's and Ubuntu's chromium wrapper reads /etc/chromium.d/*; Arch's reads CHROMIUM_USER_FLAGS
# (lindeck-apps.sh below).
install -d /etc/chromium.d
cat >/etc/chromium.d/lindeck <<'CONF'
export CHROMIUM_FLAGS="$CHROMIUM_FLAGS --no-sandbox --force-renderer-accessibility"
CONF

# Bubblewrap can't create its sandbox under proot: LinDeck's bwrap runs commands without one.
install -d /usr/local/bin
# In a gVisor installation (LINDECK_MODE, set by LinDeck) bubblewrap works itself.
if [ "${LINDECK_MODE:-}" != gvisor ]; then
	install -m 755 /run/lindeck/distro/bwrap-shim.sh /usr/local/bin/bwrap
fi

# Read by desktop.sh, so every program in the session has these.
install -d /etc/profile.d
cat >/etc/profile.d/lindeck-apps.sh <<'CONF'
# Firefox: seccomp and namespace sandboxes do not work under proot.
export MOZ_FAKE_NO_SANDBOX=1
export MOZ_DISABLE_CONTENT_SANDBOX=1
export MOZ_DISABLE_GMP_SANDBOX=1
export MOZ_DISABLE_RDD_SANDBOX=1
export MOZ_DISABLE_SOCKET_PROCESS_SANDBOX=1
export MOZ_DISABLE_UTILITY_SANDBOX=1
# Firefox 155 and later: the main process can't reopen a memfd read-only through /proc/self/fd and
# uses shm_open, whose files content processes reject as unsealed ("Shared memory PlatformHandle is
# not safe to map"). Without seals, content processes check only the size.
export MOZ_SHM_NO_SEALS=1
# Chromium on Arch Linux.
export CHROMIUM_USER_FLAGS="--no-sandbox --force-renderer-accessibility"
# Electron: not documented upstream; launcher.py adds --no-sandbox for apps with chrome-sandbox.
export ELECTRON_DISABLE_SANDBOX=1
# glycin (images in GTK and gdk-pixbuf 2.44 and later): its bubblewrap sandbox needs user namespaces.
export GLYCIN_DISABLE_SANDBOX=i-know-the-risks
# Accessibility for GTK 2/3, Qt and Java applications.
export GNOME_ACCESSIBILITY=1
# box64 (x86_64 programs): no banner on standard error.
export BOX64_NOBANNER=1
CONF

# Firefox under proot on a phone: less background work and fewer processes. Every file and socket
# call goes through proot's tracer, which the screen reader shares.
PREFS=$(cat <<'PREFS'
// LinDeck begin
pref("ui.caretBlinkTime", -1);
pref("toolkit.cosmeticAnimations.enabled", false);
pref("ui.prefersReducedMotion", 1);
pref("general.smoothScroll", false);
pref("browser.sessionstore.interval", 600000);
pref("browser.cache.disk.enable", false);
pref("dom.ipc.processCount", 2);
pref("fission.autostart", false);
pref("toolkit.telemetry.enabled", false);
pref("datareporting.healthreport.uploadEnabled", false);
pref("app.normandy.enabled", false);
pref("accessibility.force_disabled", 0);
// LinDeck end
PREFS
)
# Debian's Firefox ESR reads /etc/firefox-esr/firefox-esr.js; other builds read defaults/pref/*.js
# in their installation folder.
FFPREFS=/etc/firefox-esr/firefox-esr.js
if [ -f "$FFPREFS" ]; then
	sed -i '/^\/\/ LinDeck begin/,/^\/\/ LinDeck end/d' "$FFPREFS"
	printf '%s\n' "$PREFS" >>"$FFPREFS"
fi
for dir in /usr/lib/firefox /usr/lib64/firefox; do
	[ -x "$dir/firefox" ] || continue
	install -d "$dir/defaults/pref"
	printf '%s\n' "$PREFS" >"$dir/defaults/pref/lindeck.js"
done
