package io.github.aaron_gh.lindeck;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.io.Writer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/** Session and installer output: kept in memory for the UI and appended to logs/lindeck.log. */
final class Log {
    interface Listener {
        void onLine(String line);
    }

    private static final int KEEP = 400;
    private static final ArrayDeque<String> lines = new ArrayDeque<>();
    private static final List<Listener> listeners = new CopyOnWriteArrayList<>();
    private static Writer file;
    /** Number of lines written since the app started. */
    private static long count;

    /** The kept lines; first is the sequence number of the first, counted from 0 at app start. */
    static final class Tail {
        final long first;
        final List<String> lines;

        Tail(long first, List<String> lines) {
            this.first = first;
            this.lines = lines;
        }
    }

    private Log() {
    }

    static synchronized void open(File dir) {
        if (file != null) return;
        dir.mkdirs();
        try {
            file = new FileWriter(new File(dir, "lindeck.log"), true);
        } catch (IOException e) {
            android.util.Log.w("LinDeck", "log file", e);
        }
    }

    static void line(String text) {
        android.util.Log.i("LinDeck", text);
        synchronized (Log.class) {
            lines.addLast(text);
            count++;
            while (lines.size() > KEEP) lines.removeFirst();
            if (file != null) {
                try {
                    file.write(text);
                    file.write('\n');
                    file.flush();
                } catch (IOException ignored) {
                }
            }
        }
        for (Listener l : listeners) l.onLine(text);
    }

    static synchronized List<String> snapshot() {
        return new ArrayList<>(lines);
    }

    static synchronized Tail tail() {
        return new Tail(count - lines.size(), new ArrayList<>(lines));
    }

    static void addListener(Listener l) {
        listeners.add(l);
    }

    static void removeListener(Listener l) {
        listeners.remove(l);
    }
}
