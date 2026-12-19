package io.github.aaron_gh.lindeck;

import android.content.Context;

import java.io.File;

/** File locations in LinDeck's private storage. */
final class Paths {
    final File files;
    /** The chosen distribution when this object was made, or the one given. */
    final Installation distribution;
    final File rootfs;
    /** Bound to /run/lindeck in the distribution: sockets and the scripts from the assets. */
    final File run;
    final File distroScripts;
    final File prootTmp;
    final File fakeProc;
    final File pulse;
    final File logs;
    final File keySocket;
    /** brailled.py's connection to {@link Braille}. */
    final File brailleSocket;
    /** Bound to /dev/bus/usb: the USB braille display that SandFly lends, as a placeholder file. */
    final File usbDevices;
    /** /run/lindeck/hid: USB security keys for liblindeck-hid.so ({@link SecurityKeys}). */
    final File hid;
    final File pulseSocket;
    /** Xvnc's VNC socket. */
    final File vncSocket;
    /** module-pipe-source's FIFO for Android audio input. */
    final File pulseInputFifo;
    final String nativeLibDir;
    private final Context app;

    Paths(Context context) {
        this(context, Settings.distribution(context));
    }

    Paths(Context context, Installation distribution) {
        files = context.getFilesDir();
        this.distribution = distribution;
        rootfs = new File(files, distribution.dir);
        run = new File(files, "run");
        distroScripts = new File(run, "distro");
        prootTmp = new File(files, "proot-tmp");
        fakeProc = new File(files, "proc");
        pulse = new File(files, "pulseaudio");
        logs = new File(files, "logs");
        keySocket = new File(run, "keys.sock");
        brailleSocket = new File(run, "braille.sock");
        usbDevices = new File(run, "usb");
        hid = new File(run, "hid");
        pulseSocket = new File(run, "pulse.sock");
        vncSocket = new File(run, "vnc.sock");
        pulseInputFifo = new File(pulse, "input.fifo");
        nativeLibDir = context.getApplicationInfo().nativeLibraryDir;
        app = context.getApplicationContext();
    }

    /** Mounted storage volumes: shared storage (/storage/emulated/0) and SD cards and USB drives. */
    java.util.List<File> storageVolumes() {
        java.util.List<File> out = new java.util.ArrayList<>();
        android.os.storage.StorageManager sm = app.getSystemService(android.os.storage.StorageManager.class);
        for (android.os.storage.StorageVolume v : sm.getStorageVolumes()) {
            String state = v.getState();
            File dir = v.getDirectory();
            if (dir != null && (android.os.Environment.MEDIA_MOUNTED.equals(state)
                    || android.os.Environment.MEDIA_MOUNTED_READ_ONLY.equals(state))) {
                out.add(dir);
            }
        }
        return out;
    }

    /**
     * The file at a path in the distribution, with its symlinks followed inside the distribution
     * (absolute targets such as NixOS's /nix/store paths are in the root file system, not Android's).
     * Null when the path doesn't resolve.
     */
    File guestFile(String guestPath) {
        String path = guestPath;
        for (int hops = 0; hops < 40; hops++) {
            File f = rootfs;
            String[] parts = path.replaceAll("^/+", "").split("/+");
            boolean relinked = false;
            for (int i = 0; i < parts.length && !relinked; i++) {
                if (parts[i].isEmpty() || parts[i].equals(".")) continue;
                if (parts[i].equals("..")) {
                    if (!f.equals(rootfs)) f = f.getParentFile();
                    continue;
                }
                File next = new File(f, parts[i]);
                if (java.nio.file.Files.isSymbolicLink(next.toPath())) {
                    String target;
                    try {
                        target = java.nio.file.Files.readSymbolicLink(next.toPath()).toString();
                    } catch (java.io.IOException e) {
                        return null;
                    }
                    String base = target.startsWith("/") ? target
                            : "/" + rootfs.toPath().relativize(f.toPath()) + "/" + target;
                    StringBuilder rest = new StringBuilder(base);
                    for (int j = i + 1; j < parts.length; j++) rest.append('/').append(parts[j]);
                    path = rest.toString();
                    relinked = true;
                } else {
                    f = next;
                }
            }
            if (!relinked) return f.exists() ? f : null;
        }
        return null;
    }

    /**
     * Whether a program is installed: in /usr/bin, or on NixOS in the system's packages or the user's
     * (users.users.user.packages).
     */
    boolean programInstalled(String name) {
        if (new File(rootfs, "usr/bin/" + name).exists() || new File(rootfs, "usr/local/bin/" + name).exists()) return true;
        if (distribution.distribution != Distribution.NIXOS) return false;
        return guestFile("/nix/var/nix/profiles/system/sw/bin/" + name) != null
                || guestFile("/etc/profiles/per-user/user/bin/" + name) != null;
    }

    /** Fenrir 2026 (fenrir-setup.sh); earlier installations had the Python program. */
    boolean fenrirInstalled() {
        return new File(rootfs, "opt/fenrir/fenrir").isFile();
    }

    boolean cthulhuInstalled() {
        return new File(rootfs, "opt/cthulhu/cthulhu").isFile();
    }

    boolean rootfsInstalled() {
        return new File(rootfs, ".lindeck-installed").isFile();
    }

    boolean desktopInstalled() {
        return new File(rootfs, "usr/local/lib/lindeck/session.sh").isFile();
    }

    /**
     * LinDeck OS (the lindeck-os image): LINDA and LinDeck Classic are its packages, updated with the
     * system (Update System), not built by LinDeck.
     */
    boolean lindeckOs() {
        File f = new File(rootfs, "etc/lindeck-image.json");
        if (!f.isFile()) return false;
        try {
            return new String(java.nio.file.Files.readAllBytes(f.toPath()), java.nio.charset.StandardCharsets.UTF_8)
                    .matches("(?s).*\"system\"\\s*:\\s*\"lindeck-os\".*");
        } catch (java.io.IOException e) {
            return false;
        }
    }

    boolean lindaInstalled() {
        return new File(rootfs, "opt/linda/bin/linda").isFile();
    }
}
