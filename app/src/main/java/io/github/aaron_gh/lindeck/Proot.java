package io.github.aaron_gh.lindeck;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Builds and runs proot command lines for the installed distribution. */
final class Proot {
    static final String GUEST_PATH = "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin";
    /** Guest path of the x86_64 translator; proot starts x86_64 ELF files through it. */
    static final String BOX64 = "/usr/bin/box64";

    /** Android's shared storage of the current user. */
    static final String SHARED_STORAGE = "/storage/emulated/0";

    private final Paths paths;
    /** The installation's gVisor sandbox (hybrid and gVisor installations); null for proot. */
    final GVisor gvisor;

    Proot(Paths paths) {
        this.paths = paths;
        gvisor = GVisor.of(paths);
    }

    /**
     * @param asRoot fake root (for apt); otherwise uid/gid 1000 ("user").
     * @param env extra guest environment variables.
     */
    ProcessBuilder command(boolean asRoot, Map<String, String> env, String... argv) {
        return command(asRoot, fakeIds(), env, argv);
    }

    /** [fakeUserIds]: for a user command, fake UID 1000 as before (see {@link #fakeIds}). */
    ProcessBuilder command(boolean asRoot, boolean fakeUserIds, Map<String, String> env, String... argv) {
        if (gvisor != null && gvisor.runsInSandbox(asRoot)) {
            try {
                gvisor.ensureStarted();
            } catch (IOException | InterruptedException e) {
                Log.line("gVisor sandbox: " + e.getMessage());
                return new ProcessBuilder("/system/bin/sh", "-c", "echo 'The gVisor sandbox did not start.' >&2; exit 125")
                        .redirectErrorStream(true);
            }
            return gvisor.command(asRoot, env, argv);
        }
        paths.prootTmp.mkdirs();
        paths.run.mkdirs();
        List<String> cmd = new ArrayList<>();
        cmd.add(paths.nativeLibDir + "/libproot.so");
        cmd.add("--kill-on-exit");
        cmd.add("--link2symlink");
        cmd.add("--sysvipc");
        cmd.add("--kernel-release=6.6.0-lindeck");
        // User sessions run with the app's real UID, which /etc/passwd names "user" (see
        // matchUserToAppUid): faking IDs (--change-id) makes proot stop every fstat, stat, sendmsg and
        // getuid, which every D-Bus and AT-SPI message passes through.
        if (asRoot) cmd.add("--root-id");
        else if (fakeUserIds) cmd.add("--change-id=1000:1000");
        // Android's seccomp policy rejects setuid(2) and its family; programs that drop to the IDs
        // they already have (the X server before it runs xkbcomp) need them to succeed.
        else cmd.add("--ignore-setid");
        cmd.add("--rootfs=" + paths.rootfs.getAbsolutePath());
        cmd.add("--cwd=" + (asRoot ? "/root" : "/home/user"));
        bind(cmd, "/dev");
        bind(cmd, "/proc");
        bind(cmd, "/sys");
        bind(cmd, "/dev/urandom", "/dev/random");
        bind(cmd, new File(paths.rootfs, "tmp").getAbsolutePath(), "/dev/shm");
        bind(cmd, paths.run.getAbsolutePath(), "/run/lindeck");
        // Hybrid layout: the gVisor sandbox's system bus is the session's.
        if (gvisor != null && gvisor.hybrid() && gvisor.systemBusSocket().exists()) {
            bind(cmd, gvisor.systemBusSocket().getAbsolutePath(), "/run/dbus/system_bus_socket");
        }
        // Game controllers (Gamepads, lindeck-evdev.c); Android's own /dev/input can't be read.
        File input = new File(paths.run, "input");
        input.mkdirs();
        bind(cmd, input.getAbsolutePath(), "/dev/input");
        // LinDeck's seat for Wayland desktops (VirtualSeat): the display's /dev/dri, and the sysfs
        // folders and udev data of the display and input devices. Android doesn't let /sys/class
        // and /sys/dev/char be listed; these show LinDeck's devices only.
        VirtualSeat.prepare(paths);
        File seat = new File(paths.run, "seat");
        bind(cmd, new File(seat, "dri").getAbsolutePath(), "/dev/dri");
        bind(cmd, new File(seat, "devices").getAbsolutePath(), "/sys/devices/lindeck");
        bind(cmd, new File(seat, "virtual-input").getAbsolutePath(), "/sys/devices/virtual/input");
        bind(cmd, new File(seat, "class/drm").getAbsolutePath(), "/sys/class/drm");
        bind(cmd, new File(seat, "class/input").getAbsolutePath(), "/sys/class/input");
        bind(cmd, new File(seat, "dev/char").getAbsolutePath(), "/sys/dev/char");
        bind(cmd, new File(seat, "udev").getAbsolutePath(), "/run/udev");
        // Android's /dev/bus/usb can't be read; BRLTTY finds a lent USB braille display here.
        paths.usbDevices.mkdirs();
        bind(cmd, paths.usbDevices.getAbsolutePath(), "/dev/bus/usb");
        // libpci ends the whole program when it can't list /sys/bus/pci/devices, which Android
        // doesn't let apps list (Chromium's GPU information, Steam's web helper): an empty folder.
        if (new File("/sys/bus/pci").listFiles() == null) {
            File pci = new File(paths.run, "pci");
            new File(pci, "devices").mkdirs();
            bind(cmd, pci.getAbsolutePath(), "/sys/bus/pci");
        } else if (new File("/sys/bus/pci/devices").listFiles() == null) {
            File pci = new File(paths.run, "pci");
            new File(pci, "devices").mkdirs();
            bind(cmd, new File(pci, "devices").getAbsolutePath(), "/sys/bus/pci/devices");
        }
        for (String name : FakeProc.NAMES) {
            File fake = new File(paths.fakeProc, name.replace('/', '_'));
            if (fake.isFile()) bind(cmd, fake.getAbsolutePath(), "/proc/" + name);
        }
        // Device storage, with All files access: each volume at its Android path (/storage/emulated/0,
        // /storage/XXXX-XXXX), and shared storage at /sdcard. Apps can't list /storage itself.
        if (storageAccess()) {
            for (File volume : paths.storageVolumes()) {
                // Mount points in the distribution, so that /storage lists the volumes. Folders that
                // proot made for a bind have no permissions.
                File d = paths.rootfs;
                for (String part : volume.getAbsolutePath().substring(1).split("/")) {
                    d = new File(d, part);
                    d.mkdir();
                    d.setReadable(true, false);
                    d.setWritable(true, true);
                    d.setExecutable(true, false);
                }
                bind(cmd, volume.getAbsolutePath());
            }
            bind(cmd, SHARED_STORAGE, "/sdcard");
        }

        cmd.add("/usr/bin/env");
        cmd.add("-i");
        cmd.add("PATH=" + GUEST_PATH);
        cmd.add("HOME=" + (asRoot ? "/root" : "/home/user"));
        cmd.add("TERM=xterm-256color");
        cmd.add("LANG=C.UTF-8");
        cmd.add("TMPDIR=/tmp");
        if (env != null) {
            for (Map.Entry<String, String> e : env.entrySet()) cmd.add(e.getKey() + "=" + e.getValue());
        }
        for (String a : argv) cmd.add(a);

        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.redirectErrorStream(true);
        Map<String, String> host = pb.environment();
        host.clear();
        host.put("PATH", "/system/bin");
        host.put("PROOT_LOADER", paths.nativeLibDir + "/libproot-loader.so");
        host.put("PROOT_TMP_DIR", paths.prootTmp.getAbsolutePath());
        host.put("ANDROID_ROOT", "/system");
        host.put("ANDROID_DATA", "/data");
        // x86_64 programs run through box64 when it is installed (patches/0003).
        host.put("PROOT_X86_64_RUNNER", BOX64);
        // Socket messages (D-Bus, X, PulseAudio, browser IPC) run without stopping in the tracer
        // (patches/0002). Test switch: files/run/proot-socket-traps keeps them traced.
        if (!asRoot && !new File(paths.run, "proot-socket-traps").exists()) {
            host.put("PROOT_NO_SOCKET_TRAPS", "1");
        }
        // Test switch: files/run/proot-log-sigsys logs every seccomp SIGSYS (patches/0016).
        if (BuildConfig.DEBUG && new File(paths.run, "proot-log-sigsys").exists()) {
            host.put("PROOT_LOG_SIGSYS", "1");
        }
        if (BuildConfig.DEBUG && new File(paths.run, "proot-no-sigsys-restore").exists()) {
            host.put("PROOT_NO_SIGSYS_RESTORE", "1");
        }
        return pb;
    }

