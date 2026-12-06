package io.github.aaron_gh.lindeck;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * Replacement /proc files. Android's SELinux policy denies apps read access to these; programs in the
 * distribution (top, apt, Python's os module, GLib) fail or warn without them.
 */
final class FakeProc {
    static final String[] NAMES = {"loadavg", "stat", "uptime", "version", "vmstat", "sys/kernel/cap_last_cap",
            "sys/fs/inotify/max_user_watches"};

    private FakeProc() {
    }

    static void write(File dir) throws IOException {
        dir.mkdirs();
        int cpus = Runtime.getRuntime().availableProcessors();
        for (String name : NAMES) {
            File real = new File("/proc/" + name);
            File fake = new File(dir, name.replace('/', '_'));
            if (readable(real)) {
                fake.delete();
                continue;
            }
            String text;
            switch (name) {
                case "loadavg":
                    text = "0.12 0.07 0.02 2/165 765\n";
                    break;
                case "stat": {
                    StringBuilder sb = new StringBuilder("cpu  1957 0 2877 93280 262 342 254 87 0 0\n");
                    for (int i = 0; i < cpus; i++) sb.append("cpu").append(i).append(" 31 0 37 10411 23 31 24 1 0 0\n");
                    sb.append("intr 63361 0 0 0\nctxt 38014093\nbtime 1694292441\nprocesses 26442\n")
                            .append("procs_running 1\nprocs_blocked 0\nsoftirq 75663 0 5903 6 25375 10774 0 243 11685 0 21677\n");
                    text = sb.toString();
                    break;
                }
                case "uptime":
                    text = "284684.56 513853.46\n";
                    break;
                case "version":
                    text = "Linux version 6.6.0-lindeck (lindeck@localhost) (clang) #1 SMP PREEMPT\n";
                    break;
                case "vmstat":
                    text = "nr_free_pages 1743136\nnr_zone_inactive_anon 179281\nnr_zone_active_anon 7183\n"
                            + "nr_zone_inactive_file 22858\nnr_zone_active_file 51328\nnr_zone_unevictable 642\n"
                            + "nr_mlock 0\npgpgin 198292\npgpgout 0\npswpin 0\npswpout 0\npgfault 37291463\n";
                    break;
                case "sys/kernel/cap_last_cap":
                    text = "40\n";
                    break;
                default:
                    text = "524288\n";
                    break;
            }
            try (FileOutputStream out = new FileOutputStream(fake)) {
                out.write(text.getBytes(StandardCharsets.US_ASCII));
            }
        }
    }

    private static boolean readable(File f) {
        try (FileInputStream in = new FileInputStream(f)) {
            return in.read() >= 0;
        } catch (IOException e) {
            return false;
        }
    }
}
