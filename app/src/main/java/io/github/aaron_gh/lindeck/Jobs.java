package io.github.aaron_gh.lindeck;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.widget.Button;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Tasks that take time: installs, builds, package operations, downloads. JobsView shows them with a
 * progress bar, and {@link #button} disables the button that started one until it ends. A job's
 * progress comes from its thread's script output ({@link #consume}) or from {@link #within}.
 * Listeners run on the main thread.
 */
final class Jobs {
    interface Listener {
        void onJobsChanged();
    }

    static final class Job {
        final int id;
        /** What the job does, such as "install" or "software:install:firefox"; buttons find their job by it. */
        final String key;
        /** "Installing Braille Display Support": the button's text while the job runs. */
        final String title;
        /** The message when the job succeeds; empty for none. The job's work may change it. */
        volatile String doneText;
        volatile boolean queued = true;
        volatile String step = "";
        /** Step stepIndex of steps; steps is 0 when the job has no counted steps. */
        volatile int stepIndex;
        volatile int steps;
        /** Steps before the script's own: a script's step I of N is step stepOffset + I of stepOffset + N. */
        volatile int stepOffset;
        /** Progress within the step, 0 to 1, or -1 when unknown. */
        volatile double within = -1;
        volatile boolean canceled;
        /** The message when the job ended; null while it runs. */
        volatile String result;
        volatile boolean failed;

        Job(int id, String key, String title, String doneText) {
            this.id = id;
            this.key = key;
            this.title = title;
            this.doneText = doneText == null ? "" : doneText;
        }

        boolean finished() {
            return result != null;
        }

        /** Overall progress, 0 to 1, or -1 when unknown. */
        double fraction() {
            int n = steps;
            if (n > 0) return Math.min(1, (Math.max(0, stepIndex - 1) + Math.max(0, within)) / n);
            return within;
        }
    }

    private static final List<Job> jobs = new CopyOnWriteArrayList<>();
    private static final List<Listener> listeners = new CopyOnWriteArrayList<>();
    private static final ThreadLocal<Job> current = new ThreadLocal<>();
    private static final AtomicInteger ids = new AtomicInteger();
    private static final AtomicBoolean notifyPending = new AtomicBoolean();
    private static Handler main;
    private static Context app;

    private Jobs() {
    }

    static void init(Context c) {
        app = c.getApplicationContext();
        main = new Handler(Looper.getMainLooper());
    }

    /** A new job, waiting to run. The messages of ended jobs are removed. */
    static Job add(String key, String title, String doneText) {
        jobs.removeIf(Job::finished);
        Job j = new Job(ids.incrementAndGet(), key, title, doneText);
        jobs.add(j);
        changed();
        return j;
    }

    static Job get(int id) {
        for (Job j : jobs) if (j.id == id) return j;
        return null;
    }

    /** The job with this key that hasn't ended, or null. */
    static Job active(String key) {
        for (Job j : jobs) if (!j.finished() && j.key.equals(key)) return j;
        return null;
    }

    static List<Job> all() {
        return new ArrayList<>(jobs);
    }

    /** The job runs on the calling thread from now on. */
    static void begin(Job j) {
        j.queued = false;
        j.step = "";
        j.within = -1;
        current.set(j);
        changed();
    }

    static Job current() {
        return current.get();
    }

    static void step(Job j, String text) {
        j.step = text;
        j.within = -1;
        changed();
    }

    static void step(Job j, int index, int count, String text) {
        j.stepIndex = index;
        j.steps = count;
        step(j, text);
    }

    /** Progress within the job's step; it doesn't go back within a step. */
    static void within(Job j, double fraction) {
        if (j == null || fraction <= j.within) return;
        // Changes below 0.2% don't redraw.
        boolean visible = fraction - j.within >= 0.002 || fraction >= 1;
        j.within = Math.min(1, fraction);
        if (visible) changed();
    }

    static void cancel(Job j) {
        if (j != null && !j.finished()) j.canceled = true;
    }

    /**
     * Ends a job. Its message: doneText, or failedText (null: "TITLE failed"), or "TITLE canceled".
     * A job without a message is removed.
     */
    static void finish(Job j, boolean ok, String failedText) {
        if (j == null || j.finished()) return;
        if (current.get() == j) current.remove();
        j.failed = !ok;
        j.result = j.canceled ? app.getString(R.string.job_canceled, j.title)
                : ok ? j.doneText
                : failedText != null ? failedText : app.getString(R.string.job_failed, j.title);
        if (j.result.isEmpty()) jobs.remove(j);
        changed();
    }

    /**
     * A line of output of the current thread's job: step markers and package manager progress
     * update it. Returns true for lines that stay out of the log.
     */
    static boolean consume(String line) {
        Job j = current.get();
        Progress.Step s = Progress.step(line);
        if (s != null) {
            Log.line("== " + s.text);
            if (j != null) step(j, j.stepOffset + s.index, j.stepOffset + s.count, s.text);
            return true;
        }
        double p = Progress.within(line);
        if (p >= 0) within(j, p);
        return Progress.hidden(line);
    }

    /** Shows a button's job: its title, disabled, while it runs; otherwise idleText and enabled as given. */
    static void button(Button b, String key, CharSequence idleText, boolean enabled) {
        Job j = active(key);
        b.setText(j != null ? j.title : idleText);
        b.setEnabled(j == null && enabled);
    }

    static void addListener(Listener l) {
        listeners.add(l);
    }

    static void removeListener(Listener l) {
        listeners.remove(l);
    }

    private static void changed() {
        if (main == null || !notifyPending.compareAndSet(false, true)) return;
        main.post(() -> {
            notifyPending.set(false);
            for (Listener l : listeners) l.onJobsChanged();
        });
    }
}
