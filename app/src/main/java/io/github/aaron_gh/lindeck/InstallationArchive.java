package io.github.aaron_gh.lindeck;

import android.content.ContentResolver;
import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;

import com.github.luben.zstd.ZstdInputStream;
import com.github.luben.zstd.ZstdOutputStream;

import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.apache.commons.compress.archivers.tar.TarConstants;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Export and import of an installation: its folder (the system, apps, LINDA and the home folder)
 * and LinDeck's settings, in a tar archive compressed with zstd.
 *
 * <p>The archive's first entry is {@link #MANIFEST}; the installation's files follow under
 * "rootfs/", and {@link #TRAILER} ends it, so that an archive cut short in transfer is refused.
 * Extended attributes in the user namespace (owners and file capabilities of hybrid and gVisor
 * installations) are in libarchive's PAX headers. On import, owners that are the exporting app's UID
 * and GID, and symlinks into its storage (proot's hard links), get this app's, and the files replace
 * the installation's folder only once the whole archive is extracted.
 */
final class InstallationArchive {
    static final String MIME = "application/zstd";
    static final int FORMAT = 1;
    static final String MANIFEST = "lindeck-export.json";
    static final String TRAILER = "lindeck-export-end.json";
    /** In the system an update kept: the folders it moved to the updated one. */
    static final String MOVED_LIST = ".lindeck-moved";
    private static final String ROOT = "rootfs/";
    private static final String XATTR_HEADER = "LIBARCHIVE.xattr.";
    private static final String SCHILY_XATTR = "SCHILY.xattr.";
    /** Weight of each entry in progress, in bytes, so that folders of small files count. */
    private static final long ENTRY_WEIGHT = 4096;
    /** Room left on import beyond the files' sizes: file system blocks and folders. */
    private static final long SPARE_BYTES = 256L << 20;

    /** LinDeck's settings of one installation (Settings.setPerDistribution). */
    static final String[] INSTALLATION_KEYS = {"session_type", "desktop", "screen_reader"};
    /**
     * App settings that an export carries. Settings of the phone (keyboard capture, game controllers,
     * audio input device, updates) are left out.
     */
    static final String[] APP_KEYS = {"remaps", "view_mode", "clipboard_sync", "xkb_layout", "geometry",
            TerminalActivity.PREF_READ_OUTPUT, "session_type", "desktop", "screen_reader"};
    private static final String INPUT_CONFIG = "input.json";

    private InstallationArchive() {
    }

    /** The manifest of an archive: what it holds, from which app and phone. */
    static final class Manifest {
        final JSONObject json;
        /** The archive's, or the one it is imported as (importArchive). */
        Installation installation;
        /** Sizes of the regular files, and the number of entries, when it was written. */
        final long bytes;
        final long entries;

        Manifest(JSONObject json) throws IOException {
            this.json = json;
            int format = json.optInt("format", 0);
            if (format < 1) throw new NotAnArchiveException();
            if (format > FORMAT) throw new NewerFormatException();
            installation = installation(json.optString("installation"));
            if (installation == null) throw new IOException("Unknown installation: " + json.optString("installation"));
            bytes = json.optLong("bytes");
            entries = json.optLong("entries");
        }

        long created() {
            return json.optLong("created");
        }

        String appVersion() {
            return json.optString("app");
        }

        boolean hasAppSettings() {
            return json.optJSONObject("appSettings") != null;
        }
    }

    /** The file isn't a LinDeck export. */
    static final class NotAnArchiveException extends IOException {
        NotAnArchiveException() {
            super("Not a LinDeck installation export");
        }
    }

    /** The export is from a later LinDeck with a format this one doesn't read. */
    static final class NewerFormatException extends IOException {
        NewerFormatException() {
            super("The export needs a newer LinDeck");
        }
    }

    /** A failure whose message is for the user: the job shows it. */
    static final class ShownException extends IOException {
        ShownException(String message) {
            super(message);
        }
    }

    /** What an import did. */
    static final class Result {
        final Installation installation;
        /** NixOS: the system has to be built again with this app's IDs (Set Up LinDeck's Session). */
        final boolean nixosRebuild;

        Result(Installation installation, boolean nixosRebuild) {
            this.installation = installation;
            this.nixosRebuild = nixosRebuild;
        }
    }

    /** The installation with exactly this ID, or null. */
    static Installation installation(String id) {
        for (Installation i : Installation.values()) if (i.id.equals(id)) return i;
        return null;
    }

    /** "lindeck-debian-hybrid-2026-12-13.tar.zst". */
    static String fileName(Installation d, long time) {
        return "lindeck-" + d.id + "-" + new java.text.SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(new Date(time))
                + ".tar.zst";
    }

    // Export.

    /** Writes the installation and the settings to uri, which is deleted when the export fails. */
    static void export(Context c, Installation d, Uri uri, Jobs.Job job) throws IOException {
        Paths paths = new Paths(c, d);
        if (!paths.rootfsInstalled()) throw new IOException(d.label + " is not installed");
        ContentResolver resolver = c.getContentResolver();
        try {
            step(job, 1, 2, c.getString(R.string.job_step_count_files));
            long[] totals = new long[2];
            scan(paths.rootfs, "", totals, job);
            JSONObject manifest = manifest(c, d, paths, totals[0], totals[1]);
            step(job, 2, 2, c.getString(R.string.job_step_write_archive));
            write(resolver, uri, paths, manifest, totals, job);
            Log.line(d.label + " exported");
        } catch (IOException | RuntimeException ex) {
            // The file picker made the file; an export that didn't finish leaves none.
            try {
                if (ContentResolver.SCHEME_FILE.equals(uri.getScheme())) new File(uri.getPath()).delete();
                else DocumentsContract.deleteDocument(resolver, uri);
            } catch (Exception ignored) {
            }
            throw ex;
        }
    }

    private static void write(ContentResolver resolver, Uri uri, Paths paths, JSONObject manifest, long[] totals,
                              Jobs.Job job) throws IOException {
        try (OutputStream doc = resolver.openOutputStream(uri, "w")) {
            if (doc == null) throw new IOException("Can't open " + uri);
            ZstdOutputStream zstd = new ZstdOutputStream(new BufferedOutputStream(doc, 1 << 20), 3);
            zstd.setWorkers(Runtime.getRuntime().availableProcessors());
            try (TarArchiveOutputStream tar = newTar(zstd)) {
                putFile(tar, MANIFEST, manifest.toString().getBytes(StandardCharsets.UTF_8));
                Exporter e = new Exporter(tar, job, totals[0], totals[1]);
                e.add(paths.rootfs, "");
                String trailer = "{\"entries\": " + e.entries + ", \"skipped\": " + e.skipped + "}";
                putFile(tar, TRAILER, trailer.getBytes(StandardCharsets.UTF_8));
                tar.finish();
                if (e.skipped > 0) Log.line(e.skipped + " files left out of the export");
                Log.line(e.entries + " files written");
            }
        }
    }

    static TarArchiveOutputStream newTar(OutputStream out) {
        TarArchiveOutputStream tar = new TarArchiveOutputStream(out, "UTF-8");
        tar.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX);
        tar.setBigNumberMode(TarArchiveOutputStream.BIGNUMBER_POSIX);
        tar.setAddPaxHeadersForNonAsciiNames(true);
        return tar;
    }

    private static void putFile(TarArchiveOutputStream tar, String name, byte[] data) throws IOException {
        TarArchiveEntry e = new TarArchiveEntry(name);
        e.setSize(data.length);
        e.setModTime(new Date());
        tar.putArchiveEntry(e);
        tar.write(data);
        tar.closeArchiveEntry();
    }

    private static JSONObject manifest(Context c, Installation d, Paths paths, long bytes, long entries) throws IOException {
        try {
            JSONObject m = new JSONObject()
                    .put("format", FORMAT)
                    .put("app", BuildConfig.VERSION_NAME)
                    .put("installation", d.id)
                    .put("label", d.label)
                    .put("created", System.currentTimeMillis())
                    .put("rootfs", paths.rootfs.getAbsolutePath())
                    .put("rootfsCanonical", paths.rootfs.getCanonicalPath())
                    .put("uid", android.os.Process.myUid())
                    .put("gid", Os.getgid())
                    .put("bytes", bytes)
                    .put("entries", entries);
            JSONObject own = new JSONObject();
            own.put("session_type", Settings.console(c, d) ? "console" : "desktop");
            own.put("desktop", Settings.desktop(c, d));
            own.put("screen_reader", Settings.screenReader(c, d));
            m.put("settings", own);
            JSONObject app = new JSONObject();
            Map<String, ?> all = Settings.prefs(c).getAll();
            for (String k : APP_KEYS) if (all.containsKey(k)) app.put(k, all.get(k));
            File input = new File(c.getFilesDir(), INPUT_CONFIG);
            if (input.isFile()) {
                app.put(INPUT_CONFIG, new JSONObject(new String(Files.readAllBytes(input.toPath()), StandardCharsets.UTF_8)));
            }
            m.put("appSettings", app);
            return m;
        } catch (JSONException e) {
            throw new IOException(e);
        }
    }

    /** Counts the entries and the bytes of regular files that {@link Exporter} writes. */
    private static void scan(File f, String rel, long[] totals, Jobs.Job job) {
        checkCanceled(job);
        StructStat st;
        try {
            st = Os.lstat(f.getPath());
        } catch (ErrnoException e) {
            return;
        }
        if (OsConstants.S_ISREG(st.st_mode)) totals[0] += st.st_size;
        else if (!OsConstants.S_ISDIR(st.st_mode) && !OsConstants.S_ISLNK(st.st_mode)) return;
        totals[1]++;
        if (!OsConstants.S_ISDIR(st.st_mode) || leftOut(rel)) return;
        String[] kids = list(f, st.st_mode);
        if (kids != null) for (String k : kids) scan(new File(f, k), child(rel, k), totals, job);
    }

    /** /tmp's files are left out: sockets, locks and the files of programs that ran. */
    private static boolean leftOut(String rel) {
        return rel.equals("tmp");
    }

    private static String child(String rel, String name) {
        return rel.isEmpty() ? name : rel + "/" + name;
    }

    /** A folder's names, with read and search permission for the owner while it is listed. */
    private static String[] list(File dir, int mode) {
        if ((mode & 0500) == 0500) return dir.list();
        try {
            Os.chmod(dir.getPath(), (mode & 07777) | 0700);
            return dir.list();
        } catch (ErrnoException e) {
            return null;
        } finally {
            chmodQuietly(dir, mode & 07777);
        }
    }

    private static final class Exporter {
        private final TarArchiveOutputStream tar;
        private final Jobs.Job job;
        private final double total;
        private final byte[] buf = new byte[1 << 16];
        private long bytes;
        long entries;
        int skipped;

        Exporter(TarArchiveOutputStream tar, Jobs.Job job, long totalBytes, long totalEntries) {
            this.tar = tar;
            this.job = job;
            total = Math.max(1, totalBytes + totalEntries * ENTRY_WEIGHT);
        }

        void add(File f, String rel) throws IOException {
            checkCanceled(job);
            StructStat st;
            try {
                st = Os.lstat(f.getPath());
            } catch (ErrnoException e) {
                skip(rel, e.getMessage());
                return;
            }
            String name = ROOT + rel;
            int mode = st.st_mode;
            if (OsConstants.S_ISDIR(mode)) {
                TarArchiveEntry e = new TarArchiveEntry(rel.isEmpty() ? ROOT : name + "/", TarConstants.LF_DIR);
                attributes(e, f, st);
                tar.putArchiveEntry(e);
                tar.closeArchiveEntry();
                added(0);
                if (leftOut(rel)) return;
                String[] kids = list(f, mode);
                if (kids == null) {
                    skip(rel, "can't be listed");
                    return;
                }
                java.util.Arrays.sort(kids);
                for (String k : kids) add(new File(f, k), child(rel, k));
            } else if (OsConstants.S_ISLNK(mode)) {
                String target;
                try {
                    target = Os.readlink(f.getPath());
                } catch (ErrnoException e) {
                    skip(rel, e.getMessage());
                    return;
                }
                TarArchiveEntry e = new TarArchiveEntry(name, TarConstants.LF_SYMLINK);
                e.setLinkName(target);
                e.setMode(mode & 07777);
                e.setModTime(st.st_mtime * 1000L);
                tar.putArchiveEntry(e);
                tar.closeArchiveEntry();
                added(0);
            } else if (OsConstants.S_ISREG(mode)) {
                InputStream in;
                try {
                    in = open(f, mode);
                } catch (IOException e) {
                    skip(rel, e.getMessage());
                    return;
                }
                try (InputStream file = in) {
                    TarArchiveEntry e = new TarArchiveEntry(name);
                    attributes(e, f, st);
                    e.setSize(st.st_size);
                    tar.putArchiveEntry(e);
                    // The size is the entry's: a file that changes now is cut or padded to it.
                    long left = st.st_size;
                    while (left > 0) {
                        int n = file.read(buf, 0, (int) Math.min(buf.length, left));
                        if (n < 0) break;
                        tar.write(buf, 0, n);
                        left -= n;
                        moved(n);
                    }
                    if (left > 0) {
                        Log.line("Changed during the export: /" + rel);
                        java.util.Arrays.fill(buf, (byte) 0);
                        while (left > 0) {
                            int n = (int) Math.min(buf.length, left);
                            tar.write(buf, 0, n);
                            left -= n;
                        }
                    }
                    tar.closeArchiveEntry();
                }
                added(0);
            }
            // Sockets, FIFOs and devices are made by the programs that use them.
        }

        private void attributes(TarArchiveEntry e, File f, StructStat st) {
            e.setMode(st.st_mode & 07777);
            e.setModTime(st.st_mtime * 1000L);
            e.setUserId(0);
            e.setGroupId(0);
            e.setUserName("");
            e.setGroupName("");
            for (Map.Entry<String, byte[]> x : userXattrs(f).entrySet()) addXattr(e, x.getKey(), x.getValue());
        }

        private void skip(String rel, String why) {
            skipped++;
            if (skipped <= 50) Log.line("Left out of the export: /" + rel + " (" + why + ")");
        }

        private void added(long n) {
            entries++;
            bytes += ENTRY_WEIGHT + n;
            Jobs.within(job, bytes / total);
        }

        private void moved(long n) {
            bytes += n;
            Jobs.within(job, bytes / total);
        }
    }

    /** Opens a file to read it, with read permission for the owner while it is opened. */
    private static InputStream open(File f, int mode) throws IOException {
        if ((mode & 0400) != 0) return new FileInputStream(f);
        try {
            Os.chmod(f.getPath(), (mode & 07777) | 0400);
            return new FileInputStream(f);
        } catch (ErrnoException e) {
            throw new IOException(e.getMessage(), e);
        } finally {
            chmodQuietly(f, mode & 07777);
        }
    }

    /** The extended attributes in the user namespace of a file or folder (not a symlink's own). */
    private static Map<String, byte[]> userXattrs(File f) {
        Map<String, byte[]> out = new LinkedHashMap<>();
        String[] names;
        try {
            names = Os.listxattr(f.getPath());
        } catch (ErrnoException e) {
            return out;
        }
        for (String n : names) {
            if (!n.startsWith("user.")) continue;
            try {
                out.put(n, Os.getxattr(f.getPath(), n));
            } catch (ErrnoException ignored) {
            }
        }
        return out;
    }

    /** An extended attribute in libarchive's PAX header, which holds any bytes (base64). */
    static void addXattr(TarArchiveEntry e, String name, byte[] value) {
        e.addPaxHeader(XATTR_HEADER + encodeXattrName(name), Base64.getEncoder().encodeToString(value));
    }

    /** libarchive's encoding of an attribute name in a PAX header key: %XX for '%', '=' and bytes outside ASCII's printable range. */
    static String encodeXattrName(String name) {
        StringBuilder sb = new StringBuilder();
        for (byte b : name.getBytes(StandardCharsets.UTF_8)) {
            int v = b & 0xff;
            if (v <= 0x20 || v >= 0x7f || v == '%' || v == '=') sb.append(String.format(Locale.ROOT, "%%%02X", v));
            else sb.append((char) v);
        }
        return sb.toString();
    }

    static String decodeXattrName(String encoded) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (int i = 0; i < encoded.length(); i++) {
            char ch = encoded.charAt(i);
            if (ch == '%' && i + 2 < encoded.length()) {
                try {
                    out.write(Integer.parseInt(encoded.substring(i + 1, i + 3), 16));
                    i += 2;
                    continue;
                } catch (NumberFormatException ignored) {
                }
            }
            byte[] b = String.valueOf(ch).getBytes(StandardCharsets.UTF_8);
            out.write(b, 0, b.length);
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    /** An entry's extended attributes in the user namespace, from libarchive's or star's PAX headers. */
    static Map<String, byte[]> xattrs(TarArchiveEntry e) {
        Map<String, byte[]> out = new LinkedHashMap<>();
        for (Map.Entry<String, String> h : e.getExtraPaxHeaders().entrySet()) {
            String key = h.getKey();
            if (key.startsWith(XATTR_HEADER)) {
                try {
                    out.put(decodeXattrName(key.substring(XATTR_HEADER.length())), Base64.getDecoder().decode(h.getValue()));
                } catch (IllegalArgumentException ignored) {
                }
            } else if (key.startsWith(SCHILY_XATTR)) {
                String name = key.substring(SCHILY_XATTR.length());
                if (!out.containsKey(name)) out.put(name, h.getValue().getBytes(StandardCharsets.UTF_8));
            }
        }
        out.keySet().removeIf(n -> !n.startsWith("user."));
        return out;
    }

    // Import.

    /**
     * Reads the manifest at the start of an archive. LinDeck up to 0.3.2 exported its image as Arch
     * Linux ARM: the archive's files tell which it is.
     */
    static Manifest readManifest(Context c, Uri uri) throws IOException {
        try (InputStream in = c.getContentResolver().openInputStream(uri)) {
            if (in == null) throw new IOException("Can't open " + uri);
            TarArchiveInputStream tar = openTar(in);
            Manifest m = readManifest(tar);
            if (m.installation == Installation.of(Distribution.ARCH, SandboxMode.PROOT) && hasImageMarker(tar)) {
                m.installation = ArchImage.INSTALLATION;
            }
            return m;
        }
    }

    /**
     * Whether the image's marker file is among an archive's files. Each folder's names are sorted
     * (Exporter), so the search ends where the marker would be, near the start.
     */
    static boolean hasImageMarker(TarArchiveInputStream tar) throws IOException {
        String marker = ROOT + ArchImage.MARKER;
        TarArchiveEntry e;
        while ((e = tar.getNextEntry()) != null) {
            String name = e.getName();
            if (name.equals(marker)) return true;
            // "/" sorts before every other character, as a folder's files follow the folder.
            if (name.startsWith(ROOT) && name.replace('/', '\0').compareTo(marker.replace('/', '\0')) > 0) return false;
        }
        return false;
    }

    private static TarArchiveInputStream openTar(InputStream in) throws IOException {
        BufferedInputStream buffered = new BufferedInputStream(in, 1 << 16);
        // zstd's frame magic number: 28 B5 2F FD.
        buffered.mark(4);
        byte[] magic = new byte[4];
        int n = buffered.read(magic);
        buffered.reset();
        if (n < 4 || (magic[0] & 0xff) != 0x28 || (magic[1] & 0xff) != 0xb5 || (magic[2] & 0xff) != 0x2f
                || (magic[3] & 0xff) != 0xfd) {
            throw new NotAnArchiveException();
        }
        return new TarArchiveInputStream(new BufferedInputStream(new ZstdInputStream(buffered), 1 << 16), "UTF-8");
    }

    private static Manifest readManifest(TarArchiveInputStream tar) throws IOException {
        TarArchiveEntry e;
        try {
            e = tar.getNextEntry();
        } catch (IOException ex) {
            throw new NotAnArchiveException();
        }
        if (e == null || !MANIFEST.equals(e.getName()) || e.getSize() > (16 << 20)) throw new NotAnArchiveException();
        try {
            return new Manifest(new JSONObject(new String(readAll(tar), StandardCharsets.UTF_8)));
        } catch (JSONException ex) {
            throw new NotAnArchiveException();
        }
    }

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        return out.toByteArray();
    }

    /**
     * Extracts an archive beside the installation's folder, then puts it in the folder's place. The
     * installation's settings are imported, and LinDeck's own when appSettings is true.
     */
    /** Checks an archive once its files are extracted, before they replace the installation's. */
    interface Check {
        void verify(Manifest m) throws IOException;
    }

    static Result importArchive(Context c, Uri uri, boolean appSettings, Jobs.Job job) throws IOException {
        Installation as = readManifest(c, uri).installation;
        try (InputStream raw = c.getContentResolver().openInputStream(uri)) {
            if (raw == null) throw new IOException("Can't open " + uri);
            return importArchive(c, raw, appSettings, job, null, as, null);
        }
    }

    /**
     * A system update (ArchImage.update): the new files replace the installation's system, and the
     * user's files carry over.
     */
    interface Update {
        /** Copies what carries over from the installation (current) into the new files; nothing is moved. */
        void copy(File current, File incoming) throws IOException;

        /**
         * Folders moved from the installation into the new files, last before the new files go in
         * place, and moved back when that fails: the home folders.
         */
        String[] moved();

        /** Where the installation's previous files are kept, for returning to them. */
        File keep();
    }

    /**
     * Imports the archive read from raw as the installation given, which has the archive's
     * distribution and mode; check, when given, can refuse it before it is put in place. With update, the
     * installation's files are kept in update.keep() instead of deleted, update's folders carry over,
     * and LinDeck's settings stay as they are.
     */
    static Result importArchive(Context c, InputStream raw, boolean appSettings, Jobs.Job job, Check check,
            Installation d, Update update) throws IOException {
        File files = c.getFilesDir();
        TarArchiveInputStream tar = openTar(raw);
        Manifest m = readManifest(tar);
        if (m.installation.distribution != d.distribution || m.installation.mode != d.mode) {
            throw new IOException("The archive is of " + m.installation.label + ", not of " + d.label);
        }
        m.installation = d;
        Paths paths = new Paths(c, d);
        File target = paths.rootfs;
        File incoming = new File(files, d.dir + ".import");
        File previous = new File(files, d.dir + ".previous");
        boolean replace = target.exists();
        if (update != null && !replace) throw new IOException(d.label + " is not installed");
        int steps = replace && update == null ? 2 : 1;
        step(job, 1, steps, c.getString(R.string.job_step_extract_files));
        RootfsInstaller.deleteTree(incoming);
        RootfsInstaller.deleteTree(previous);
        long need = m.bytes + m.entries * ENTRY_WEIGHT + SPARE_BYTES;
        long free = files.getUsableSpace();
        if (need > free) {
            throw new ShownException(c.getString(replace ? R.string.import_no_space_replace : R.string.import_no_space,
                    android.text.format.Formatter.formatShortFileSize(c, need),
                    android.text.format.Formatter.formatShortFileSize(c, free), d.label));
        }
        Importer imp = new Importer(m, incoming, target, job);
        boolean nixosRebuild;
        try {
            imp.extract(tar);
            Log.line(imp.entries + " files extracted");
            if (check != null) check.verify(m);
            nixosRebuild = adapt(d, incoming, m);
            if (update != null) update.copy(target, incoming);
        } catch (IOException | RuntimeException e) {
            RootfsInstaller.deleteTree(incoming);
            throw e;
        }
        File kept = update != null ? update.keep() : previous;
        List<String> moved = new ArrayList<>();
        if (update != null) {
            RootfsInstaller.deleteTree(kept);
            for (String name : update.moved()) {
                File from = new File(target, name);
                if (!from.exists()) continue;
                File to = new File(incoming, name);
                RootfsInstaller.deleteTree(to);
                try {
                    move(from, to);
                } catch (IOException e) {
                    moveBack(moved, incoming, target);
                    RootfsInstaller.deleteTree(incoming);
                    throw e;
                }
                moved.add(name);
            }
        }
        if (replace) {
            // The previous files are deleted once the new ones are in place (an update keeps them).
            try {
                move(target, kept);
            } catch (IOException e) {
                moveBack(moved, incoming, target);
                RootfsInstaller.deleteTree(incoming);
                throw e;
            }
        }
        try {
            move(incoming, target);
        } catch (IOException e) {
            if (replace) kept.renameTo(target);
            moveBack(moved, incoming, target);
            RootfsInstaller.deleteTree(incoming);
            throw e;
        }
        Log.line(d.label + (update != null ? " updated; the previous system is in " + kept : " imported"));
        if (update != null) {
            // What Return to the Previous System moves back (ArchImage.rollback).
            Files.write(new File(kept, MOVED_LIST).toPath(), String.join("\n", moved).getBytes(StandardCharsets.UTF_8));
            return new Result(d, nixosRebuild);
        }
        applySettings(c, m, appSettings);
        if (replace) {
            step(job, 2, 2, c.getString(R.string.job_step_delete_previous));
            long total = RootfsInstaller.countTree(previous);
            long[] done = {0};
            RootfsInstaller.deleteTree(previous, () -> {
                if (++done[0] % 200 == 0 && total > 0) Jobs.within(job, (double) done[0] / total);
            });
        }
        return new Result(d, nixosRebuild);
    }

    /** Moves an update's carried folders back from the new files to the installation. */
    private static void moveBack(List<String> moved, File incoming, File target) {
        for (String name : moved) {
            File back = new File(target, name);
            RootfsInstaller.deleteTree(back);
            try {
                move(new File(incoming, name), back);
            } catch (IOException e) {
                Log.line(e.getMessage());
            }
        }
    }

    /** Renames a file or folder; the exception has Android's reason, which File.renameTo doesn't give. */
    static void move(File from, File to) throws IOException {
        try {
            Os.rename(from.getPath(), to.getPath());
        } catch (ErrnoException e) {
            throw new IOException("Can't move " + from + " to " + to + ": " + e.getMessage(), e);
        }
    }

    /** Deletes what an import that ended early left beside the installations' folders. */
    static void deleteLeftovers(Context c) {
        for (Installation d : Installation.values()) {
            for (String suffix : new String[]{".import", ".previous"}) {
                File f = new File(c.getFilesDir(), d.dir + suffix);
                if (f.exists()) RootfsInstaller.deleteTree(f);
            }
        }
    }

    private static final class Importer {
        private final Manifest manifest;
        private final File dir;
        private final String dirCanonical;
        /** The exporting app's folder paths, absolute and canonical, and this app's. */
        private final String[] oldRoots;
        private final String[] newRoots;
        private final boolean sandboxed;
        private final int oldUid;
        private final int oldGid;
        private final int uid;
        private final int gid;
        private final Jobs.Job job;
        private final double total;
        private final byte[] buf = new byte[1 << 16];
        private final List<Object[]> dirs = new ArrayList<>();
        private String checkedParent;
        private long progress;
        private int xattrErrors;
        long entries;

        Importer(Manifest m, File dir, File target, Jobs.Job job) throws IOException {
            manifest = m;
            this.dir = dir;
            dir.mkdirs();
            dirCanonical = dir.getCanonicalPath();
            oldRoots = new String[]{m.json.optString("rootfsCanonical"), m.json.optString("rootfs")};
            newRoots = new String[]{target.getCanonicalPath(), target.getAbsolutePath()};
            sandboxed = m.installation.sandboxed();
            oldUid = m.json.optInt("uid", -1);
            oldGid = m.json.optInt("gid", -1);
            uid = android.os.Process.myUid();
            gid = Os.getgid();
            this.job = job;
            total = Math.max(1, m.bytes + m.entries * ENTRY_WEIGHT);
        }

        void extract(TarArchiveInputStream tar) throws IOException {
            JSONObject trailer = null;
            TarArchiveEntry e;
            while ((e = tar.getNextEntry()) != null) {
                checkCanceled(job);
                String name = e.getName();
                if (name.equals(TRAILER)) {
                    try {
                        trailer = new JSONObject(new String(readAll(tar), StandardCharsets.UTF_8));
                    } catch (JSONException ex) {
                        throw new IOException("Damaged archive end");
                    }
                    continue;
                }
                if (!name.startsWith(ROOT)) continue;
                String rel = name.substring(ROOT.length());
                while (rel.endsWith("/")) rel = rel.substring(0, rel.length() - 1);
                checkName(rel);
                File out = rel.isEmpty() ? dir : new File(dir, rel);
                if (!rel.isEmpty()) checkParent(out.getParentFile());
                int mode = e.getMode() & 07777;
                if (e.isDirectory()) {
                    if (!out.isDirectory() && !out.mkdirs()) throw new IOException("Can't make /" + rel);
                    setXattrs(out, e);
                    dirs.add(new Object[]{out, mode, e.getModTime().getTime()});
                } else if (e.isSymbolicLink()) {
                    out.getParentFile().mkdirs();
                    try {
                        Os.symlink(relink(e.getLinkName(), oldRoots, newRoots), out.getPath());
                    } catch (ErrnoException ex) {
                        throw new IOException("symlink /" + rel + ": " + ex.getMessage(), ex);
                    }
                } else if (e.isFile()) {
                    out.getParentFile().mkdirs();
                    try (OutputStream os = new FileOutputStream(out)) {
                        int n;
                        while ((n = tar.read(buf)) > 0) {
                            os.write(buf, 0, n);
                            moved(n);
                        }
                    }
                    setXattrs(out, e);
                    chmodQuietly(out, mode);
                    out.setLastModified(e.getModTime().getTime());
                } else {
                    continue;
                }
                entries++;
                moved(ENTRY_WEIGHT);
            }
            if (trailer == null) throw new IOException("The archive is incomplete: its end is missing");
            if (trailer.optLong("entries", -1) != entries) {
                throw new IOException("The archive is incomplete: " + entries + " of " + trailer.optLong("entries") + " files");
            }
            for (int i = dirs.size() - 1; i >= 0; i--) {
                File f = (File) dirs.get(i)[0];
                chmodQuietly(f, (Integer) dirs.get(i)[1]);
                f.setLastModified((Long) dirs.get(i)[2]);
            }
        }

        private void checkName(String rel) throws IOException {
            if (rel.startsWith("/")) throw new IOException("Unsafe path in archive: " + rel);
            for (String part : rel.split("/")) {
                if (part.equals("..")) throw new IOException("Unsafe path in archive: " + rel);
            }
        }

        /** An entry's folder is inside the extracted files, with symlinks followed. */
        private void checkParent(File parent) throws IOException {
            String path = parent.getPath();
            if (path.equals(checkedParent)) return;
            String canonical = parent.getCanonicalPath();
            if (!canonical.equals(dirCanonical) && !canonical.startsWith(dirCanonical + File.separator)) {
                throw new IOException("Unsafe path in archive: " + path);
            }
            checkedParent = path;
        }

        private void setXattrs(File f, TarArchiveEntry e) {
            for (Map.Entry<String, byte[]> x : xattrs(e).entrySet()) {
                byte[] value = x.getValue();
                if (sandboxed && RootfsInstaller.OWNER_XATTR.equals(x.getKey())) {
                    String owner = new String(value, StandardCharsets.UTF_8);
                    value = remapOwner(owner, oldUid, oldGid, uid, gid).getBytes(StandardCharsets.UTF_8);
                }
                try {
                    Os.setxattr(f.getPath(), x.getKey(), value, 0);
                } catch (ErrnoException ex) {
                    if (++xattrErrors <= 20) Log.line("Attribute " + x.getKey() + " of " + f + ": " + ex.getMessage());
                }
            }
        }

        private void moved(long n) {
            progress += n;
            Jobs.within(job, progress / total);
        }
    }

    /**
     * A symlink's target in this app's storage, for one into the exporting app's: oldRoots[i] (the
     * canonical path, then the absolute one) becomes newRoots[i].
     */
    static String relink(String target, String[] oldRoots, String[] newRoots) {
        for (int i = 0; i < oldRoots.length; i++) {
            String old = oldRoots[i];
            if (old == null || old.isEmpty()) continue;
            if (target.equals(old) || target.startsWith(old + "/")) return newRoots[i] + target.substring(old.length());
        }
        return target;
    }

    /** An owner attribute ("UID:GID") with the exporting app's IDs replaced by this app's. */
    static String remapOwner(String owner, int oldUid, int oldGid, int uid, int gid) {
        String[] parts = owner.split(":", -1);
        if (parts.length != 2) return owner;
        try {
            long u = Long.parseLong(parts[0]);
            long g = Long.parseLong(parts[1]);
            if (u == oldUid) u = uid;
            if (g == oldGid) g = gid;
            return u + ":" + g;
        } catch (NumberFormatException e) {
            return owner;
        }
    }

    /**
     * Changes of the imported files for this phone: Android's groups of this app in /etc/group, and
     * on NixOS this app's IDs in LinDeck's configuration. Returns true when NixOS needs a rebuild.
     */
    private static boolean adapt(Installation d, File rootfs, Manifest m) throws IOException {
        if (d.distribution != Distribution.NIXOS) {
            RootfsInstaller.addAndroidGroups(new File(rootfs, "etc"));
            return false;
        }
        File local = new File(rootfs, "etc/nixos/lindeck-local.nix");
        if (!local.isFile()) return false;
        String text = new String(Files.readAllBytes(local.toPath()), StandardCharsets.UTF_8);
        String changed = setNixId(setNixId(text, "uid", android.os.Process.myUid()), "gid", Os.getgid());
        if (changed.equals(text)) return false;
        Files.write(local.toPath(), changed.getBytes(StandardCharsets.UTF_8));
        Log.line("NixOS: LinDeck's IDs in /etc/nixos/lindeck-local.nix changed; Set Up LinDeck's Session builds the system with them");
        return true;
    }

    /** "lindeck.uid = 10234;" with another ID. */
    static String setNixId(String text, String key, int id) {
        Matcher matcher = Pattern.compile("(lindeck\\." + key + "\\s*=\\s*)\\d+(\\s*;)").matcher(text);
        return matcher.replaceAll("$1" + id + "$2");
    }

    private static void applySettings(Context c, Manifest m, boolean appSettings) {
        SharedPreferences.Editor edit = Settings.prefs(c).edit();
        JSONObject own = m.json.optJSONObject("settings");
        if (own != null) {
            for (String k : INSTALLATION_KEYS) {
                String v = own.optString(k, null);
                if (v != null) edit.putString(k + "." + m.installation.id, v);
            }
        }
        JSONObject app = appSettings ? m.json.optJSONObject("appSettings") : null;
        if (app != null) {
            for (String k : APP_KEYS) {
                Object v = app.opt(k);
                if (v instanceof Boolean) edit.putBoolean(k, (Boolean) v);
                else if (v instanceof Integer) edit.putInt(k, (Integer) v);
                else if (v instanceof String) edit.putString(k, (String) v);
            }
        }
        edit.commit();
        if (app == null) return;
        Settings.reloadRemaps(c);
        JSONObject input = app.optJSONObject(INPUT_CONFIG);
        if (input != null) {
            try {
                Files.write(new File(c.getFilesDir(), INPUT_CONFIG).toPath(), input.toString().getBytes(StandardCharsets.UTF_8));
                Context appContext = c.getApplicationContext();
                new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> InputConfig.get(appContext).reload());
            } catch (IOException e) {
                Log.line("Input profiles: " + e.getMessage());
            }
        }
        Log.line("LinDeck's settings imported");
    }

    // Shared.

    private static void step(Jobs.Job job, int index, int count, String text) {
        if (job != null) Jobs.step(job, index, count, text);
    }

    private static void checkCanceled(Jobs.Job job) {
        if (job != null && job.canceled) throw new CancellationException("Canceled");
    }

    private static void chmodQuietly(File f, int mode) {
        try {
            Os.chmod(f.getPath(), mode);
        } catch (ErrnoException ignored) {
        }
    }
}
