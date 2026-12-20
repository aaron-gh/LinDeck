package io.github.aaron_gh.lindeck;

import android.content.Context;
import android.os.SystemClock;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.io.Writer;

/**
 * Key log, on while files/run/key-log exists: each hardware key LinDeck receives, what the key
 * engine does with it, and the keys and text sent to the session, to files/run/key-log-android.txt.
 * Times are SystemClock.uptimeMillis, the clock keyinject.py's log (key-log-x.txt) uses.
 */
final class KeyLog {
    private static File flag;
    private static File out;
    private static Writer writer;
    private static long checkedAt = -1;
    private static boolean on;

    private KeyLog() {
    }

    static synchronized void init(Context c) {
        if (flag != null) return;
        File run = new File(c.getFilesDir(), "run");
        flag = new File(run, "key-log");
        out = new File(run, "key-log-android.txt");
    }

    /** Whether the log is on; the flag file is looked at once a second at most. */
    static synchronized boolean on() {
        if (flag == null) return false;
        long now = SystemClock.uptimeMillis();
        if (checkedAt < 0 || now - checkedAt > 1000) {
            checkedAt = now;
            on = flag.exists();
            if (!on && writer != null) {
                try {
                    writer.close();
                } catch (IOException ignored) {
                }
                writer = null;
            }
        }
        return on;
    }

    static synchronized void line(String text) {
        if (!on()) return;
        try {
            if (writer == null) writer = new FileWriter(out, true);
            writer.write(SystemClock.uptimeMillis() + " " + text + "\n");
            writer.flush();
        } catch (IOException e) {
            writer = null;
        }
    }

    static String key(int evdev) {
        return evdev + " " + KeyCodes.name(evdev);
    }
}
