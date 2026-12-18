package io.github.aaron_gh.lindeck;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.SparseIntArray;

/** Stored settings: key remaps, capture state, session options. */
final class Settings {
    private static final String PREFS = "lindeck";
    private static final String REMAPS = "remaps";
    private static volatile SparseIntArray remapCache;

    private Settings() {
    }

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** Source evdev code to target evdev code; target 0 drops the key. */
    static SparseIntArray remaps(Context c) {
        SparseIntArray cached = remapCache;
        if (cached != null) return cached;
        SparseIntArray out = new SparseIntArray();
        String s = prefs(c).getString(REMAPS, "");
        for (String pair : s.split(",")) {
            int colon = pair.indexOf(':');
            if (colon <= 0) continue;
            try {
                out.put(Integer.parseInt(pair.substring(0, colon)), Integer.parseInt(pair.substring(colon + 1)));
            } catch (NumberFormatException ignored) {
            }
        }
        remapCache = out;
        return out;
    }

    /** The key [code] is sent as (0: dropped), from the remaps last loaded. */
    static int remapTarget(int code) {
        SparseIntArray map = remapCache;
        return map == null ? code : map.get(code, code);
    }

    /** Whether [code] has a remap, from the remaps last loaded. */
    static boolean remapped(int code) {
        SparseIntArray map = remapCache;
        return map != null && map.indexOfKey(code) >= 0;
    }

    /** Reads the remaps again after an import changed them. */
    static void reloadRemaps(Context c) {
        remapCache = null;
        remaps(c);
    }