    /** All files access, which Linux programs need to use device storage. */
    static boolean storageAccess() {
        return android.os.Environment.isExternalStorageManager();
    }

    private static void bind(List<String> cmd, String host) {
        cmd.add("--bind=" + host);
    }

    private static void bind(List<String> cmd, String host, String guest) {
        cmd.add("--bind=" + host + ":" + guest);
    }

    /** Test switch: while files/run/proot-fake-ids exists, user sessions fake UID 1000 as before. */
    boolean fakeIds() {
        return new File(paths.run, "proot-fake-ids").exists();
    }

    /**
     * Gives the distribution's "user" account the app's UID and GID, the IDs user sessions run with.
     * Files on disk already belong to that UID.
     */
    void matchUserToAppUid() throws IOException {
        int uid = fakeIds() ? 1000 : android.os.Process.myUid();
        int gid = fakeIds() ? 1000 : android.system.Os.getgid();
        rewrite(new File(paths.rootfs, "etc/passwd"), "user:x:", parts -> {
            parts[2] = String.valueOf(uid);
            parts[3] = String.valueOf(gid);
        });
        rewrite(new File(paths.rootfs, "etc/group"), "user:x:", parts -> parts[2] = String.valueOf(gid));
    }

    private interface Fields {
        void change(String[] parts);
    }

