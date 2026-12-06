#!/bin/bash
# Settings that let common applications run under proot. Runs as root; safe to run again.

# Chromium's sandbox needs user namespaces or a setuid helper; proot provides neither.
# Debian's chromium wrapper reads /etc/chromium.d/*.
install -d /etc/chromium.d
cat >/etc/chromium.d/lindeck <<'CONF'
export CHROMIUM_FLAGS="$CHROMIUM_FLAGS --no-sandbox --force-renderer-accessibility"
CONF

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
# Electron: not documented upstream; launcher.py adds --no-sandbox for apps with chrome-sandbox.
export ELECTRON_DISABLE_SANDBOX=1
# Accessibility for GTK 2/3, Qt and Java applications.
export GNOME_ACCESSIBILITY=1
# box64 (x86_64 programs): no banner on standard error.
export BOX64_NOBANNER=1
CONF

# Firefox under proot on a phone: less background work and fewer processes. Every file and socket
# call goes through proot's tracer, which the screen reader shares.
FFPREFS=/etc/firefox-esr/firefox-esr.js
if [ -f "$FFPREFS" ]; then
	sed -i '/^\/\/ LinDeck begin/,/^\/\/ LinDeck end/d' "$FFPREFS"
	cat >>"$FFPREFS" <<'PREFS'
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
fi