    static void setRemaps(Context c, SparseIntArray map) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < map.size(); i++) {
            if (sb.length() > 0) sb.append(',');
            sb.append(map.keyAt(i)).append(':').append(map.valueAt(i));
        }
        prefs(c).edit().putString(REMAPS, sb.toString()).apply();
        remapCache = map.clone();
    }

    /** Arch Linux ARM's Software screen: search results from the AUR too. Off until the user accepts the warning. */
    static boolean aurSearch(Context c) {
        return prefs(c).getBoolean("aur_search", false);
    }

    static void setAurSearch(Context c, boolean on) {
        prefs(c).edit().putBoolean("aur_search", on).apply();
    }

    static boolean captureEnabled(Context c) {
        return prefs(c).getBoolean("capture", true);
    }

    /** Off: keyboard capture applies only while a LinDeck activity is in front. */
    static boolean captureInOtherApps(Context c) {
        return prefs(c).getBoolean("capture_other_apps", true);
    }

    static void setCaptureInOtherApps(Context c, boolean on) {
        prefs(c).edit().putBoolean("capture_other_apps", on).apply();
        SandFlyKeys.update();
    }

    /** Desktop View's touch mode: VIEW (touches stay with the screen reader), TOUCHPAD or DIRECT. */
    static String viewMode(Context c) {
        return prefs(c).getString("view_mode", "VIEW");
    }

    static void setViewMode(Context c, String mode) {
        prefs(c).edit().putString("view_mode", mode).apply();
    }

    /** Game controllers go to Linux while keyboard capture is active ({@link Gamepads}). */
    static boolean gamepads(Context c) {
        return prefs(c).getBoolean("gamepads", true);
    }

    static void setGamepads(Context c, boolean on) {
        prefs(c).edit().putBoolean("gamepads", on).apply();
        Gamepads.update();
    }

    static void setCaptureEnabled(Context c, boolean on) {
        prefs(c).edit().putBoolean("capture", on).apply();
        SandFlyKeys.update();
    }

    // Session type, desktop and screen reader: each distribution's own, else the value the welcome
    // guide set for every distribution.

    /** Session type: true for console mode (Fenrir on a shell), false for the desktop. */
    static boolean console(Context c) {
        return console(c, distribution(c));
    }

    static boolean console(Context c, Installation d) {
        return "console".equals(perDistribution(c, "session_type", d, "desktop"));
    }

    /** Desktop IDs in desktops.sh, with the program that shows each is installed. */
    /** The user's ~/.xsession (desktops.sh: custom). */
    static final String CUSTOM_DESKTOP = "custom";
    static final String[] DESKTOPS = {"lindeck", "mate", "xfce", "lxqt", "i3", "gnome", "kde", "sway", "plasma",
            "gnome-shell"};
    static final String[] DESKTOP_BINARIES = {"lindeck-wm", "mate-session", "startxfce4", "startlxqt", "i3",
            "gnome-session", "startplasma-x11", "sway", "startplasma-wayland", "gnome-shell"};
    /** LinDeck's window manager and shell (lindeck-wm), which works as Windows XP and 7 do. */
    static final String CLASSIC_DESKTOP = "lindeck";

    /** The distribution sessions, setup, Software, Terminal and Root command use. */
    static Installation distribution(Context c) {
        return Installation.of(prefs(c).getString("distribution", Installation.DEFAULT.id));
    }

    static void setDistribution(Context c, Installation d) {
        prefs(c).edit().putString("distribution", d.id).apply();
    }

    static boolean installed(Context c, Installation d) {
        return new java.io.File(new java.io.File(c.getFilesDir(), d.dir), ".lindeck-installed").isFile();
    }

    static java.util.List<Installation> installedDistributions(Context c) {
        java.util.List<Installation> out = new java.util.ArrayList<>();
        for (Installation d : Installation.values()) if (installed(c, d)) out.add(d);
        return out;
    }

    /**
     * When the chosen distribution isn't installed and isn't being installed, chooses the first
     * installed one with the desktop, else the first installed one. Returns true when the choice
     * changed.
     */
    static boolean chooseInstalledDistribution(Context c) {
        Installation d = distribution(c);
        if (installed(c, d) || Jobs.active(SessionService.installJobKey(d)) != null) return false;
        java.util.List<Installation> list = installedDistributions(c);
        if (list.isEmpty()) return false;
        Installation choice = list.get(0);
        for (Installation i : list) {
            if (new Paths(c, i).desktopInstalled()) {
                choice = i;
                break;
            }
        }
        setDistribution(c, choice);
        return true;
    }

    /** The chosen desktop; MATE when the chosen distribution doesn't have it. */
    static String desktop(Context c) {
        return desktop(c, distribution(c));
    }

    static String desktop(Context c, Installation d) {
        // Installations from LinDeck's image: lindeck-wm, unless a desktop was chosen for this one
        // installation. LinDeck Go has no choice of desktop.
        if (imageWithClassicDesktop(c, d)
                && ("go".equals(BuildConfig.FLAVOR) || !prefs(c).contains("desktop." + d.id))) {
            return CLASSIC_DESKTOP;
        }
        String desktop = perDistribution(c, "desktop", d, "mate");
        return d.hasDesktop(desktop) ? desktop : "mate";
    }

    /** An installation from LinDeck's image with lindeck-wm (image-settings.sh). */
    static boolean imageWithClassicDesktop(Context c, Installation d) {
        Paths p = new Paths(c, d);
        return new java.io.File(p.rootfs, "etc/lindeck-image.json").isFile() && p.programInstalled("lindeck-wm");
    }

    static String screenReader(Context c) {
        return screenReader(c, distribution(c));
    }

    static String screenReader(Context c, Installation d) {
        return perDistribution(c, "screen_reader", d, "linda");
    }

    /** Sets "session_type", "desktop" or "screen_reader" for one distribution. */
    static void setPerDistribution(Context c, String key, Installation d, String value) {
        prefs(c).edit().putString(key + "." + d.id, value).apply();
    }

    /** Sets the value for every distribution: the welcome guide's choice. */
    static void setForAll(Context c, String key, String value) {
        SharedPreferences.Editor e = prefs(c).edit().putString(key, value);
        for (Installation d : Installation.values()) e.remove(key + "." + d.id);
        e.apply();
    }

    private static String perDistribution(Context c, String key, Installation d, String fallback) {
        SharedPreferences p = prefs(c);
        return p.getString(key + "." + d.id, p.getString(key, fallback));
    }

    /** Empty: session.sh takes the layout from the distribution's locale. */
    static String xkbLayout(Context c) {
        return prefs(c).getString("xkb_layout", "");
    }

    static String geometry(Context c) {
        return prefs(c).getString("geometry", "1920x1080");
    }

    // Audio input (AudioInput, AudioInputActivity).

    static boolean audioInput(Context c) {
        return prefs(c).getBoolean("audio_input", false);
    }

    /** AudioInput.key of the chosen input device; empty for the system default. */
    static String audioInputDevice(Context c) {
        return prefs(c).getString("audio_input_device", "");
    }

    /** The chosen device's name, shown while it is not connected. */
    static String audioInputDeviceName(Context c) {
        return prefs(c).getString("audio_input_device_name", "");
    }

    /** A MediaRecorder.AudioSource value. */
    static int audioInputSource(Context c) {
        return prefs(c).getInt("audio_input_source", android.media.MediaRecorder.AudioSource.MIC);
    }

    static boolean audioInputStereo(Context c) {
        return prefs(c).getBoolean("audio_input_stereo", false);
    }
}
