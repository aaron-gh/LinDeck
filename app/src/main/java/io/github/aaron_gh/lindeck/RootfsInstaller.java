package io.github.aaron_gh.lindeck;

import android.system.ErrnoException;
import android.system.Os;

import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream;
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
import java.math.BigInteger;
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
 * Installs the chosen distribution into its rootfs directory. Debian, Ubuntu and Fedora: the official
 * arm64 container image from Docker Hub, each layer verified against its sha256 digest from the
 * manifest while it is extracted. Arch Linux ARM: its root file system archive, verified against the
 * OpenPGP signature of the Arch Linux ARM Build System key while it is extracted. NixOS: the squashfs
 * image of linuxcontainers.org, downloaded whole and checked against the signature of its image key
 * before it is extracted. A mismatch deletes the rootfs.
 */
final class RootfsInstaller {
    private static final String REGISTRY = "https://registry-1.docker.io/v2/";
    private static final String INDEX_TYPES = "application/vnd.oci.image.index.v1+json, "
            + "application/vnd.docker.distribution.manifest.list.v2+json";
    private static final String MANIFEST_TYPES = "application/vnd.oci.image.manifest.v1+json, "
            + "application/vnd.docker.distribution.manifest.v2+json";

    /** Arch Linux ARM mirrors that serve HTTPS; os.archlinuxarm.org redirects to plain HTTP. */
    private static final String[] ARCH_MIRRORS = {"https://fl.us.mirror.archlinuxarm.org",
            "https://de3.mirror.archlinuxarm.org", "https://ca.us.mirror.archlinuxarm.org"};
    private static final String ARCH_ARCHIVE = "/os/ArchLinuxARM-aarch64-latest.tar.gz";
    /** Arch Linux ARM Build System &lt;builder@archlinuxarm.org&gt;, from the archlinuxarm-keyring package. */
    private static final String ARCH_KEY_FINGERPRINT = "68B3537F39A313B3E574D06777193F152BDBE6A6";
    private static final BigInteger ARCH_KEY_MODULUS = new BigInteger(
            "cd0765c2849429950c1b01c97cc2486c3d93a8cc68715183be055105e6f2a3c5c373791e7b7238f5bde4b0e1a32612fd"
            + "373240478bd2b2ca4db02949051ee4f1e030396719d3b7ed927047b31057261282ec45889d790df9b5859a163a636432"
            + "db4786e9d04ba60a2f33bf1c10857975cb899166d0425fccf8a2d7605e4f1d05448926c1e026c991a1bccdac10c612be"
            + "799cd6d3f3c07155c1b7f627446ff54e3aa4b6e2ba20349be4414751c26bbc0466d2588fc868b07459cddc30431809fe"
            + "538c4c12f47b12bd43a675613a45689ba67690a7dfc20b63c78cfd509d76f2ddbd6d0389cd9b72243fc1eac29788ad22"
            + "f785748628c9f7afc0ff4a297591f5355399e5974ca4d6116801f54ae00584bdc5c7ab2dc1c0361ad62ca28aa1b198d4"
            + "7288aebc11995cdb4b868c6fc6b0d271fbfb40a964ce5bcb0926ba7e6064ffd3bb87da244f8af8d601eb608a1eb19666"
            + "db92c90a9b885023eb28cd614e6d0ccf7bd47594d2df9dc197c71396924bc695b7595576273d229fe9d17e1fe9592e34"
            + "af851ce74e5cfe8ccfcebbff5b9b37f492f26de9f388e1a47c65eb1e5c425fc6903405d6f16ab8cf52b3e3f5754bbbbe"
            + "5b1573337912045b7ccb77d3a21c09f17cb966fd60f0734cd88c923253457f295858c7b2aa98d943e73a60e20221fa7e"
            + "773a94993ec2c25b1c1aff9cbcc3c1cb384a59441fcdea8726cc84928aa59497", 16);
    private static final BigInteger ARCH_KEY_EXPONENT = BigInteger.valueOf(65537);
    /** Gentoo's weekly arm64 builds; the index names the latest stage 3 and its size. */
    private static final String GENTOO_BASE = "https://distfiles.gentoo.org/releases/arm64/autobuilds/";
    private static final String GENTOO_LATEST = "latest-stage3-arm64-systemd.txt";
    /** Signing subkey of Gentoo Linux Release Engineering (Automated Weekly Release Key), 13EB BDBE ... 2D18 2910. */
    private static final String GENTOO_KEY_FINGERPRINT = "534E4209AB49EEE1C19D96162C44695DB9F6043D";
    private static final BigInteger GENTOO_KEY_MODULUS = new BigInteger(
            "abaf1f100ed384acbae387c537dddfa19ff7734c7866d8efa3381cffc53fc5421e0c92ef7791667980ba6fe271e435f5"
            + "480ab86501d123703b351e45499539c78e3e6a2f5570e9257a00c20a6e1041e456be17c4f8e001eab4e138e28811dd35"
            + "2020388c187190fa2d0b8f244cf87674ff5ebbb8d12260e838387b0ce3d60df3a77c8e624ab032c053866d811ef61d77"
            + "2c6cb358504e098352cb31b8cf6c846b364dc6ca030082cedb613e0b10ce7f48fe8802a0c5e6fd09e3c30fb5f060d7ee"
            + "169c61394fa8b9e1fb2c9eba39802498d5cfa59aec3e3803663422a2281779708e1a3838942d444741ceaecc5fc1036a"
            + "a8ac48f87ab104cdb30a20c95241fb17", 16);

