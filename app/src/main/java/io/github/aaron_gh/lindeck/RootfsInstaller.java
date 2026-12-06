package io.github.aaron_gh.lindeck;

import android.system.ErrnoException;
import android.system.Os;

import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.zip.GZIPInputStream;

/**
 * Downloads Debian's official arm64 container image (Docker Hub library/debian) and extracts its
 * layers into the rootfs directory. Each layer is verified against its sha256 digest from the
 * manifest while it is extracted; a mismatch deletes the rootfs.
 */
final class RootfsInstaller {
    static final String IMAGE = "library/debian";
    static final String TAG = "trixie";
    private static final String REGISTRY = "https://registry-1.docker.io/v2/";
    private static final String INDEX_TYPES = "application/vnd.oci.image.index.v1+json, "
            + "application/vnd.docker.distribution.manifest.list.v2+json";
    private static final String MANIFEST_TYPES = "application/vnd.oci.image.manifest.v1+json, "
            + "application/vnd.docker.distribution.manifest.v2+json";

    private final Paths paths;
    private String token;

    RootfsInstaller(Paths paths) {
        this.paths = paths;
    }

    void install() throws IOException {
        if (paths.rootfs.exists()) {
            Log.line("Removing incomplete rootfs");
            deleteTree(paths.rootfs);
        }
        try {
            token = new JSONObject(getText("https://auth.docker.io/token?service=registry.docker.io&scope=repository:"
                    + IMAGE + ":pull", null)).getString("token");
            JSONObject index = new JSONObject(getText(REGISTRY + IMAGE + "/manifests/" + TAG, INDEX_TYPES));
            String manifestDigest = null;
            JSONArray manifests = index.getJSONArray("manifests");
            for (int i = 0; i < manifests.length(); i++) {
                JSONObject m = manifests.getJSONObject(i);
                JSONObject p = m.optJSONObject("platform");
                if (p != null && "arm64".equals(p.optString("architecture")) && "linux".equals(p.optString("os"))) {
                    manifestDigest = m.getString("digest");
                    break;
                }
            }
            if (manifestDigest == null) throw new IOException("No linux/arm64 image for debian:" + TAG);
            JSONObject manifest = new JSONObject(getText(REGISTRY + IMAGE + "/manifests/" + manifestDigest, MANIFEST_TYPES));
            JSONArray layers = manifest.getJSONArray("layers");
            paths.rootfs.mkdirs();
            for (int i = 0; i < layers.length(); i++) {
                JSONObject layer = layers.getJSONObject(i);
                String digest = layer.getString("digest");
                Log.line(String.format(Locale.ROOT, "Downloading layer %d of %d, %d MB", i + 1, layers.length(),
                        layer.optLong("size") / 1_000_000));
                extractLayer(digest, layer.optLong("size"));
            }
        } catch (JSONException e) {
            throw new IOException("Unexpected registry response: " + e.getMessage(), e);
        }
        configure();
        Files.write(new File(paths.rootfs, ".lindeck-installed").toPath(), (IMAGE + ":" + TAG + "\n").getBytes(StandardCharsets.UTF_8));
        Log.line("Debian " + TAG + " extracted");
    }

    private void extractLayer(String digest, long size) throws IOException {
        if (!digest.startsWith("sha256:")) throw new IOException("Unsupported digest " + digest);
        MessageDigest sha;
        try {
            sha = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IOException(e);
        }
        HttpURLConnection c = open(REGISTRY + IMAGE + "/blobs/" + digest, null);
        try (InputStream raw = new BufferedInputStream(c.getInputStream(), 1 << 16)) {
            DigestInputStream counted = new DigestInputStream(raw, sha);
            ProgressInputStream progress = new ProgressInputStream(counted, size);
            extractTar(new TarArchiveInputStream(new GZIPInputStream(progress, 1 << 16)));
            // Read any remaining bytes so the digest covers the whole blob.
            byte[] skip = new byte[1 << 16];
            while (counted.read(skip) >= 0) {
                // drain
            }
        } finally {
            c.disconnect();
        }
        String actual = "sha256:" + hex(sha.digest());
        if (!actual.equals(digest)) {
            deleteTree(paths.rootfs);
            throw new IOException("Layer digest mismatch: expected " + digest + ", got " + actual);
        }
    }

