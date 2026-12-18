package io.github.aaron_gh.lindeck;

import android.content.Context;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;

/**
 * LinDeck's Arch Linux ARM image (tools/image): Arch Linux ARM in proot mode with LinDeck's desktop,
 * LINDA, Orca, Fenrir and Firefox, as an installation export in the pre-release "image-arch". Its
 * image.json names the archive, with its size and SHA-256. The archive is imported as it downloads;
 * its files replace nothing until its size and checksum match.
 */
final class ArchImage {
    private static final String RELEASE = "https://github.com/aaron-gh/LinDeck/releases/download/image-arch/";
    static final Installation INSTALLATION = Installation.of(Distribution.ARCH, SandboxMode.PROOT);

    private ArchImage() {
    }

    /** What image.json says of the current archive. */
    static final class Info {
        final String file;
        final long size;
        final String sha256;
        final String built;

        Info(JSONObject json) throws IOException {
            file = json.optString("file");
            size = json.optLong("size", -1);
            sha256 = json.optString("sha256").toLowerCase(Locale.ROOT);
            built = json.optString("built");
            if (!file.matches("lindeck-arch-image-[0-9-]+\\.tar\\.zst") || size <= 0 || !sha256.matches("[0-9a-f]{64}")) {
                throw new IOException("image.json: no archive");
            }
        }
    }

    static Info info(Context ctx) throws IOException {
        try (InputStream in = open(ctx, "image.json")) {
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
        Log.line(String.format(Locale.ROOT, "Downloading the Arch Linux ARM image of %s, %d MB", info.built,
                info.size / 1_000_000));
        try (HashingInputStream in = new HashingInputStream(new BufferedInputStream(open(c, info.file), 1 << 16))) {
            return InstallationArchive.importArchive(c, in, false, job, m -> {
                if (m.installation != INSTALLATION) throw new IOException("The image is not of " + INSTALLATION.label);
                // The rest of the archive (the zstd frame's end), so that the checksum covers all of it.
                byte[] skip = new byte[1 << 16];
                while (in.read(skip) >= 0) {
                    // read to the end
                }
                if (in.count != info.size || !in.hex().equals(info.sha256)) {
                    throw new InstallationArchive.ShownException(c.getString(R.string.image_checksum_mismatch));
                }
                Log.line("Arch Linux ARM image: SHA-256 matches");
            });
        }
    }

    /**
     * A file of the release. Debug builds: from the folder that files/run/image-folder names
     * instead, when it exists (tests without a published image).
     */
    private static InputStream open(Context ctx, String name) throws IOException {
        File folder = new File(ctx.getFilesDir(), "run/image-folder");
        if (BuildConfig.DEBUG && folder.isFile()) {
            String dir = new String(java.nio.file.Files.readAllBytes(folder.toPath()), StandardCharsets.UTF_8).trim();
            Log.line("Arch Linux ARM image from " + dir);
            return new FileInputStream(new File(dir, name));
        }
        String url = RELEASE + name;
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(30_000);
        c.setReadTimeout(60_000);
        int code = c.getResponseCode();
        if (code != HttpURLConnection.HTTP_OK) {
            c.disconnect();
            throw new IOException("HTTP " + code + " for " + url);
        }
        // Closing the stream ends the connection.
        return c.getInputStream();
    }

    /** Counts and hashes (SHA-256) the bytes read through it. */
    private static final class HashingInputStream extends FilterInputStream {
        private final MessageDigest digest;
        long count;

        HashingInputStream(InputStream in) {
            super(in);
            try {
                digest = MessageDigest.getInstance("SHA-256");
            } catch (NoSuchAlgorithmException e) {
                throw new IllegalStateException(e);
            }
        }

        @Override
        public int read() throws IOException {
            int b = super.read();
            if (b >= 0) {
                digest.update((byte) b);
                count++;
            }
            return b;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            int n = super.read(b, off, len);
            if (n > 0) {
                digest.update(b, off, n);
                count += n;
            }
            return n;
        }

        @Override
        public long skip(long n) throws IOException {
            // Skipped bytes are read, so that they are hashed.
            byte[] buf = new byte[(int) Math.min(n, 65536)];
            int r = read(buf, 0, buf.length);
            return Math.max(r, 0);
        }

        @Override
        public boolean markSupported() {
            return false;
        }

        String hex() {
            StringBuilder sb = new StringBuilder();
            for (byte x : digest.digest()) sb.append(String.format(Locale.ROOT, "%02x", x));
            return sb.toString();
        }
    }
}
