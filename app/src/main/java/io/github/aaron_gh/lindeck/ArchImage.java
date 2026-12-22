package io.github.aaron_gh.lindeck;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * LinDeck's Arch Linux ARM image, LinDeck OS (built by the lindeck-os repository with mkosi): Arch
 * Linux ARM in proot mode, ready to use, as an installation export in the pre-release "image-arch".
 * The archive is in parts of at most 1 GiB (GitHub's assets are at most 2 GiB); image.json lists them
 * with their sizes and SHA-256. The parts are imported as one stream as they download; a part is
 * checked when it ends, and the files replace nothing until every part has matched. A dropped
 * connection continues the part where it stopped.
 *
 * Update System ({@link #update}) puts a newer image in place of an installed system, LinDeck OS or
 * earlier: the home folders, the user's password and the user's own files in /opt and /usr/local/bin
 * carry over, and the previous system is kept in the folder {@link #rollbackDir} until a session in
 * the updated one has run for {@link #ROLLBACK_KEEP_MS} (Return to the Previous System,
 * {@link #rollback}). The packages the user installed are recorded before (image-packages.sh) and
 * installed again after the update (SessionService).
 */
final class ArchImage {
    private static final String RELEASE = "https://github.com/aaron-gh/LinDeck/releases/download/image-arch/";
    static final Installation INSTALLATION = Installation.IMAGE;
    /** In LinDeck's settings: whether the image is in Arch Linux ARM's folder (Installation.setImageInArchFolder). */
    private static final String IN_ARCH_FOLDER = "image_in_arch_folder";
    /** What the image has and Arch Linux ARM doesn't. */
    static final String MARKER = "etc/lindeck-image.json";
    /** Attempts to continue a part after its connection fails. */
    private static final int RETRIES = 5;
    /** How long a session in an updated system runs before the previous system is deleted. */
    static final long ROLLBACK_KEEP_MS = 5 * 60_000L;
    /** How long a checked image.json counts as current for the update check. */
    private static final long CHECK_INTERVAL_MS = 6 * 3600_000L;
    /** /opt folders of earlier LINDA builds (build-linda.sh), which don't carry over. */
    private static final java.util.Set<String> OPT_LEFT_OUT = new java.util.HashSet<>(
            java.util.Arrays.asList("linda-src", "linda-venv", "linda-build", "python", "fenrir-build"));
    private static volatile Info latest;
    private static volatile long checkedAt;

    private ArchImage() {
    }

    /**
     * At each app start, before anything uses the installations' folders. The first start of a version
     * with the image as an installation of its own finds an image that an earlier one put in Arch Linux
     * ARM's folder, and gives the image the settings that were Arch Linux ARM's.
     */
    static void findFolder(Context c) {
        android.content.SharedPreferences prefs = Settings.prefs(c);
        if (!prefs.contains(IN_ARCH_FOLDER)) {
            boolean earlier = new File(c.getFilesDir(), "rootfs-arch/" + MARKER).isFile();
            android.content.SharedPreferences.Editor edit = prefs.edit().putBoolean(IN_ARCH_FOLDER, earlier);
            if (earlier) {
                String arch = Distribution.ARCH.id;
                for (String key : InstallationArchive.INSTALLATION_KEYS) {
                    String value = prefs.getString(key + "." + arch, null);
                    if (value != null) edit.putString(key + "." + INSTALLATION.id, value).remove(key + "." + arch);
                }
                if (arch.equals(prefs.getString("distribution", null))) edit.putString("distribution", INSTALLATION.id);
            }
            edit.commit();
        }
        Installation.setImageInArchFolder(prefs.getBoolean(IN_ARCH_FOLDER, false));
    }

    /** One file of the archive. */
    static final class Part {
        final String file;
        final long size;
        final String sha256;

        Part(JSONObject json) throws IOException {
            file = json.optString("file");
            size = json.optLong("size", -1);
            sha256 = json.optString("sha256").toLowerCase(Locale.ROOT);
            if (!file.matches("lindeck-arch-image-[0-9-]+\\.tar\\.zst\\.[0-9]{3}") || size <= 0
                    || !sha256.matches("[0-9a-f]{64}")) {
                throw new IOException("image.json: a part without name, size or SHA-256");
            }
        }
    }

    /** What image.json says of the current archive. */
    static final class Info {
        final List<Part> parts = new ArrayList<>();
        final long size;
        final String built;

        Info(JSONObject json) throws IOException, JSONException {
            JSONArray list = json.optJSONArray("parts");
            if (list == null || list.length() == 0) throw new IOException("image.json: no archive");
            long total = 0;
            for (int i = 0; i < list.length(); i++) {
                Part p = new Part(list.getJSONObject(i));
                parts.add(p);
                total += p.size;
            }
            size = total;
            built = json.optString("built");
        }
    }

    static Info info(Context ctx) throws IOException {
        try (InputStream in = open(ctx, "image.json", 0)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                if (out.size() > 65536) throw new IOException("image.json is too large");
            }
            return new Info(new JSONObject(new String(out.toByteArray(), StandardCharsets.UTF_8)));
        } catch (JSONException e) {
            throw new IOException("image.json: " + e.getMessage());
        }
    }

    /** The image.json last read by {@link #check}, or null. */
    static Info latest() {
        return latest;
    }

    /**
     * Reads image.json in the background, at most every {@link #CHECK_INTERVAL_MS} unless force, and
     * then runs done (on that thread) when it was read.
     */
    static void check(Context c, boolean force, Runnable done) {
        if (!force && latest != null && System.currentTimeMillis() - checkedAt < CHECK_INTERVAL_MS) return;
        Context app = c.getApplicationContext();
        new Thread(() -> {
            try {
                latest = info(app);
                checkedAt = System.currentTimeMillis();
                done.run();
            } catch (IOException e) {
                Log.line("System update check: " + e.getMessage());
            }
        }, "image check").start();
    }

    /** What /etc/lindeck-image.json of the installed system says: its build date and whether it is LinDeck OS. */
    static final class Installed {
        final String built;
        final boolean lindeckOs;

        Installed(String built, boolean lindeckOs) {
            this.built = built;
            this.lindeckOs = lindeckOs;
        }
    }

    static Installed installed(Context c) {
        File f = new File(new Paths(c, INSTALLATION).rootfs, MARKER);
        try {
            JSONObject json = new JSONObject(new String(java.nio.file.Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8));
            return new Installed(json.optString("built"), "lindeck-os".equals(json.optString("system")));
        } catch (IOException | JSONException e) {
            // Missing or damaged.
            return new Installed("", false);
        }
    }

    /**
     * The image to update the installed system to, or null: a newer build, or any build when the
     * installed system isn't LinDeck OS yet.
     */
    static Info updateFor(Context c) {
        Info info = latest;
        if (info == null || !new Paths(c, INSTALLATION).rootfsInstalled()) return null;
        Installed now = installed(c);
        if (!now.lindeckOs) return info;
        return info.built.compareTo(now.built) > 0 ? info : null;
    }

    /** The previous system after an update, kept for Return to the Previous System. */
    static File rollbackDir(Context c) {
        return new File(c.getFilesDir(), INSTALLATION.dir + ".rollback");
    }

    static boolean rollbackAvailable(Context c) {
        return new File(rollbackDir(c), ".lindeck-installed").isFile();
    }

    /**
     * Downloads the image and puts it in place of the installed system (Update System). The
     * installation must be stopped, and image-packages.sh record must have run in it.
     */
    static void update(Context c, Jobs.Job job) throws IOException {
        Info info = info(c);
        Log.line(String.format(Locale.ROOT, "Updating the system to the Arch Linux ARM image of %s: %d MB in %d parts",
                info.built, info.size / 1_000_000, info.parts.size()));
        try (PartsInputStream in = new PartsInputStream(c, info.parts)) {
            InstallationArchive.importArchive(c, in, false, job, m -> {
                byte[] skip = new byte[1 << 16];
                while (in.read(skip) >= 0) {
                    // read to the end, so that every part is checked
                }
                Log.line("Arch Linux ARM image: every part matches its SHA-256");
            }, INSTALLATION, new SystemUpdate(rollbackDir(c)));
        }
    }

    /** What carries over from the installed system to the image (Update System). */
    static final class SystemUpdate implements InstallationArchive.Update {
        private final File keep;
        private final List<String> moved = new ArrayList<>();

        SystemUpdate(File keep) {
            this.keep = keep;
        }

        @Override
        public void copy(File current, File incoming) throws IOException {
            copyUserPassword(current, incoming);
            for (String name : new String[]{"user-packages", "user-aur-packages"}) {
                File from = new File(current, "var/lib/lindeck/" + name);
                if (from.isFile()) {
                    File to = new File(incoming, "var/lib/lindeck/" + name);
                    to.getParentFile().mkdirs();
                    java.nio.file.Files.copy(from.toPath(), to.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                }
            }
            moved.clear();
            moved.add("home");
            moved.add("root");
            moved.addAll(userFiles(current, incoming));
        }

        @Override
        public String[] moved() {
            return moved.toArray(new String[0]);
        }

        @Override
        public File keep() {
            return keep;
        }
    }

    /**
     * The user's own files of /opt and /usr/local/bin, which the image doesn't have: programs the user
     * put there. LinDeck's own (its earlier LINDA builds, LinDeck Classic's launchers, its sudo) are left out.
     */
    static List<String> userFiles(File current, File incoming) {
        List<String> out = new ArrayList<>();
        String[] opt = new File(current, "opt").list();
        if (opt != null) {
            for (String name : opt) {
                if (!OPT_LEFT_OUT.contains(name) && !new File(incoming, "opt/" + name).exists()) out.add("opt/" + name);
            }
        }
        File[] bin = new File(current, "usr/local/bin").listFiles();
        if (bin != null) {
            for (File f : bin) {
                String name = f.getName();
                if (new File(incoming, "usr/local/bin/" + name).exists() || java.nio.file.Files.isSymbolicLink(f.toPath())) continue;
                // LinDeck's own: Classic's launchers, and its sudo (sudo-shim.py), which every start writes.
                if (isLinDeckLauncher(f) || name.equals("sudo")) continue;
                out.add("usr/local/bin/" + name);
            }
        }
        return out;
    }

    /** lindeck-wm-setup.sh's launchers: LinDeck Classic's programs from the app's scripts, and Command Prompt's. */
    static boolean isLinDeckLauncher(File f) {
        if (!f.isFile() || f.length() > 4096) return false;
        try {
            String text = new String(java.nio.file.Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
            return text.contains("/run/lindeck/distro/lindeck-") || text.contains("exec lindeck-cmd -x");
        } catch (IOException e) {
            return false;
        }
    }

    /** The user's line of /etc/shadow (the password; the image's user has none) in the image's. */
    static void copyUserPassword(File current, File incoming) {
        File from = new File(current, "etc/shadow");
        File to = new File(incoming, "etc/shadow");
        try {
            String line = null;
            for (String l : java.nio.file.Files.readAllLines(from.toPath(), StandardCharsets.UTF_8)) {
                if (l.startsWith("user:")) line = l;
            }
            if (line == null) return;
            String replaced = replaceUserLine(new String(java.nio.file.Files.readAllBytes(to.toPath()), StandardCharsets.UTF_8), line);
            if (replaced != null) java.nio.file.Files.write(to.toPath(), replaced.getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            Log.line("The user's password stays as the image has it: " + e.getMessage());
        }
    }

    /** text with its line of the user "user" replaced by line; null when it has none. */
    static String replaceUserLine(String text, String line) {
        StringBuilder out = new StringBuilder();
        boolean found = false;
        for (String l : text.split("\n", -1)) {
            if (out.length() > 0) out.append('\n');
            if (!found && l.startsWith("user:")) {
                out.append(line);
                found = true;
            } else {
                out.append(l);
            }
        }
        return found ? out.toString() : null;
    }

    /**
     * Return to the Previous System: the kept system goes back in place, with the home folders and
     * the user's files of /opt and /usr/local/bin that the update moved; the updated system is deleted.
     */
    static void rollback(Context c) throws IOException {
        File target = new Paths(c, INSTALLATION).rootfs;
        File back = rollbackDir(c);
        if (!rollbackAvailable(c)) throw new IOException("No previous system");
        // What the update moved (InstallationArchive.MOVED_LIST).
        List<String> names = new ArrayList<>();
        File list = new File(back, InstallationArchive.MOVED_LIST);
        if (list.isFile()) {
            for (String l : java.nio.file.Files.readAllLines(list.toPath(), StandardCharsets.UTF_8)) {
                if (!l.isEmpty() && !l.contains("..")) names.add(l);
            }
        } else {
            names.add("home");
            names.add("root");
        }
        for (String name : names) {
            File from = new File(target, name);
            if (!from.exists()) continue;
            File to = new File(back, name);
            RootfsInstaller.deleteTree(to);
            to.getParentFile().mkdirs();
            InstallationArchive.move(from, to);
        }
        File discard = new File(c.getFilesDir(), INSTALLATION.dir + ".discard");
        RootfsInstaller.deleteTree(discard);
        InstallationArchive.move(target, discard);
        try {
            InstallationArchive.move(back, target);
        } catch (IOException e) {
            discard.renameTo(target);
            throw e;
        }
        // The previous system's lists of packages: its packages are installed.
        new File(target, InstallationArchive.MOVED_LIST).delete();
        new File(target, "var/lib/lindeck/user-packages").delete();
        new File(target, "var/lib/lindeck/user-aur-packages").delete();
        Log.line("The previous system is back");
        RootfsInstaller.deleteTree(discard);
    }

    /** Deletes the previous system kept after an update. */
    static void deleteRollback(Context c) {
        File back = rollbackDir(c);
        if (!back.exists()) return;
        // Not offered any more while it is deleted.
        new File(back, ".lindeck-installed").delete();
        RootfsInstaller.deleteTree(back);
        Log.line("The previous system is deleted");
    }

    /** Downloads and imports the image, with its desktop, screen reader and session type settings. */
    static InstallationArchive.Result install(Context c, Jobs.Job job) throws IOException {
        Info info = info(c);
        Log.line(String.format(Locale.ROOT, "Downloading the Arch Linux ARM image of %s: %d MB in %d parts", info.built,
                info.size / 1_000_000, info.parts.size()));
        try (PartsInputStream in = new PartsInputStream(c, info.parts)) {
            return InstallationArchive.importArchive(c, in, false, job, m -> {
                // The rest of the archive (the zstd frame's end), so that every part is checked.
                byte[] skip = new byte[1 << 16];
                while (in.read(skip) >= 0) {
                    // read to the end
                }
                Log.line("Arch Linux ARM image: every part matches its SHA-256");
            }, INSTALLATION, null);
        }
    }

    /**
     * A file of the release from offset. Debug builds: from the folder that files/run/image-folder
     * names instead, when it exists (tests without a published image).
     */
    private static InputStream open(Context ctx, String name, long offset) throws IOException {
        File folder = new File(ctx.getFilesDir(), "run/image-folder");
        if (BuildConfig.DEBUG && folder.isFile()) {
            String dir = new String(java.nio.file.Files.readAllBytes(folder.toPath()), StandardCharsets.UTF_8).trim();
            FileInputStream in = new FileInputStream(new File(dir, name));
            if (in.skip(offset) != offset) {
                in.close();
                throw new IOException("Can't skip to " + offset + " in " + name);
            }
            return in;
        }
        return openUrl(RELEASE + name, offset);
    }

    private static InputStream openUrl(String url, long offset) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(30_000);
        c.setReadTimeout(60_000);
        if (offset > 0) c.setRequestProperty("Range", "bytes=" + offset + "-");
        int code = c.getResponseCode();
        int expected = offset > 0 ? HttpURLConnection.HTTP_PARTIAL : HttpURLConnection.HTTP_OK;
        if (code != expected) {
            c.disconnect();
            throw new StatusException("HTTP " + code + " for " + url);
        }
        // Closing the stream ends the connection.
        return c.getInputStream();
    }

    /** The server's answer is an error, which another attempt doesn't change. */
    private static final class StatusException extends IOException {
        StatusException(String message) {
            super(message);
        }
    }

    /**
     * The parts one after the other. Each part's size and SHA-256 are checked at its end; a failed
     * read continues the part from where it stopped, up to {@link #RETRIES} times.
     */
    private static final class PartsInputStream extends InputStream {
        private final Context context;
        private final List<Part> parts;
        private final MessageDigest digest;
        private int index = -1;
        private Part part;
        private InputStream in;
        /** Bytes of the current part read. */
        private long offset;

        PartsInputStream(Context context, List<Part> parts) {
            this.context = context;
            this.parts = parts;
            try {
                digest = MessageDigest.getInstance("SHA-256");
            } catch (NoSuchAlgorithmException e) {
                throw new IllegalStateException(e);
            }
        }

        @Override
        public int read() throws IOException {
            byte[] b = new byte[1];
            int n = read(b, 0, 1);
            return n <= 0 ? -1 : b[0] & 0xff;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (len == 0) return 0;
            while (true) {
                if (part == null && !next()) return -1;
                // Not past the part's end, whatever the server sends.
                int want = (int) Math.min(len, part.size - offset);
                int n = want == 0 ? -1 : readRetrying(b, off, want);
                if (n > 0) {
                    digest.update(b, off, n);
                    offset += n;
                    return n;
                }
                finishPart();
            }
        }

        private int readRetrying(byte[] b, int off, int len) throws IOException {
            for (int attempt = 0; ; attempt++) {
                try {
                    if (in == null) in = open(context, part.file, offset);
                    int n = in.read(b, off, len);
                    // Only called before the part's end: the connection ended early.
                    if (n < 0) throw new IOException("the connection ended");
                    return n;
                } catch (IOException e) {
                    closeQuietly();
                    if (attempt >= RETRIES || e instanceof StatusException) throw e;
                    Log.line("Arch Linux ARM image: " + part.file + " at " + offset + ": " + e.getMessage() + "; continuing");
                    try {
                        Thread.sleep(2000L << attempt);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        throw new java.io.InterruptedIOException("Canceled");
                    }
                }
            }
        }

        private boolean next() {
            if (index + 1 >= parts.size()) return false;
            part = parts.get(++index);
            offset = 0;
            digest.reset();
            return true;
        }

        /** The current part has ended: it must have its size and SHA-256. */
        private void finishPart() throws IOException {
            closeQuietly();
            StringBuilder hex = new StringBuilder();
            for (byte x : digest.digest()) hex.append(String.format(Locale.ROOT, "%02x", x));
            if (offset != part.size || !hex.toString().equals(part.sha256)) {
                Log.line("Arch Linux ARM image: " + part.file + ": " + offset + " bytes, SHA-256 " + hex);
                throw new InstallationArchive.ShownException(context.getString(R.string.image_checksum_mismatch));
            }
            part = null;
        }

        private void closeQuietly() {
            if (in == null) return;
            try {
                in.close();
            } catch (IOException ignored) {
            }
            in = null;
        }

        @Override
        public void close() {
            closeQuietly();
        }
    }
}