    private void extractTar(TarArchiveInputStream tar) throws IOException {
        String root = paths.rootfs.getCanonicalPath() + File.separator;
        List<Object[]> dirModes = new ArrayList<>();
        TarArchiveEntry e;
        byte[] buf = new byte[1 << 16];
        while ((e = tar.getNextEntry()) != null) {
            String name = e.getName();
            while (name.startsWith("./")) name = name.substring(2);
            if (name.isEmpty() || name.equals(".")) continue;
            File out = new File(paths.rootfs, name);
            String outPath = out.getCanonicalPath();
            // getCanonicalPath resolves symlinks already extracted; check the parent path textually
            // as well so an entry cannot escape through "..".
            if (name.contains("../") || name.startsWith("/")) throw new IOException("Unsafe path in layer: " + name);
            String base = new File(paths.rootfs, name).getAbsolutePath();
            if (!base.startsWith(paths.rootfs.getAbsolutePath() + File.separator)) {
                throw new IOException("Unsafe path in layer: " + name);
            }
            int mode = e.getMode() & 07777;
            File parent = out.getParentFile();
            if (parent != null) parent.mkdirs();
            if (out.getName().startsWith(".wh.")) {
                // OCI whiteout in an upper layer: delete the named file.
                deleteTree(new File(parent, out.getName().substring(4)));
                continue;
            }
            if (e.isDirectory()) {
                out.mkdirs();
                dirModes.add(new Object[]{out, mode | 0700});
            } else if (e.isSymbolicLink()) {
                deleteQuietly(out);
                symlink(e.getLinkName(), out);
            } else if (e.isLink()) {
                String target = e.getLinkName();
                while (target.startsWith("./")) target = target.substring(2);
                File src = new File(paths.rootfs, target);
                deleteQuietly(out);
                if (src.isFile()) {
                    Files.copy(src.toPath(), out.toPath());
                    chmod(out, mode | 0600);
                }
            } else if (e.isFile()) {
                if (!outPath.startsWith(root)) throw new IOException("Unsafe path in layer: " + name);
                deleteQuietly(out);
                try (OutputStream os = new FileOutputStream(out)) {
                    int n;
                    while ((n = tar.read(buf)) > 0) os.write(buf, 0, n);
                }
                chmod(out, mode | 0600);
            }
            // Character/block devices and FIFOs: /dev comes from the host.
        }
        for (int i = dirModes.size() - 1; i >= 0; i--) chmod((File) dirModes.get(i)[0], (Integer) dirModes.get(i)[1]);
    }

    /** Files the image lacks or that must differ under proot on Android. */
    private void configure() throws IOException {
        File etc = new File(paths.rootfs, "etc");
        write(new File(etc, "resolv.conf"), "nameserver 1.1.1.1\nnameserver 8.8.8.8\n");
        write(new File(etc, "hosts"), "127.0.0.1 localhost\n::1 localhost ip6-localhost ip6-loopback\n127.0.1.1 lindeck\n");
        write(new File(etc, "hostname"), "lindeck\n");
        // Android's supplementary groups (inet and the app's own) have no names in Debian.
        StringBuilder groups = new StringBuilder();
        for (String gid : androidGroups()) groups.append("aid_").append(gid).append(":x:").append(gid).append(":root,user\n");
        appendIfMissing(new File(etc, "group"), groups.toString());
        new File(paths.rootfs, "tmp").mkdirs();
        chmod(new File(paths.rootfs, "tmp"), 01777);
    }

    private static List<String> androidGroups() {
        List<String> out = new ArrayList<>();
        try {
            for (String line : Files.readAllLines(new File("/proc/self/status").toPath())) {
                if (line.startsWith("Groups:")) {
                    for (String g : line.substring(7).trim().split("\\s+")) if (!g.isEmpty()) out.add(g);
                }
            }
        } catch (IOException ignored) {
        }
        return out;
    }

