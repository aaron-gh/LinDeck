package io.github.aaron_gh.lindeck;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Test switch (debug builds): while files/run/use-gvisor exists, the session runs in one gVisor
 * sandbox (librunsc.so) on files/<distribution>-gv, and proot command lines become runsc exec.
 */
final class GVisor {
    static final String ID = "lindeck";
    private static final String[] CAPS = {
        "CAP_CHOWN", "CAP_DAC_OVERRIDE", "CAP_DAC_READ_SEARCH", "CAP_FOWNER", "CAP_FSETID", "CAP_KILL",
        "CAP_SETGID", "CAP_SETUID", "CAP_SETPCAP", "CAP_LINUX_IMMUTABLE", "CAP_NET_BIND_SERVICE",
        "CAP_NET_BROADCAST", "CAP_NET_ADMIN", "CAP_IPC_LOCK", "CAP_IPC_OWNER", "CAP_SYS_CHROOT",
        "CAP_SYS_PTRACE", "CAP_SYS_ADMIN", "CAP_SYS_NICE", "CAP_SYS_RESOURCE", "CAP_SYS_TIME",
        "CAP_SYS_TTY_CONFIG", "CAP_MKNOD", "CAP_LEASE", "CAP_AUDIT_WRITE", "CAP_SETFCAP", "CAP_SYSLOG",
    };

    private final Paths paths;
    private Process sandbox;

    GVisor(Paths paths) {
        this.paths = paths;
    }

    static boolean enabled(File files) {
        return BuildConfig.DEBUG && new File(files, "run/use-gvisor").exists();
    }