    /** NixOS's daily arm64 container builds, one folder per build (YYYYMMDD_HH:MM). */
    private static final String NIXOS_BASE = "https://images.linuxcontainers.org/images/nixos/26.11/arm64/default/";
    /** LXC pre-built images &lt;lxc-devel@lists.linuxcontainers.org&gt;, which signs every image. */
    private static final String LXC_KEY_FINGERPRINT = "E7FB0CAEC8173D669066514CBAEFF88C22F6E216";
    private static final BigInteger LXC_KEY_MODULUS = new BigInteger(
            "cd5717cb7ec2a26d96c5e6fd9372df4dd20c5d15588ecd577f2110eb27aa5310070c95675287754cde5574a9dd56b4c9"
            + "6a09381c6db93acd40189cf43646c6a00a93a568866a6d9f02bf8dfdd0fb950211b6410bedf58ac40f4d2e9c90689ac0"
            + "b742e17ec60d120691c2866154809c689ac16e023a3074ca21f17131336bf84c47bebe6f59ee88410b1930ec2e5c57d7"
            + "101de0b55e218109c7117b521bd54efe1a63d4c40b46cc752c410e0c8c4fe3f37d1d98f270c3f64d6ae2b236a4b3a41b"
            + "0c9c4897fbc470a9811e62da81030f699c0dc1312b217c0e4be4e470df361e728c145adfa5af9961cc1ab6bf72cb8f38"
            + "f0b1be307a5f0bec7667503fb56d07b44109315832a51ce22c074d830b09b3ddf73d6ef048299c11419f1a97b1e27295"
            + "9ce3324f05bed4d0148713e6304dd39f7c514bed87db452fb8c9f9f42414a6b727d33da3a916f1d5f0c112e7631a9b7b"
            + "f25d608a5c2fffdc45dc5a1857e191df91c589b449037f5170ba9a6d57a1c4831d9de944d9d2f10adb40f1f87ce58349"
            + "a9475d124bf96d721f30d59976728e3aee84ccb297673e8b13af11b4a761beb3f81403ff842d8f1f07f85e5df3526f92"
            + "01dc927c39323e730a8dd40c3d5f868a3d072f3c6bdf439333f05678824577f10cf3307b2be9e7991943dc09cb4fe855"
            + "5f0873b4333c70bf654e9d36c7fa4ef601c9e2da9893c27d003ddf4b2a29573b", 16);

