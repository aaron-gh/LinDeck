package io.github.aaron_gh.lindeck;

import android.content.Context;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileDescriptor;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Queries and requests for the Software screen: package lists, desktop entries, launching. */
final class SoftwareSupport {
    static final String SCRIPT = "/run/lindeck/distro/software.py";
    /** Assets software.py and the session launcher use. */
    private static final String[] ASSETS = {"software.py", "distro.sh", "app-compat.sh", "launch.sh", "launcher.py",
            "braille-setup.sh", "lindeck-brl.c", "brltty-hid.c", "brltty-hid.h", "brltty-hid.ktb",
            "windows-setup.sh", "agm-setup.sh", "gpu-setup.sh", "lindeck-dxvk.sh", "lindeck-wine-fix.sh", "steam-setup.sh", "steam-install.py", "steam-compat.py",
            "lindeck-steam.sh", "lindeck-steam-services.py", "lindeck-proton.sh", "lindeck-fex.py", "steamos-stub.sh", "nvda-speech.py", "nvdaControllerClient32.dll", "nvdaControllerClient64.dll"};

    static final class Package {
        final String name;
        final boolean installed;
        final String description;
        /** From the AUR's search, not the repositories. */
        final boolean aur;

        Package(String name, boolean installed, String description, boolean aur) {
            this.name = name;
            this.installed = installed;
            this.description = description;
            this.aur = aur;
        }
    }

    static final class App {
        final String name;
        final String comment;
        /** Path of the .desktop file in the distribution. */
        final String desktopFile;

        App(String name, String comment, String desktopFile) {
            this.name = name;
            this.comment = comment;
            this.desktopFile = desktopFile;
        }
    }

    private SoftwareSupport() {
    }

    /**
     * Copies this screen's scripts to /run/lindeck/distro where their content differs. Other scripts
     * there may be in use by a running session and are left alone.
     */
    static void refreshScripts(Context context, Paths paths) throws IOException {
        paths.distroScripts.mkdirs();
        for (String name : ASSETS) {
            byte[] content;
            try (InputStream in = context.getAssets().open("distro/" + name)) {
                content = readAll(in);
            }
            File target = new File(paths.distroScripts, name);
            if (target.isFile() && Arrays.equals(content, readAll(new FileInputStream(target)))) continue;
            File tmp = new File(paths.distroScripts, "." + name + ".new");
            try (OutputStream out = new FileOutputStream(tmp)) {
                out.write(content);
            }
            tmp.setExecutable(true, true);
            if (!tmp.renameTo(target)) throw new IOException("Cannot replace " + target);
        }
    }

    static List<Package> search(Context c, String query) throws IOException, InterruptedException {
        return parsePackages(query(c, "search", query), false);
    }

    /** Arch Linux ARM: the AUR's packages for query. */
    static List<Package> aurSearch(Context c, String query) throws IOException, InterruptedException {
        List<String> lines = query(c, "aur-search", query);
        for (String line : lines) {
            if (line.startsWith("!error\t")) throw new IOException(line.substring("!error\t".length()));
        }
        return parsePackages(lines, true);
    }

    static List<Package> status(Context c, String... packages) throws IOException, InterruptedException {
        String[] args = new String[packages.length + 1];
        args[0] = "status";
        System.arraycopy(packages, 0, args, 1, packages.length);
        return parsePackages(query(c, args), false);
    }

    /** The package an application's .desktop file belongs to, or null (an AppImage's, or the user's own). */
    static String owner(Context c, String desktopFile) throws IOException, InterruptedException {
        List<String> lines = query(c, "owner", desktopFile);
        return lines.isEmpty() || lines.get(0).isEmpty() ? null : lines.get(0);
    }

    static List<App> apps(Context c) throws IOException, InterruptedException {
        List<App> out = new ArrayList<>();
        for (String line : query(c, "apps")) {
            String[] f = line.split("\t", -1);
            if (f.length >= 3) out.add(new App(f[0], f[1], f[2]));
        }
        return out;
    }

    private static List<Package> parsePackages(List<String> lines, boolean aur) {
        List<Package> out = new ArrayList<>();
        for (String line : lines) {
            String[] f = line.split("\t", 3);
            if (f.length == 3) out.add(new Package(f[0], "1".equals(f[1]), f[2], aur));
        }
        return out;
    }

    /** Runs software.py as root and returns its standard output lines. */
    private static List<String> query(Context c, String... args) throws IOException, InterruptedException {
        Paths paths = new Paths(c);
        refreshScripts(c, paths);
        String[] argv = new String[args.length + 2];
        argv[0] = "/usr/bin/python3";
        argv[1] = SCRIPT;
        System.arraycopy(args, 0, argv, 2, args.length);
        ProcessBuilder pb = new Proot(paths).command(true, null, argv);
        pb.redirectErrorStream(false);
        pb.redirectError(new File("/dev/null"));
        Process p = pb.start();
        List<String> lines = new ArrayList<>();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) lines.add(line);
        }
        p.waitFor();
        return lines;
    }

    /**
     * Asks the session's launcher (launcher.py, reading a FIFO) to start a .desktop entry. Returns
     * false when no session launcher is reading.
     */
    static boolean launch(Paths paths, String desktopFile) {
        return sendLauncher(paths, "desktop\t" + desktopFile + "\n");
    }

    private static boolean sendLauncher(Paths paths, String request) {
        File fifo = new File(paths.rootfs, "tmp/runtime-user/lindeck-launch");
        byte[] bytes = request.getBytes(StandardCharsets.UTF_8);
        // The launcher reopens the FIFO after each request; retry across that gap.
        for (int attempt = 0; attempt < 20; attempt++) {
            FileDescriptor fd = null;
            try {
                fd = Os.open(fifo.getAbsolutePath(), OsConstants.O_WRONLY | OsConstants.O_NONBLOCK, 0);
                Os.write(fd, bytes, 0, bytes.length);
                return true;
            } catch (ErrnoException e) {
                if (e.errno != OsConstants.ENXIO && e.errno != OsConstants.EAGAIN) return false;
            } catch (java.io.InterruptedIOException e) {
                return false;
            } finally {
                if (fd != null) {
                    try {
                        Os.close(fd);
                    } catch (ErrnoException ignored) {
                    }
                }
            }
            try {
                Thread.sleep(100);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return false;
    }

    static final int EM_386 = 3, EM_X86_64 = 62, EM_AARCH64 = 183;

    /** ELF machine of a file's header (EM_*); -1 when not ELF. */
    static int elfMachine(File f) {
        byte[] h = new byte[20];
        try (InputStream in = new FileInputStream(f)) {
            if (in.read(h) < 20) return -1;
        } catch (IOException e) {
            return -1;
        }
        if (h[0] != 0x7f || h[1] != 'E' || h[2] != 'L' || h[3] != 'F') return -1;
        return (h[18] & 0xff) | ((h[19] & 0xff) << 8);
    }

    static byte[] readAll(InputStream in) throws IOException {
        try (InputStream s = in) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] b = new byte[1 << 15];
            int n;
            while ((n = s.read(b)) > 0) bos.write(b, 0, n);
            return bos.toByteArray();
        }
    }
}
