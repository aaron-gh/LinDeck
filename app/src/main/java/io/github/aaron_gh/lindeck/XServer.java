package io.github.aaron_gh.lindeck;

import android.content.Context;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Map;

/**
 * The session's X server: Termux:X11's lorie (libXlorie.so, the :lorie module), in its own process
 * (app_process with LinDeck's APK and UID) instead of Xvnc. It supports DRI3, so Turnip presents
 * Vulkan frames and Zink runs OpenGL on the GPU, and draws into its display activity
 * (com.termux.x11.MainActivity), which Desktop View opens.
 *
 * Its socket is the distribution's /tmp/.X11-unix/X1 (TMPDIR is the distribution's /tmp, which also
 * gives it the distribution's XKB data and fonts). Clients authenticate with the cookie in
 * ~/.Xauthority, which LinDeck writes before the start.
 */
final class XServer {
    static final String DISPLAY = ":1";
    private static Process process;

    private XServer() {
    }

    /**
     * Xvnc instead, while the test switch files/run/x-server-xvnc exists. In gVisor installations,
     * X programs reach this server's socket as a host socket (GVisor.spec mounts its folder).
     */
    static boolean useXvnc(Paths paths) {
        return new File(paths.run, "x-server-xvnc").exists();
    }

    /** Starts the X server and waits for its socket; for session.sh, which then starts the desktop. */
    static synchronized void start(Context c, Paths paths) throws IOException, InterruptedException {
        stop();
        File tmp = new File(paths.rootfs, "tmp");
        File sockets = new File(tmp, ".X11-unix");
        sockets.mkdirs();
        sockets.setWritable(true, false);
        File socket = new File(sockets, "X1");
        socket.delete();
        new File(tmp, ".X1-lock").delete();
        File auth = new File(paths.rootfs, "home/user/.Xauthority");
        writeCookie(auth, paths);
        setDisplayPreferences(c);

        java.util.List<String> cmd = new java.util.ArrayList<>(java.util.Arrays.asList("/system/bin/app_process",
                "-Xnoimage-dex2oat", "/", "com.termux.x11.CmdEntryPoint", DISPLAY, "-auth", auth.getAbsolutePath(),
                "-nolisten", "tcp", "-geometry", Settings.geometry(c)));
        // Test switch: files/run/x-legacy-drawing draws the screen without AHardwareBuffers.
        if (new File(paths.run, "x-legacy-drawing").exists()) cmd.add("-legacy-drawing");
        ProcessBuilder pb = new ProcessBuilder(cmd);
        Map<String, String> env = pb.environment();
        env.put("CLASSPATH", c.getApplicationInfo().sourceDir);
        env.put("LORIE_LIBRARY", paths.nativeLibDir + "/libXlorie.so");
        // The package its start broadcast goes to: LinDeck's or LinDeck Go's (native/lorie/fetch.sh).
        env.put("LORIE_PACKAGE", BuildConfig.APPLICATION_ID);
        env.put("TMPDIR", tmp.getAbsolutePath());
        File xkb = xkbRoot(paths);
        if (xkb != null) env.put("XKB_CONFIG_ROOT", xkb.getAbsolutePath());
        pb.redirectErrorStream(true);
        process = pb.start();
        Proot.pumpAsync(process, "X server: ");
        long deadline = System.currentTimeMillis() + 15000;
        while (!socket.exists()) {
            if (!process.isAlive()) throw new IOException("The X server exited with status " + process.exitValue());
            if (System.currentTimeMillis() > deadline) throw new IOException("The X server did not start");
            Thread.sleep(50);
        }
        Log.line("X server started");
    }

    /**
     * xkeyboard-config's folder in the installation. The X server runs outside it: since
     * xkeyboard-config 2.45, /usr/share/X11/xkb is a symlink to the absolute path
     * /usr/share/xkeyboard-config-2, which it would look for in Android's root.
     */
    static File xkbRoot(Paths paths) {
        for (String path : new String[]{"usr/share/xkeyboard-config-2", "usr/share/X11/xkb"}) {
            File f = new File(paths.rootfs, path);
            try {
                String target = android.system.Os.readlink(f.getPath());
                f = target.startsWith("/") ? new File(paths.rootfs, target.substring(1)) : new File(f.getParentFile(), target);
            } catch (android.system.ErrnoException notALink) {
                // A folder, or nothing.
            }
            if (f.isDirectory()) return f;
        }
        return null;
    }