    private final Paths paths;
    private final Installation distribution;
    private final java.util.function.DoubleConsumer progress;
    /** Bytes of the download, and bytes read so far, for progress. */
    private long downloadSize;
    private long downloaded;
    private String token;

    /** progress: the share of the download read, 0 to 1. */
    RootfsInstaller(Paths paths, java.util.function.DoubleConsumer progress) {
        this.paths = paths;
        this.distribution = paths.distribution;
        this.progress = progress;
    }

    void install() throws IOException {
        if (paths.rootfs.exists()) {
            Log.line("Removing incomplete rootfs");
            deleteTree(paths.rootfs);
        }
        String source;
        if (distribution.distribution == Distribution.GENTOO) {
            source = installGentoo();
        } else if (distribution.distribution == Distribution.NIXOS) {
            source = installNixos();
        } else if (distribution.image == null) {
            installArchive();
            source = ARCH_ARCHIVE.substring(ARCH_ARCHIVE.lastIndexOf('/') + 1);
        } else {
            installImage();
            source = distribution.image + ":" + distribution.tag;
        }
        configure();
        Files.write(new File(paths.rootfs, ".lindeck-installed").toPath(), (source + "\n").getBytes(StandardCharsets.UTF_8));
        Log.line(distribution.label + " extracted");
    }

