package io.github.aaron_gh.lindeck;

import android.content.Context;

import java.io.File;

/** File locations in LinDeck's private storage. */
final class Paths {
    final File files;
    /** The chosen distribution when this object was made, or the one given. */
    final Distribution distribution;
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

    Paths(Context context, Distribution distribution) {
        files = context.getFilesDir();
        this.distribution = distribution;
        rootfs = new File(files, distribution.dir + (GVisor.enabled(files) ? "-gv" : ""));
        run = new File(files, "run");
        distroScripts = new File(run, "distro");
        prootTmp = new File(files, "proot-tmp");
        fakeProc = new File(files, "proc");
        pulse = new File(files, "pulseaudio");
        logs = new File(files, "logs");
        keySocket = new File(run, "keys.sock");
        brailleSocket = new File(run, "braille.sock");
        usbDevices = new File(run, "usb");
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

    boolean rootfsInstalled() {
        return new File(rootfs, ".lindeck-installed").isFile();
    }

    boolean desktopInstalled() {
        return new File(rootfs, "usr/local/lib/lindeck/session.sh").isFile();
    }

    boolean lindaInstalled() {
        return new File(rootfs, "opt/linda/bin/linda").isFile();
    }
}