    private static void rewrite(File f, String prefix, Fields change) throws IOException {
        if (!f.isFile()) return;
        java.util.List<String> lines = java.nio.file.Files.readAllLines(f.toPath(), StandardCharsets.UTF_8);
        boolean changed = false;
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            if (!line.startsWith(prefix)) continue;
            String[] parts = line.split(":", -1);
            String before = String.join(":", parts);
            change.change(parts);
            String after = String.join(":", parts);
            if (!after.equals(before)) {
                lines.set(i, after);
                changed = true;
            }
        }
        if (changed) java.nio.file.Files.write(f.toPath(), lines, StandardCharsets.UTF_8);
    }

    /** Runs a command to completion, sending each output line to the log. Returns the exit status. */
    int run(boolean asRoot, Map<String, String> env, String... argv) throws IOException, InterruptedException {
        return run(asRoot, false, env, argv);
    }

    /**
     * As {@link #run(boolean, Map, String...)}; [fastCpus]: on the fast CPUs only. For one-at-a-time
     * work such as package installs, where the program and proot's tracer take turns.
     */
    int run(boolean asRoot, boolean fastCpus, Map<String, String> env, String... argv)
            throws IOException, InterruptedException {
        ProcessBuilder pb = command(asRoot, env, argv);
        String mask = fastCpus ? fastCpuMask() : null;
        if (mask != null) {
            pb.command().add(0, mask);
            pb.command().add(0, "/system/bin/taskset");
        }
        Process p = pb.start();
        pump(p, "");
        return p.waitFor();
    }

    /**
     * The CPUs with at least 70% of the highest capacity, as a taskset mask in hex, when that is not
     * every CPU, as fast-cpus.sh finds them; null otherwise.
     */
    static String fastCpuMask() {
        File[] cpus = new File("/sys/devices/system/cpu").listFiles((d, n) -> n.matches("cpu[0-9]+"));
        if (cpus == null || cpus.length == 0 || cpus.length > 63) return null;
        long[] capacity = new long[cpus.length];
        int[] index = new int[cpus.length];
        long max = 0;
        try {
            for (int i = 0; i < cpus.length; i++) {
                index[i] = Integer.parseInt(cpus[i].getName().substring(3));
                capacity[i] = Long.parseLong(new String(java.nio.file.Files.readAllBytes(
                        new File(cpus[i], "cpu_capacity").toPath()), StandardCharsets.US_ASCII).trim());
                max = Math.max(max, capacity[i]);
            }
        } catch (IOException | NumberFormatException e) {
            return null;
        }
        long mask = 0;
        int fast = 0;
        for (int i = 0; i < cpus.length; i++) {
            if (capacity[i] * 10 >= max * 7) {
                mask |= 1L << index[i];
                fast++;
            }
        }
        return fast == cpus.length ? null : Long.toHexString(mask);
    }

    /** Copies a process's output to the log on the calling thread until it closes. */
    static void pump(Process p, String prefix) {
        try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                if (!Jobs.consume(line)) Log.line(prefix + line);
            }
        } catch (IOException ignored) {
        }
    }

    static Thread pumpAsync(Process p, String prefix) {
        Thread t = new Thread(() -> pump(p, prefix), "pump " + prefix);
        t.setDaemon(true);
        t.start();
        return t;
    }
}
