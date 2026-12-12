package io.github.aaron_gh.lindeck;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The gVisor sandbox of a hybrid or gVisor installation (see {@link SandboxMode}): runsc and the
 * Sentry from nativeLibraryDir, built by native/gvisor. One sandbox per installation, started when
 * a command or session needs it and stopped when the session ends or LinDeck goes idle. Its init is
 * systemd once the distribution has it (an idle process before, during the first setup); on NixOS,
 * NixOS's init, which makes /etc and the users and then starts systemd.
 *
 * <p>Commands that run in it go through runsc exec. In a hybrid installation only root commands
 * (setup, package installs, the root helper, Terminal) do, so that file owners in the root file
 * system are real; the desktop session runs under proot with the sandbox's system bus
 * ({@link #systemBusSocket}).
 */
final class GVisor {
    private static final String[] CAPS = {
        "CAP_CHOWN", "CAP_DAC_OVERRIDE", "CAP_DAC_READ_SEARCH", "CAP_FOWNER", "CAP_FSETID", "CAP_KILL",
        "CAP_SETGID", "CAP_SETUID", "CAP_SETPCAP", "CAP_LINUX_IMMUTABLE", "CAP_NET_BIND_SERVICE",
        "CAP_NET_BROADCAST", "CAP_NET_ADMIN", "CAP_IPC_LOCK", "CAP_IPC_OWNER", "CAP_SYS_CHROOT",
        "CAP_SYS_PTRACE", "CAP_SYS_ADMIN", "CAP_SYS_NICE", "CAP_SYS_RESOURCE", "CAP_SYS_TIME",
        "CAP_SYS_TTY_CONFIG", "CAP_MKNOD", "CAP_LEASE", "CAP_AUDIT_WRITE", "CAP_SETFCAP", "CAP_SYSLOG",
    };
    private static final Map<String, GVisor> SANDBOXES = new HashMap<>();

    final Installation installation;
    private final Paths paths;
    /** Container ID in runsc's state folder. */
    private final String id;
    private Process sandbox;
    private boolean systemdInit;

    private GVisor(Paths paths) {
        this.paths = paths;
        installation = paths.distribution;
        id = "lindeck-" + installation.id;
    }

    /** The installation's sandbox; null for proot installations. */
    static synchronized GVisor of(Paths paths) {
        if (!paths.distribution.sandboxed()) return null;
        return SANDBOXES.computeIfAbsent(paths.distribution.id, k -> new GVisor(paths));
    }

    /** Stops every sandbox: LinDeck has nothing running. */
    static void stopAll() {
        List<GVisor> all;
        synchronized (GVisor.class) {
            all = new ArrayList<>(SANDBOXES.values());
        }
        for (GVisor g : all) g.stop();
    }

    boolean hybrid() {
        return installation.mode == SandboxMode.HYBRID;
    }

    /** Whether a command (as root or as the user) runs in the sandbox rather than under proot. */
    boolean runsInSandbox(boolean asRoot) {
        return installation.mode == SandboxMode.GVISOR || asRoot;
    }

    synchronized boolean running() {
        return sandbox != null && sandbox.isAlive();
    }

    private boolean nixos() {
        return installation.distribution == Distribution.NIXOS;
    }

    private boolean hasSystemd() {
        return nixos() || new File(paths.rootfs, "usr/lib/systemd/systemd").exists()
                || new File(paths.rootfs, "lib/systemd/systemd").exists();
    }

    /**
     * NixOS's init: the system profile's, which nixos-rebuild switch changes, or the image's
     * /sbin/init before the first start has made the profile.
     */
    private String nixosInit() {
        return java.nio.file.Files.isSymbolicLink(new File(paths.rootfs, "nix/var/nix/profiles/system").toPath())
                ? "/nix/var/nix/profiles/system/init" : "/sbin/init";
    }

    /** The PATH of the sandbox's processes. */
    String guestPath() {
        // NixOS: setuid wrappers, the user's packages (users.users.user.packages), the system's.
        return nixos() ? "/run/wrappers/bin:/etc/profiles/per-user/user/bin:/run/current-system/sw/bin:"
                + "/run/current-system/sw/sbin:" + Proot.GUEST_PATH : Proot.GUEST_PATH;
    }

    /**
     * The IDs of the groups the user is a member of in commands (administrator, audio and video): from
     * the distribution's /etc/group, or Debian's IDs.
     */
    private List<String> userGroups() {
        List<String> out = new ArrayList<>();
        try {
            for (String line : java.nio.file.Files.readAllLines(new File(paths.rootfs, "etc/group").toPath(),
                    StandardCharsets.UTF_8)) {
                String[] f = line.split(":", -1);
                if (f.length >= 3 && java.util.Arrays.asList("sudo", "wheel", "audio", "video").contains(f[0])) {
                    out.add(f[2]);
                }
            }
        } catch (IOException ignored) {
        }
        if (out.isEmpty()) out.addAll(java.util.Arrays.asList("27", "29", "44")); // sudo, audio, video
        return out;
    }

    /** Starts the sandbox if it isn't running. */
    synchronized void ensureStarted() throws IOException, InterruptedException {
        if (!running()) start();
    }

    /** For a session: the sandbox with systemd as init (restarted if it began without it). */
    synchronized void startForSession() throws IOException, InterruptedException {
        if (running() && !systemdInit && hasSystemd()) stop();
        ensureStarted();
        if (hybrid()) {
            // systemctl in the desktop (proot) checks for this folder; the sandbox has its own /run.
            new File(paths.rootfs, "run/systemd/system").mkdirs();
            // systemd creates the system bus socket that proot binds.
            for (int i = 0; i < 100 && !systemBusSocket().exists(); i++) Thread.sleep(100);
            if (!systemBusSocket().exists()) Log.line("gVisor: the system bus socket is missing");
        }
    }

    private String runsc() {
        return paths.nativeLibDir + "/librunsc.so";
    }

    private List<String> base() {
        List<String> cmd = new ArrayList<>();
        cmd.add(runsc());
        cmd.add("--root=" + new File(paths.files, "gvisor/state").getAbsolutePath());
        cmd.add("--debug-log=" + new File(paths.files, "gvisor/log").getAbsolutePath() + "/");
        for (String f : new String[]{"--network=host", "--ignore-cgroups",
                "--gofer-network-namespace=host", "--directfs=true", "--overlay2=none", "--platform=systrap",
                "--in-sandbox-cgroup=v2", "--allow-suid", "--host-uds=all", "--host-fifo=open",
                // LinDeck, proot (hybrid) and Android's file manager change the root file system too.
                "--file-access=shared"}) {
            cmd.add(f);
        }
        // Test switch (debug builds): extra runsc flags, separated by white space.
        for (String f : readTestFile("gvisor-flags").split("\\s+")) {
            if (!f.isEmpty()) cmd.add(f);
        }
        return cmd;
    }

    private String readTestFile(String name) {
        if (!BuildConfig.DEBUG) return "";
        try {
            return new String(java.nio.file.Files.readAllBytes(new File(paths.run, name).toPath()),
                    StandardCharsets.UTF_8).trim();
        } catch (IOException e) {
            return "";
        }
    }

    private void hostEnv(ProcessBuilder pb) {
        Map<String, String> env = pb.environment();
        env.clear();
        env.put("PATH", "/system/bin");
        // Android app process: no namespaces, chroot or ID changes (native/gvisor/SOURCES.md).
        env.put("RUNSC_NO_HOST_NS", "1");
        env.put("GVISOR_SIDECAR_BINARIES_DIR", paths.nativeLibDir);
        // The kernel's path (/data/data/...), which the Sentry compares with open files' paths.
        String rootfs = paths.rootfs.getAbsolutePath();
        try {
            rootfs = paths.rootfs.getCanonicalPath();
        } catch (IOException ignored) {
        }
        env.put("RUNSC_XATTR_OWNERS", rootfs);
        // Test switch (debug builds): extra environment (K=V lines), e.g. RUNSC_SYSTRAP_FASTPATH=always.
        for (String line : readTestFile("gvisor-env").split("\n")) {
            int eq = line.indexOf('=');
            if (eq > 0) env.put(line.substring(0, eq).trim(), line.substring(eq + 1).trim());
        }
    }

    private synchronized void start() throws IOException, InterruptedException {
        File bundle = new File(paths.files, "gvisor/bundle-" + installation.id);
        new File(paths.files, "gvisor/state").mkdirs();
        File logDir = new File(paths.files, "gvisor/log");
        logDir.mkdirs();
        deleteOldLogs(logDir);
        long startTime = System.currentTimeMillis();
        bundle.mkdirs();
        systemdInit = hasSystemd();
        try (FileOutputStream out = new FileOutputStream(new File(bundle, "config.json"))) {
            out.write(spec().toString(1).getBytes(StandardCharsets.UTF_8));
        } catch (JSONException e) {
            throw new IOException(e);
        }
        // Sandbox memory can't be shared with LinDeck's PulseAudio: audio goes through the socket.
        try (FileOutputStream out = new FileOutputStream(new File(paths.run, "gvisor-pulse.conf"))) {
            out.write(("default-server = unix:/run/lindeck/pulse.sock\nautospawn = no\n"
                    + "enable-shm = no\nenable-memfd = no\n").getBytes(StandardCharsets.UTF_8));
        }
        stopQuietly();
        systemBusSocket().delete();
        List<String> cmd = base();
        cmd.add("run");
        cmd.add("--bundle=" + bundle.getAbsolutePath());
        cmd.add(id);
        ProcessBuilder pb = new ProcessBuilder(cmd).redirectErrorStream(true);
        hostEnv(pb);
        sandbox = pb.start();
        Proot.pumpAsync(sandbox, "gvisor: ");
        // NixOS: running once its init has activated the system (/run/current-system), which the
        // first start, making /etc and the users, takes longer for, and systemd listens on the Nix
        // daemon's socket (which is on disk from the last start before).
        String[] ready = nixos() ? new String[]{"/bin/sh", "-c", "test -e /run/current-system -a -S /run/systemd/private"
                + " && systemctl is-active -q nix-daemon.socket"} : new String[]{"/bin/true"};
        for (int i = 0; i < (nixos() ? 1200 : 100); i++) {
            Process p = command(true, null, ready).redirectErrorStream(true).start();
            p.getInputStream().readAllBytes();
            if (p.waitFor() == 0) {
                Log.line("gVisor sandbox running (" + installation.label + (systemdInit ? ", systemd)" : ")"));
                return;
            }
            if (!sandbox.isAlive()) break;
            Thread.sleep(100);
        }
        stop();
        logStartFailure(logDir, startTime);
        throw new IOException("gVisor sandbox did not start");
    }

    /** runsc writes a log file for each start and command: those not written in the last day go. */
    private static void deleteOldLogs(File dir) {
        File[] files = dir.listFiles();
        if (files == null) return;
        long old = System.currentTimeMillis() - 24 * 60 * 60 * 1000L;
        for (File f : files) {
            if (f.isFile() && f.lastModified() < old) f.delete();
        }
    }

    /** The warnings and errors of this start's sandbox, gofer and runsc logs, for the Log tab. */
    private static void logStartFailure(File dir, long startTime) {
        File[] files = dir.listFiles((d, name) -> name.endsWith(".boot.txt") || name.endsWith(".gofer.txt")
                || name.endsWith(".run.txt"));
        if (files == null) return;
        for (File f : files) {
            if (f.lastModified() < startTime - 1000) continue;
            List<String> lines = new ArrayList<>();
            try {
                for (String line : java.nio.file.Files.readAllLines(f.toPath(), StandardCharsets.UTF_8)) {
                    // Everything but info lines (glog "I"): warnings, errors and a crash's output, such
                    // as "SIGSYS: bad system call" with the registers (x8 is the system call number).
                    if (!line.isEmpty() && !line.matches("^I\\d{4} .*")) lines.add(line);
                }
            } catch (IOException e) {
                continue;
            }
            String kind = f.getName().replaceAll("^.*\\.(boot|gofer|run)\\.txt$", "$1");
            for (String line : lines.subList(Math.max(0, lines.size() - 40), lines.size())) {
                Log.line("gVisor " + kind + ": " + line);
            }
        }
    }

    synchronized void stop() {
        if (sandbox == null) return;
        stopQuietly();
        sandbox.destroy();
        sandbox = null;
    }

    private void stopQuietly() {
        for (String[] a : new String[][]{{"kill", id, "KILL"}, {"delete", "-force", id}}) {
            List<String> cmd = base();
            for (String s : a) cmd.add(s);
            try {
                ProcessBuilder pb = new ProcessBuilder(cmd).redirectErrorStream(true);
                hostEnv(pb);
                Process p = pb.start();
                p.getInputStream().readAllBytes();
                p.waitFor();
            } catch (IOException | InterruptedException ignored) {
            }
        }
    }

    /** runsc exec of argv, as Proot.command would run it. */
    ProcessBuilder command(boolean asRoot, Map<String, String> env, String... argv) {
        List<String> cmd = base();
        cmd.add("exec");
        cmd.add("-user");
        cmd.add(asRoot ? "0:0" : android.os.Process.myUid() + ":" + android.system.Os.getgid());
        cmd.add("-cwd");
        cmd.add(asRoot ? "/root" : "/home/user");
        if (asRoot) {
            for (String c : CAPS) {
                cmd.add("-cap");
                cmd.add(c);
            }
        } else {
            for (String g : userGroups()) {
                cmd.add("-additional-gids");
                cmd.add(g);
            }
        }
        String[][] fixed = {
            {"PATH", guestPath()}, {"HOME", asRoot ? "/root" : "/home/user"}, {"TERM", "xterm-256color"},
            {"LANG", "C.UTF-8"}, {"TMPDIR", "/tmp"}, {"PULSE_CLIENTCONFIG", "/run/lindeck/gvisor-pulse.conf"},
            {"USER", asRoot ? "root" : "user"}, {"LOGNAME", asRoot ? "root" : "user"},
            // Scripts (app-compat.sh, desktop.sh) see where they run.
            {"LINDECK_MODE", installation.mode.name().toLowerCase(java.util.Locale.ROOT)},
        };
        for (String[] kv : fixed) {
            cmd.add("-env");
            cmd.add(kv[0] + "=" + kv[1]);
        }
        // Test switch (debug builds): extra environment for the sandbox's processes (K=V lines).
        for (String line : readTestFile("gvisor-guest-env").split("\n")) {
            if (line.indexOf('=') > 0) {
                cmd.add("-env");
                cmd.add(line.trim());
            }
        }
        if (env != null) {
            for (Map.Entry<String, String> e : env.entrySet()) {
                cmd.add("-env");
                cmd.add(e.getKey() + "=" + e.getValue());
            }
        }
        cmd.add(id);
        if (nixos()) {
            // NixOS's environment for programs (/etc/set-environment, as /etc/profile reads it): the
            // locale archive, XDG data folders, GTK and Qt modules.
            cmd.add("/bin/sh");
            cmd.add("-c");
            cmd.add("[ -r /etc/set-environment ] && . /etc/set-environment; exec \"$@\"");
            cmd.add("lindeck");
        }
        for (String a : argv) cmd.add(a);
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.redirectErrorStream(true);
        hostEnv(pb);
        return pb;
    }

    private JSONObject spec() throws JSONException {
        JSONArray caps = new JSONArray();
        for (String c : CAPS) caps.put(c);
        JSONObject capSet = new JSONObject();
        for (String k : new String[]{"bounding", "effective", "inheritable", "permitted", "ambient"}) {
            capSet.put(k, caps);
        }
        JSONObject process = new JSONObject()
                .put("terminal", false)
                .put("user", new JSONObject().put("uid", 0).put("gid", 0))
                .put("args", nixos() ? new JSONArray().put(nixosInit())
                        : systemdInit ? new JSONArray().put("/lib/systemd/systemd")
                        : new JSONArray().put("/bin/sleep").put("infinity"))
                .put("env", new JSONArray().put("PATH=" + guestPath()).put("container=gvisor"))
                .put("cwd", "/")
                .put("capabilities", capSet)
                .put("rlimits", new JSONArray().put(new JSONObject()
                        .put("type", "RLIMIT_NOFILE").put("hard", 1048576).put("soft", 1048576)));
        JSONArray mounts = new JSONArray()
                .put(mount("/proc", "proc", "proc"))
                .put(mount("/dev", "tmpfs", "tmpfs"))
                .put(mount("/sys", "sysfs", "sysfs"))
                .put(mount("/sys/fs/cgroup", "cgroup2", "cgroup2"))
                .put(mount("/run", "tmpfs", "tmpfs"))
                .put(mount("/dev/shm", "tmpfs", "tmpfs"))
                // Sockets in /tmp (X, the session and AT-SPI buses) stay inside the sandbox: on the
                // root file system they would be host sockets (--host-uds).
                .put(mount("/tmp", "tmpfs", "tmpfs").put("options", new JSONArray().put("mode=1777")))
                .put(bind(paths.run.getAbsolutePath(), "/run/lindeck"))
                .put(bind(paths.usbDevices.getAbsolutePath(), "/dev/bus/usb"));
        paths.usbDevices.mkdirs();
        // LinDeck's X server (XServer) makes its socket outside the sandbox; X programs connect
        // to it as a host socket (--host-uds). Xwayland's socket goes there too.
        File xSockets = new File(paths.rootfs, "tmp/.X11-unix");
        xSockets.mkdirs();
        xSockets.setWritable(true, false);
        mounts.put(bind(xSockets.getAbsolutePath(), "/tmp/.X11-unix"));
        // Game controllers and LinDeck's seat (VirtualSeat), as in proot (Proot.command): the
        // display's /dev/dri, the input devices, and their sysfs folders and udev data. gVisor's
        // sysfs takes these mounts on folders it makes for them.
        VirtualSeat.prepare(paths);
        File input = new File(paths.run, "input");
        input.mkdirs();
        File seat = new File(paths.run, "seat");
        mounts.put(bind(input.getAbsolutePath(), "/dev/input"))
                .put(bind(new File(seat, "dri").getAbsolutePath(), "/dev/dri"))
                .put(bind(new File(seat, "devices").getAbsolutePath(), "/sys/devices/lindeck"))
                .put(bind(new File(seat, "virtual-input").getAbsolutePath(), "/sys/devices/virtual/input"))
                .put(bind(new File(seat, "class/drm").getAbsolutePath(), "/sys/class/drm"))
                .put(bind(new File(seat, "class/input").getAbsolutePath(), "/sys/class/input"))
                .put(bind(new File(seat, "dev/char").getAbsolutePath(), "/sys/dev/char"))
                .put(bind(new File(seat, "udev").getAbsolutePath(), "/run/udev"));
        if (Proot.storageAccess()) {
            for (File volume : paths.storageVolumes()) {
                mounts.put(bind(volume.getAbsolutePath(), volume.getAbsolutePath()));
            }
            mounts.put(bind(Proot.SHARED_STORAGE, "/sdcard"));
        }
        JSONArray devices = new JSONArray();
        // Adreno GPU (KGSL), and the DMA heap Turnip allocates shareable memory from.
        for (String dev : new String[]{"/dev/kgsl-3d0", "/dev/dma_heap/system"}) {
            try {
                long rdev = android.system.Os.stat(dev).st_rdev;
                long major = ((rdev >> 8) & 0xfff) | ((rdev >> 32) & ~0xfffL);
                long minor = (rdev & 0xff) | ((rdev >> 12) & ~0xffL);
                devices.put(new JSONObject().put("path", dev).put("type", "c").put("major", major)
                        .put("minor", minor).put("fileMode", 438).put("uid", 0).put("gid", 0));
            } catch (android.system.ErrnoException ignored) {
                // No such device (not an Adreno phone).
            }
        }
        JSONObject linux = new JSONObject()
                .put("namespaces", new JSONArray()
                        .put(new JSONObject().put("type", "pid"))
                        .put(new JSONObject().put("type", "ipc"))
                        .put(new JSONObject().put("type", "uts"))
                        .put(new JSONObject().put("type", "mount")))
                .put("devices", devices)
                .put("resources", new JSONObject().put("devices", new JSONArray()
                        .put(new JSONObject().put("allow", true).put("access", "rwm"))));
        return new JSONObject()
                .put("ociVersion", "1.0.0")
                .put("process", process)
                .put("root", new JSONObject().put("path", paths.rootfs.getAbsolutePath()).put("readonly", false))
                .put("hostname", "lindeck")
                .put("mounts", mounts)
                .put("linux", linux);
    }

    /** The sandbox's D-Bus system bus socket, also listening for proot (dbus.socket drop-in). */
    File systemBusSocket() {
        return new File(paths.run, "system_bus_socket");
    }

    private static JSONObject mount(String dst, String type, String src) throws JSONException {
        return new JSONObject().put("destination", dst).put("type", type).put("source", src);
    }

    private static JSONObject bind(String src, String dst) throws JSONException {
        return new JSONObject().put("destination", dst).put("type", "bind").put("source", src)
                .put("options", new JSONArray().put("rbind").put("rw"));
    }
}
