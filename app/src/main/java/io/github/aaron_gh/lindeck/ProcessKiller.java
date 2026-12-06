package io.github.aaron_gh.lindeck;

import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

/**
 * Ends the session's processes. Daemons in the distribution leave proot's process tree, so this
 * signals every process with the app's UID except the app process itself.
 */
final class ProcessKiller {
    private ProcessKiller() {
    }

    static void killAll() {
        signalAll(OsConstants.SIGTERM);
        for (int i = 0; i < 30 && !others().isEmpty(); i++) {
            try {
                Thread.sleep(100);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        signalAll(OsConstants.SIGKILL);
    }

    private static void signalAll(int signal) {
        for (int pid : others()) {
            try {
                Os.kill(pid, signal);
            } catch (ErrnoException ignored) {
            }
        }
    }

    private static List<Integer> others() {
        List<Integer> out = new ArrayList<>();
        int me = android.os.Process.myPid();
        int uid = android.os.Process.myUid();
        File[] entries = new File("/proc").listFiles();
        if (entries == null) return out;
        for (File f : entries) {
            int pid;
            try {
                pid = Integer.parseInt(f.getName());
            } catch (NumberFormatException e) {
                continue;
            }
            if (pid == me) continue;
            try {
                for (String line : Files.readAllLines(new File(f, "status").toPath())) {
                    if (line.startsWith("Uid:")) {
                        String[] parts = line.substring(4).trim().split("\\s+");
                        if (Integer.parseInt(parts[0]) == uid) out.add(pid);
                        break;
                    }
                }
            } catch (IOException | RuntimeException ignored) {
            }
        }
        return out;
    }
}
