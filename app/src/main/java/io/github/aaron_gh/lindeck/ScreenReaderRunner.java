package io.github.aaron_gh.lindeck;

import android.os.SystemClock;
import android.system.ErrnoException;
import android.system.Os;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Runs the screen reader in its own proot instance (screenreader.sh), so that its system calls
 * do not wait behind those of applications in the session's proot. Started once the session is up;
 * started again when the LINDA wrapper inside the session asks through the control FIFO
 * (/run/lindeck/control: "screen-reader linda[\targ...]").
 */
final class ScreenReaderRunner {
    /** Requests this soon after LinDeck started the screen reader repeat it (LINDA's autostart entry). */
    private static final long DUPLICATE_MS = 30_000;

    private final Proot proot;
    private final File control;
    private volatile boolean running;
    private volatile long startedAt;

    ScreenReaderRunner(Proot proot, Paths paths) {
        this.proot = proot;
        this.control = new File(paths.run, "control");
    }

    /** Starts the screen reader ("linda", "orca", "cthulhu"; "none" starts nothing) and listens for requests. */
    void start(String reader) {
        running = true;
        control.delete();
        try {
            Os.mkfifo(control.getAbsolutePath(), 0600);
        } catch (ErrnoException e) {
            Log.line("Screen reader control FIFO: " + e.getMessage());
        }
        Thread t = new Thread(this::listen, "screen reader control");
        t.setDaemon(true);
        t.start();
        if (!"none".equals(reader)) launch(reader, new ArrayList<>());
    }

    void stop() {
        running = false;
        // Unblocks the reader thread's open(); fails at once when no thread is waiting.
        try {
            java.io.FileDescriptor fd = Os.open(control.getAbsolutePath(),
                    android.system.OsConstants.O_WRONLY | android.system.OsConstants.O_NONBLOCK, 0);
            Os.close(fd);
        } catch (ErrnoException ignored) {
        }
        control.delete();
    }

    private void listen() {
        while (running) {
            try (BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(control),
                    StandardCharsets.UTF_8))) {
                String line;
                while ((line = r.readLine()) != null) handle(line);
            } catch (IOException e) {
                if (!running) return;
                SystemClock.sleep(500);
            }
        }
    }

    private void handle(String line) {
        if (!running || !line.startsWith("screen-reader ")) return;
        String[] parts = line.substring("screen-reader ".length()).split("\t");
        if (SystemClock.elapsedRealtime() - startedAt < DUPLICATE_MS && parts.length == 1) {
            Log.line("Screen reader already starting");
            return;
        }
        launch(parts[0], new ArrayList<>(Arrays.asList(parts).subList(1, parts.length)));
    }

    private synchronized void launch(String reader, List<String> args) {
        startedAt = SystemClock.elapsedRealtime();
        List<String> argv = new ArrayList<>(Arrays.asList("/bin/bash", "/run/lindeck/distro/screenreader.sh", reader));
        argv.addAll(args);
        try {
            Process p = proot.command(false, null, argv.toArray(new String[0])).start();
            Proot.pumpAsync(p, "screen reader: ");
            Log.line("Screen reader started: " + reader);
        } catch (IOException e) {
            Log.line("Screen reader failed to start: " + e.getMessage());
        }
    }
}