    private String getText(String url, String accept) throws IOException {
        HttpURLConnection c = open(url, accept);
        try (InputStream in = c.getInputStream()) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] b = new byte[8192];
            int n;
            while ((n = in.read(b)) > 0) bos.write(b, 0, n);
            return bos.toString(StandardCharsets.UTF_8.name());
        } finally {
            c.disconnect();
        }
    }

    /** Opens a GET, following redirects by hand so the registry token is not sent to the blob CDN. */
    private HttpURLConnection open(String url, String accept) throws IOException {
        boolean withToken = token != null && url.startsWith(REGISTRY);
        for (int hops = 0; hops < 5; hops++) {
            HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(30_000);
            c.setReadTimeout(60_000);
            if (withToken) c.setRequestProperty("Authorization", "Bearer " + token);
            if (accept != null) c.setRequestProperty("Accept", accept);
            int code = c.getResponseCode();
            if (code / 100 == 3) {
                String loc = c.getHeaderField("Location");
                c.disconnect();
                if (loc == null) throw new IOException("Redirect without location from " + url);
                url = new URL(new URL(url), loc).toString();
                withToken = false;
                continue;
            }
            if (code != 200) {
                c.disconnect();
                throw new IOException("HTTP " + code + " for " + url);
            }
            return c;
        }
        throw new IOException("Too many redirects for " + url);
    }

    private static void symlink(String target, File link) throws IOException {
        try {
            Os.symlink(target, link.getAbsolutePath());
        } catch (ErrnoException ex) {
            throw new IOException("symlink " + link + ": " + ex.getMessage(), ex);
        }
    }

    private static void chmod(File f, int mode) {
        try {
            Os.chmod(f.getAbsolutePath(), mode);
        } catch (ErrnoException ignored) {
        }
    }

    private static void write(File f, String text) throws IOException {
        deleteQuietly(f);
        Files.write(f.toPath(), text.getBytes(StandardCharsets.UTF_8));
    }

    private static void appendIfMissing(File f, String text) throws IOException {
        String existing = f.isFile() ? new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8) : "";
        StringBuilder add = new StringBuilder();
        for (String line : text.split("\n")) {
            if (!line.isEmpty() && !existing.contains("\n" + line.substring(0, line.indexOf(':') + 1))
                    && !existing.startsWith(line.substring(0, line.indexOf(':') + 1))) {
                add.append(line).append('\n');
            }
        }
        if (add.length() > 0) Files.write(f.toPath(), (existing + add).getBytes(StandardCharsets.UTF_8));
    }

    private static void deleteQuietly(File f) {
        try {
            Files.deleteIfExists(f.toPath());
        } catch (IOException ignored) {
            deleteTree(f);
        }
    }

    /** Deletes a tree without following symlinks. */
    static void deleteTree(File f) {
        if (Files.isSymbolicLink(f.toPath())) {
            f.delete();
            return;
        }
        if (f.isDirectory()) {
            f.setWritable(true);
            File[] kids = f.listFiles();
            if (kids != null) for (File k : kids) deleteTree(k);
        }
        f.delete();
    }

    private static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder();
        for (byte x : b) sb.append(String.format(Locale.ROOT, "%02x", x));
        return sb.toString();
    }

    /** Logs every 10% of the expected size. */
    private static final class ProgressInputStream extends java.io.FilterInputStream {
        private final long total;
        private long read;
        private int lastTenth;

        ProgressInputStream(InputStream in, long total) {
            super(in);
            this.total = total;
        }

        @Override
        public int read() throws IOException {
            int b = super.read();
            if (b >= 0) count(1);
            return b;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            int n = super.read(b, off, len);
            if (n > 0) count(n);
            return n;
        }

        private void count(int n) {
            read += n;
            if (total <= 0) return;
            int tenth = (int) (read * 10 / total);
            if (tenth > lastTenth && tenth <= 10) {
                lastTenth = tenth;
                Log.line("Downloaded " + tenth * 10 + "%");
            }
        }
    }
}
