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
 * LinDeck's Arch Linux ARM image (tools/image): Arch Linux ARM in proot mode, ready to use, as an
 * installation export in the pre-release "image-arch". The archive is in parts of at most 1 GiB
 * (GitHub's assets are at most 2 GiB); image.json lists them with their sizes and SHA-256. The parts
 * are imported as one stream as they download; a part is checked when it ends, and the files replace
 * nothing until every part has matched. A dropped connection continues the part where it stopped.
 */
final class ArchImage {
    private static final String RELEASE = "https://github.com/aaron-gh/LinDeck/releases/download/image-arch/";
    static final Installation INSTALLATION = Installation.of(Distribution.ARCH, SandboxMode.PROOT);
    /** Attempts to continue a part after its connection fails. */
    private static final int RETRIES = 5;

    private ArchImage() {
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

    /** Downloads and imports the image, with its desktop, screen reader and session type settings. */
    static InstallationArchive.Result install(Context c, Jobs.Job job) throws IOException {
        Info info = info(c);
        Log.line(String.format(Locale.ROOT, "Downloading the Arch Linux ARM image of %s: %d MB in %d parts", info.built,
                info.size / 1_000_000, info.parts.size()));
        try (PartsInputStream in = new PartsInputStream(c, info.parts)) {
            return InstallationArchive.importArchive(c, in, false, job, m -> {
                if (m.installation != INSTALLATION) throw new IOException("The image is not of " + INSTALLATION.label);
                // The rest of the archive (the zstd frame's end), so that every part is checked.
                byte[] skip = new byte[1 << 16];
                while (in.read(skip) >= 0) {
                    // read to the end
                }
                Log.line("Arch Linux ARM image: every part matches its SHA-256");
            });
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
        String url = RELEASE + name;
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