    synchronized boolean running() {
        return sandbox != null && sandbox.isAlive();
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
                "--in-sandbox-cgroup=v2", "--allow-suid", "--host-uds=all", "--host-fifo=open"}) {
            cmd.add(f);
        }
        // Test switch: extra runsc flags, separated by white space.
        for (String f : readTestFile("gvisor-flags").split("\\s+")) {
            if (!f.isEmpty()) cmd.add(f);
        }
        return cmd;
    }

    private String readTestFile(String name) {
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
        env.put("RUNSC_NO_HOST_NS", "1");
        env.put("GVISOR_SIDECAR_BINARIES_DIR", paths.nativeLibDir);
        // The kernel's path (/data/data/...), which the Sentry compares with open files' paths.
        String rootfs = paths.rootfs.getAbsolutePath();
        try {
            rootfs = paths.rootfs.getCanonicalPath();
        } catch (IOException ignored) {
        }
        env.put("RUNSC_XATTR_OWNERS", rootfs);
        // Test switch: extra environment (K=V lines), e.g. RUNSC_SYSTRAP_FASTPATH=always.
        for (String line : readTestFile("gvisor-env").split("\n")) {
            int eq = line.indexOf('=');
            if (eq > 0) env.put(line.substring(0, eq).trim(), line.substring(eq + 1).trim());
        }
    }

    /** Starts the sandbox with an idle init process; returns once runsc exec works. */
    synchronized void start() throws IOException, InterruptedException {
        if (running()) return;
        File bundle = new File(paths.files, "gvisor/bundle");
        new File(paths.files, "gvisor/state").mkdirs();
        new File(paths.files, "gvisor/log").mkdirs();
        bundle.mkdirs();
        try (FileOutputStream out = new FileOutputStream(new File(bundle, "config.json"))) {
            out.write(spec().toString(1).getBytes(StandardCharsets.UTF_8));
        } catch (JSONException e) {
            throw new IOException(e);
        }
        try (FileOutputStream out = new FileOutputStream(new File(paths.run, "gvisor-pulse.conf"))) {
            out.write(("default-server = unix:/run/lindeck/pulse.sock\nautospawn = no\n"
                    + "enable-shm = no\nenable-memfd = no\n").getBytes(StandardCharsets.UTF_8));
        }
        stopQuietly();
        systemBusSocket().delete();
        List<String> cmd = base();
        // proot changes the same root file system: revalidate cached files.
        if (servicesOnly()) cmd.add("--file-access=shared");
        cmd.add("run");
        cmd.add("--bundle=" + bundle.getAbsolutePath());
        cmd.add(ID);
        ProcessBuilder pb = new ProcessBuilder(cmd).redirectErrorStream(true);
        hostEnv(pb);
        sandbox = pb.start();
        Proot.pumpAsync(sandbox, "gvisor: ");
        for (int i = 0; i < 100; i++) {
            ProcessBuilder probe = command(true, null, "/bin/true").redirectErrorStream(true);
            Process p = probe.start();
            p.getInputStream().readAllBytes();
            if (p.waitFor() == 0) {
                Log.line("gVisor sandbox running");
                if (servicesOnly()) {
                    // systemd creates the system bus socket for proot.
                    for (int j = 0; j < 100 && !systemBusSocket().exists(); j++) Thread.sleep(100);
                    Log.line("gVisor system bus: " + (systemBusSocket().exists() ? "ready" : "missing"));
                }
                return;
            }
            if (!sandbox.isAlive()) break;
            Thread.sleep(100);
        }
        throw new IOException("gVisor sandbox did not start");
    }

    synchronized void stop() {
        if (sandbox == null) return;
        stopQuietly();
        sandbox.destroy();
        sandbox = null;
    }

    private void stopQuietly() {
        for (String[] a : new String[][]{{"kill", ID, "KILL"}, {"delete", "-force", ID}}) {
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

    /** runsc exec, as Proot.command would run argv. */
    ProcessBuilder command(boolean asRoot, Map<String, String> env, String... argv) {
        List<String> cmd = base();
        cmd.add("exec");
        cmd.add("-user");
        cmd.add(asRoot ? "0:0" : android.os.Process.myUid() + ":" + android.os.Process.myUid());
        cmd.add("-cwd");
        cmd.add(asRoot ? "/root" : "/home/user");
        if (asRoot) {
            for (String c : CAPS) {
                cmd.add("-cap");
                cmd.add(c);
            }
        } else {
            for (String g : new String[]{"27", "29", "44"}) { // sudo, audio, video
                cmd.add("-additional-gids");
                cmd.add(g);
            }
        }
        String[][] fixed = {
            {"PATH", Proot.GUEST_PATH}, {"HOME", asRoot ? "/root" : "/home/user"}, {"TERM", "xterm-256color"},
            {"LANG", "C.UTF-8"}, {"TMPDIR", "/tmp"}, {"PULSE_CLIENTCONFIG", "/run/lindeck/gvisor-pulse.conf"},
            {"USER", asRoot ? "root" : "user"}, {"LOGNAME", asRoot ? "root" : "user"},
        };
        for (String[] kv : fixed) {
            cmd.add("-env");
            cmd.add(kv[0] + "=" + kv[1]);
        }
        // Test switch: extra environment for the sandbox's processes (K=V lines).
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
        cmd.add(ID);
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
                .put("args", systemd()
                        ? new JSONArray().put("/lib/systemd/systemd")
                        : new JSONArray().put("/bin/sleep").put("infinity"))
                .put("env", new JSONArray().put("PATH=" + Proot.GUEST_PATH).put("container=gvisor"))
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
                // Sockets in /tmp (X, the session and AT-SPI buses) stay inside the sandbox:
                // on the root file system they would be host sockets (--host-uds), which every
                // message crosses through the Sentry.
                .put(mount("/tmp", "tmpfs", "tmpfs").put("options", new JSONArray().put("mode=1777")))
                .put(bind(paths.run.getAbsolutePath(), "/run/lindeck"))
                .put(bind(paths.usbDevices.getAbsolutePath(), "/dev/bus/usb"));
        paths.usbDevices.mkdirs();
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

    /** Test switch: files/run/gvisor-systemd makes systemd the sandbox's init. */
    private boolean systemd() {
        return servicesOnly() || new File(paths.run, "gvisor-systemd").exists();
    }

    /**
     * Test switch: with files/run/gvisor-services, the sandbox runs systemd and its services only;
     * the desktop session stays in proot (hybrid layout). desktop-exec.py and desktop-run.py let
     * services run programs in the session, and the sandbox's system bus is the session's.
     */
    boolean servicesOnly() {
        return new File(paths.run, "gvisor-services").exists();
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
