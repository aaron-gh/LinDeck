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

    static void setRemaps(Context c, SparseIntArray map) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < map.size(); i++) {
            if (sb.length() > 0) sb.append(',');
            sb.append(map.keyAt(i)).append(':').append(map.valueAt(i));
        }
        prefs(c).edit().putString(REMAPS, sb.toString()).apply();
        remapCache = map.clone();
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

    static void setCaptureEnabled(Context c, boolean on) {
        prefs(c).edit().putBoolean("capture", on).apply();
        SandFlyKeys.update();
    }

    /** Session type: true for console mode (Fenrir on a shell), false for the desktop. */
    static boolean console(Context c) {
        return "console".equals(prefs(c).getString("session_type", "desktop"));
    }

    /** Desktop IDs in desktops.sh, with the program that shows each is installed. */
    static final String[] DESKTOPS = {"mate", "xfce", "lxqt", "i3", "gnome", "kde"};
    static final String[] DESKTOP_BINARIES = {"mate-session", "startxfce4", "startlxqt", "i3", "gnome-session",
            "startplasma-x11"};

    static Distribution distribution(Context c) {
        return Distribution.of(prefs(c).getString("distribution", Distribution.DEBIAN.id));
    }

    static void setDistribution(Context c, Distribution d) {
        prefs(c).edit().putString("distribution", d.id).apply();
    }

    /** The chosen desktop; MATE when the chosen distribution doesn't have it. */
    static String desktop(Context c) {
        String desktop = prefs(c).getString("desktop", "mate");
        return distribution(c).hasDesktop(desktop) ? desktop : "mate";
    }

    static String screenReader(Context c) {
        return prefs(c).getString("screen_reader", "linda");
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