    private void installImage() throws IOException {
        String image = distribution.image;
        String tag = distribution.tag;
        try {
            token = new JSONObject(getText("https://auth.docker.io/token?service=registry.docker.io&scope=repository:"
                    + image + ":pull", null)).getString("token");
            JSONObject index = new JSONObject(getText(REGISTRY + image + "/manifests/" + tag, INDEX_TYPES));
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
            if (manifestDigest == null) throw new IOException("No linux/arm64 image for " + image + ":" + tag);
            JSONObject manifest = new JSONObject(getText(REGISTRY + image + "/manifests/" + manifestDigest, MANIFEST_TYPES));
            JSONArray layers = manifest.getJSONArray("layers");
            paths.rootfs.mkdirs();
            downloadSize = 0;
            downloaded = 0;
            for (int i = 0; i < layers.length(); i++) downloadSize += layers.getJSONObject(i).optLong("size");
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
    }

    /** Downloads Gentoo's latest arm64 systemd stage 3, checking its signature; returns its file name. */
    private String installGentoo() throws IOException {
        String path = null;
        for (String line : getText(GENTOO_BASE + GENTOO_LATEST, null).split("\n")) {
            String[] parts = line.trim().split(" ");
            if (parts.length == 2 && parts[0].matches("[0-9TZ]+/stage3-arm64-systemd-[0-9TZ]+\\.tar\\.xz")) {
                path = parts[0];
                break;
            }
        }
        if (path == null) throw new IOException("No stage 3 in " + GENTOO_LATEST);
        PgpSignature signature = new PgpSignature(dearmor(getText(GENTOO_BASE + path + ".asc", null)),
                GENTOO_KEY_FINGERPRINT, GENTOO_KEY_MODULUS, BigInteger.valueOf(65537));
        HttpURLConnection c = open(GENTOO_BASE + path, null);
        long size = c.getContentLengthLong();
        downloadSize = size;
        downloaded = 0;
        Log.line(String.format(Locale.ROOT, "Downloading Gentoo stage 3 %s, %d MB", path, size / 1_000_000));
        paths.rootfs.mkdirs();
        try (InputStream raw = new BufferedInputStream(c.getInputStream(), 1 << 16)) {
            SignedInputStream signed = new SignedInputStream(raw, signature);
            extractTar(new TarArchiveInputStream(new XZCompressorInputStream(
                    new BufferedInputStream(new ProgressInputStream(signed, size), 1 << 16))));
            byte[] skip = new byte[1 << 16];
            while (signed.read(skip) >= 0) {
                // Read any remaining bytes so the signature covers the whole archive.
            }
        } finally {
            c.disconnect();
        }
        if (!signature.verify()) {
            deleteTree(paths.rootfs);
            throw new IOException("Gentoo stage 3: signature mismatch");
        }
        return path.substring(path.lastIndexOf('/') + 1);
    }

    /** A signature (.asc) by the linuxcontainers.org image key. */
    static PgpSignature linuxContainersSignature(String armored) throws IOException {
        return new PgpSignature(dearmor(armored), LXC_KEY_FINGERPRINT, LXC_KEY_MODULUS, BigInteger.valueOf(65537));
    }

    /**
     * Downloads the latest NixOS container image (squashfs), checks its signature and extracts it;
     * returns the build's name. The download takes the first 60% of the progress, the extraction the rest.
     */
    private String installNixos() throws IOException {
        String build = null;
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("href=\"([0-9]{8}_[0-9]{2}%3A[0-9]{2})/\"")
                .matcher(getText(NIXOS_BASE, null));
        while (m.find()) {
            if (build == null || m.group(1).compareTo(build) > 0) build = m.group(1);
        }
        if (build == null) throw new IOException("No NixOS build in " + NIXOS_BASE);
        String url = NIXOS_BASE + build + "/rootfs.squashfs";
        PgpSignature signature = linuxContainersSignature(getText(url + ".asc", null));
        File image = new File(paths.files, distribution.dir + ".squashfs");
        HttpURLConnection c = open(url, null);
        long size = c.getContentLengthLong();
        downloadSize = size;
        downloaded = 0;
        String name = "NixOS 26.11 " + build.replace("%3A", ":");
        Log.line(String.format(Locale.ROOT, "Downloading %s, %d MB", name, size / 1_000_000));
        try {
            try (InputStream raw = new BufferedInputStream(c.getInputStream(), 1 << 16);
                 OutputStream out = new FileOutputStream(image)) {
                InputStream in = new SignedInputStream(new ProgressInputStream(raw, size, 0.6), signature);
                byte[] buf = new byte[1 << 16];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            } finally {
                c.disconnect();
            }
            if (!signature.verify()) throw new IOException("NixOS image: signature mismatch");
            Log.line("Extracting " + name);
            paths.rootfs.mkdirs();
            extractSquashFs(image);
        } catch (IOException e) {
            deleteTree(paths.rootfs);
            throw e;
        } finally {
            image.delete();
        }
        return name;
    }

    /** Extracts a squashfs image into the rootfs, as {@link #extractTar} extracts an archive. */
    private void extractSquashFs(File image) throws IOException {
        List<Object[]> dirModes = new ArrayList<>();
        try (SquashFs fs = new SquashFs(image)) {
            long total = fs.inodeCount();
            long[] done = {0};
            fs.walk(e -> {
                if (++done[0] % 1000 == 0 && total > 0) progress.accept(0.6 + 0.4 * Math.min(1, (double) done[0] / total));
                File out = e.path.isEmpty() ? paths.rootfs : new File(paths.rootfs, e.path);
                switch (e.type) {
                    case SquashFs.DIR:
                        out.mkdirs();
                        setOwner(out, e.uid, e.gid);
                        dirModes.add(new Object[]{out, e.mode | 0700});
                        break;
                    case SquashFs.SYMLINK:
                        deleteQuietly(out);
                        symlink(e.linkTarget, out);
                        break;
                    case SquashFs.FILE:
                        deleteQuietly(out);
                        try (OutputStream os = new java.io.BufferedOutputStream(new FileOutputStream(out), 1 << 16)) {
                            fs.copy(e, os);
                        }
                        setOwner(out, e.uid, e.gid);
                        chmod(out, e.mode | 0600);
                        break;
                    default:
                        // Devices, FIFOs and sockets: /dev comes from the sandbox.
                        break;
                }
            });
        }
        for (int i = dirModes.size() - 1; i >= 0; i--) chmod((File) dirModes.get(i)[0], (Integer) dirModes.get(i)[1]);
    }

    /** The packet in an ASCII-armored OpenPGP block (RFC 4880 section 6.2). */
    static byte[] dearmor(String armored) throws IOException {
        StringBuilder b64 = new StringBuilder();
        boolean body = false;
        boolean headers = false;
        for (String line : armored.split("\r?\n")) {
            if (line.startsWith("-----BEGIN PGP")) {
                headers = true;
                continue;
            }
            if (line.startsWith("-----END PGP")) break;
            if (headers) {
                if (line.isEmpty()) {
                    headers = false;
                    body = true;
                }
                continue;
            }
            if (body && !line.startsWith("=")) b64.append(line.trim());
        }
        if (b64.length() == 0) throw new IOException("Not an armored OpenPGP block");
        try {
            return java.util.Base64.getDecoder().decode(b64.toString());
        } catch (IllegalArgumentException e) {
            throw new IOException("Bad armored OpenPGP block", e);
        }
    }

    /** Downloads Arch Linux ARM's archive from the first mirror that answers, checking its signature. */
    private void installArchive() throws IOException {
        IOException last = null;
        for (String mirror : ARCH_MIRRORS) {
            try {
                PgpSignature signature = new PgpSignature(getBytes(mirror + ARCH_ARCHIVE + ".sig"),
                        ARCH_KEY_FINGERPRINT, ARCH_KEY_MODULUS, ARCH_KEY_EXPONENT);
                HttpURLConnection c = open(mirror + ARCH_ARCHIVE, null);
                long size = c.getContentLengthLong();
                downloadSize = size;
                downloaded = 0;
                Log.line(String.format(Locale.ROOT, "Downloading Arch Linux ARM from %s, %d MB", mirror, size / 1_000_000));
                paths.rootfs.mkdirs();
                try (InputStream raw = new BufferedInputStream(c.getInputStream(), 1 << 16)) {
                    SignedInputStream signed = new SignedInputStream(raw, signature);
                    extractTar(new TarArchiveInputStream(new GZIPInputStream(new ProgressInputStream(signed, size), 1 << 16)));
                    byte[] skip = new byte[1 << 16];
                    while (signed.read(skip) >= 0) {
                        // Read any remaining bytes so the signature covers the whole archive.
                    }
                } finally {
                    c.disconnect();
                }
                if (!signature.verify()) {
                    deleteTree(paths.rootfs);
                    throw new IOException("Arch Linux ARM archive: signature mismatch");
                }
                return;
            } catch (IOException e) {
                Log.line("Arch Linux ARM from " + mirror + " failed: " + e.getMessage());
                deleteTree(paths.rootfs);
                last = e;
            }
        }
        throw last;
    }

    private void extractLayer(String digest, long size) throws IOException {
        if (!digest.startsWith("sha256:")) throw new IOException("Unsupported digest " + digest);
        MessageDigest sha;
        try {
            sha = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IOException(e);
        }
        HttpURLConnection c = open(REGISTRY + distribution.image + "/blobs/" + digest, null);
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
                setOwner(out, e);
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
                    setOwner(out, e);
                    chmod(out, mode | 0600);
                }
            } else if (e.isFile()) {
                if (!outPath.startsWith(root)) throw new IOException("Unsafe path in layer: " + name);
                deleteQuietly(out);
                try (OutputStream os = new FileOutputStream(out)) {
                    int n;
                    while ((n = tar.read(buf)) > 0) os.write(buf, 0, n);
                }
                setOwner(out, e);
                chmod(out, mode | 0600);
                // pacman asks for a newer package database than its own file's time.
                out.setLastModified(e.getModTime().getTime());
            }
            // Character/block devices and FIFOs: /dev comes from the host.
        }
        for (int i = dirModes.size() - 1; i >= 0; i--) chmod((File) dirModes.get(i)[0], (Integer) dirModes.get(i)[1]);
    }

    /**
     * Hybrid and gVisor installations: the entry's owner, in the attribute the gVisor sandbox reads
     * owners from (native/gvisor/SOURCES.md). Files without one belong to root.
     */
    private void setOwner(File f, TarArchiveEntry e) {
        setOwner(f, e.getLongUserId(), e.getLongGroupId());
    }

    private void setOwner(File f, long uid, long gid) {
        if (!paths.distribution.sandboxed()) return;
        if (uid == 0 && gid == 0) return;
        try {
            Os.setxattr(f.getAbsolutePath(), OWNER_XATTR, (uid + ":" + gid).getBytes(StandardCharsets.UTF_8), 0);
        } catch (ErrnoException ex) {
            Log.line("Owner of " + f + ": " + ex.getMessage());
        }
    }

    /** The extended attribute that holds a file's owner in hybrid and gVisor installations. */
    static final String OWNER_XATTR = "user.lindeck.owner";

    /** Files the image lacks or that must differ under proot on Android. */
    private void configure() throws IOException {
        File etc = new File(paths.rootfs, "etc");
        if (distribution.distribution == Distribution.NIXOS) {
            configureNixos(etc);
            return;
        }
        write(new File(etc, "resolv.conf"), "nameserver 1.1.1.1\nnameserver 8.8.8.8\n");
        write(new File(etc, "hosts"), "127.0.0.1 localhost\n::1 localhost ip6-localhost ip6-loopback\n127.0.1.1 lindeck\n");
        write(new File(etc, "hostname"), "lindeck\n");
        // Readable by every user (in a gVisor sandbox, files LinDeck writes belong to root).
        for (String name : new String[]{"resolv.conf", "hosts", "hostname"}) chmod(new File(etc, name), 0644);
        addAndroidGroups(etc);
        new File(paths.rootfs, "tmp").mkdirs();
        chmod(new File(paths.rootfs, "tmp"), 01777);
    }

    /**
     * NixOS makes /etc, /bin/sh and its users at each start (its init's activation). LinDeck adds the
     * system's configuration, which imports LinDeck's module (nixos-setup.sh writes it), and /bin/bash
     * for LinDeck's scripts.
     */
    private void configureNixos(File etc) throws IOException {
        File nixos = new File(etc, "nixos");
        nixos.mkdirs();
        chmod(etc, 0755);
        chmod(nixos, 0755);
        File config = new File(nixos, "configuration.nix");
        if (!config.exists()) {
            write(config, "# The NixOS system: add programs and services here, then run nixos-rebuild switch.\n"
                    + "# LinDeck's settings are in lindeck.nix, which LinDeck replaces; lindeck-local.nix\n"
                    + "# has the user's IDs and what Install LinDeck's Desktop and Set Up LinDeck's Session turned on.\n"
                    + "{ modulesPath, pkgs, ... }:\n\n"
                    + "{\n"
                    + "  imports = [\n"
                    + "    \"${modulesPath}/virtualisation/lxc-container.nix\"\n"
                    + "    ./lindeck.nix\n"
                    + "  ];\n\n"
                    + "  environment.systemPackages = with pkgs; [\n"
                    + "  ];\n\n"
                    + "  system.stateVersion = \"26.11\";\n"
                    + "}\n");
            chmod(config, 0644);
        }
        File bin = new File(paths.rootfs, "bin");
        bin.mkdirs();
        chmod(bin, 0755);
        File bash = new File(bin, "bash");
        deleteQuietly(bash);
        symlink("/run/current-system/sw/bin/bash", bash);
        new File(paths.rootfs, "tmp").mkdirs();
        chmod(new File(paths.rootfs, "tmp"), 01777);
    }

    /**
     * Android's supplementary groups (inet and the app's own) have no names in Debian: aid_GID
     * groups, with root and user as members, for those /etc/group lacks.
     */
    static void addAndroidGroups(File etc) throws IOException {
        StringBuilder groups = new StringBuilder();
        for (String gid : androidGroups()) groups.append("aid_").append(gid).append(":x:").append(gid).append(":root,user\n");
        appendIfMissing(new File(etc, "group"), groups.toString());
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
        return new String(get(url, accept), StandardCharsets.UTF_8);
    }

    private byte[] getBytes(String url) throws IOException {
        return get(url, null);
    }

    private byte[] get(String url, String accept) throws IOException {
        HttpURLConnection c = open(url, accept);
        try (InputStream in = c.getInputStream()) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] b = new byte[8192];
            int n;
            while ((n = in.read(b)) > 0) bos.write(b, 0, n);
            return bos.toByteArray();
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

    /** The number of files and folders in a tree, without following symlinks. */
    static long countTree(File f) {
        long n = 1;
        if (!Files.isSymbolicLink(f.toPath()) && f.isDirectory()) {
            f.setReadable(true, true);
            f.setExecutable(true, true);
            File[] kids = f.listFiles();
            if (kids != null) for (File k : kids) n += countTree(k);
        }
        return n;
    }

    /** Deletes a tree without following symlinks. */
    static void deleteTree(File f) {
        deleteTree(f, () -> {
        });
    }

    /** As {@link #deleteTree(File)}; perFile runs before each file or folder is deleted. */
    static void deleteTree(File f, Runnable perFile) {
        if (Files.isSymbolicLink(f.toPath())) {
            perFile.run();
            f.delete();
            return;
        }
        if (f.isDirectory()) {
            f.setReadable(true, true);
            f.setExecutable(true, true);
            f.setWritable(true);
            File[] kids = f.listFiles();
            if (kids != null) for (File k : kids) deleteTree(k, perFile);
        }
        perFile.run();
        f.delete();
    }

    private static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder();
        for (byte x : b) sb.append(String.format(Locale.ROOT, "%02x", x));
        return sb.toString();
    }

    /** Passes what is read to an OpenPGP signature check. */
    private static final class SignedInputStream extends java.io.FilterInputStream {
        private final PgpSignature signature;

        SignedInputStream(InputStream in, PgpSignature signature) {
            super(in);
            this.signature = signature;
        }

        @Override
        public int read() throws IOException {
            int b = super.read();
            if (b >= 0) signature.update(new byte[]{(byte) b}, 0, 1);
            return b;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            int n = super.read(b, off, len);
            if (n > 0) signature.update(b, off, n);
            return n;
        }

        @Override
        public long skip(long n) throws IOException {
            byte[] buf = new byte[(int) Math.min(n, 1 << 16)];
            int r = read(buf, 0, buf.length);
            return Math.max(r, 0);
        }
    }

    /** Logs every 10% of the expected size, and reports the download's progress. */
    private final class ProgressInputStream extends java.io.FilterInputStream {
        private final long total;
        /** The share of the whole progress that the download is. */
        private final double scale;
        private long read;
        private int lastTenth;

        ProgressInputStream(InputStream in, long total) {
            this(in, total, 1);
        }

        ProgressInputStream(InputStream in, long total, double scale) {
            super(in);
            this.total = total;
            this.scale = scale;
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
            downloaded += n;
            if (downloadSize > 0) progress.accept(scale * Math.min(1, (double) downloaded / downloadSize));
            if (total <= 0) return;
            int tenth = (int) (read * 10 / total);
            if (tenth > lastTenth && tenth <= 10) {
                lastTenth = tenth;
                Log.line("Downloaded " + tenth * 10 + "%");
            }
        }
    }
}