    /**
     * The display activity's preferences (Termux:X11's, in the default preferences): the screen size
     * of the Screen Size setting whatever the window's, no extra keys row, no clipboard of its own
     * (ClipboardSync has the clipboard in every case), and Back closing it.
     */
    private static void setDisplayPreferences(Context c) {
        android.preference.PreferenceManager.getDefaultSharedPreferences(c).edit()
                .putString("displayResolutionMode", "custom")
                .putString("displayResolutionCustom", Settings.geometry(c))
                .putBoolean("showAdditionalKbd", false)
                .putBoolean("additionalKbdVisible", false)
                .putBoolean("clipboardEnable", false)
                // Back (and the screen reader's Back) closes Desktop View; Linux keeps running.
                .putString("backButtonAction", "exit")
                .apply();
        applyTouchMode(c);
    }

    /** Desktop View's touch mode in the display activity: Touchpad its trackpad, Direct its simulated touchscreen. */
    static void applyTouchMode(Context c) {
        String mode = Settings.viewMode(c);
        android.preference.PreferenceManager.getDefaultSharedPreferences(c).edit()
                .putString("touchMode", "DIRECT".equals(mode) ? "2" : "1").apply();
    }

    /** The display activity while it is resumed. */
    static volatile android.app.Activity display;

    /** The display activity's area on screen while touches go to it (Touchpad, Direct), else null. */
    static android.graphics.Rect touchArea() {
        android.app.Activity a = display;
        if (a == null || "VIEW".equals(Settings.viewMode(a))) return null;
        android.view.View content = a.findViewById(android.R.id.content);
        if (content == null || !content.isAttachedToWindow()) return null;
        int[] loc = new int[2];
        content.getLocationOnScreen(loc);
        return new android.graphics.Rect(loc[0], loc[1], loc[0] + content.getWidth(), loc[1] + content.getHeight());
    }

    static synchronized void stop() {
        if (process == null) return;
        process.destroy();
        try {
            if (!process.waitFor(3, java.util.concurrent.TimeUnit.SECONDS)) process.destroyForcibly();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        process = null;
    }

    static synchronized boolean running() {
        return process != null && process.isAlive();
    }

    /**
     * ~/.Xauthority with a new MIT-MAGIC-COOKIE-1 for display 1 at each start, as xauth writes it: for
     * any host (FamilyWild, which libxcb takes) and for the local host names (FamilyLocal, which
     * python-xlib needs): Android's ("localhost", what uname reports under proot) and the
     * distribution's /etc/hostname.
     */
    private static void writeCookie(File auth, Paths paths) throws IOException {
        byte[] cookie = new byte[16];
        new SecureRandom().nextBytes(cookie);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        java.util.Set<String> hosts = new java.util.LinkedHashSet<>();
        hosts.add("localhost");
        hosts.add(android.system.Os.uname().nodename);
        try {
            String name = new String(java.nio.file.Files.readAllBytes(new File(paths.rootfs, "etc/hostname").toPath()),
                    StandardCharsets.UTF_8).trim();
            if (!name.isEmpty()) hosts.add(name);
        } catch (IOException ignored) {
        }
        entry(out, 0xffff, "", cookie);
        for (String host : hosts) entry(out, 256, host, cookie);
        auth.getParentFile().mkdirs();
        File tmp = new File(auth.getParentFile(), ".Xauthority.lindeck");
        try (FileOutputStream f = new FileOutputStream(tmp)) {
            f.write(bytes.toByteArray());
        }
        // In gVisor installations, a file the app writes is root's in the sandbox: readable by
        // everyone there (the session's user and root alone), so that the user's programs read it.
        boolean sandbox = paths.distribution.mode == SandboxMode.GVISOR;
        tmp.setReadable(sandbox, false);
        tmp.setReadable(true, true);
        if (!tmp.renameTo(auth)) throw new IOException("Could not write " + auth);
    }

    private static void entry(DataOutputStream out, int family, String address, byte[] cookie) throws IOException {
        out.writeShort(family);
        field(out, address.getBytes(StandardCharsets.UTF_8));
        field(out, DISPLAY.substring(1).getBytes(StandardCharsets.US_ASCII));
        field(out, "MIT-MAGIC-COOKIE-1".getBytes(StandardCharsets.US_ASCII));
        field(out, cookie);
    }

    private static void field(DataOutputStream out, byte[] value) throws IOException {
        out.writeShort(value.length);
        out.write(value);
    }
}
