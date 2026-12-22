package io.github.aaron_gh.lindeck;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.github.luben.zstd.ZstdInputStream;
import com.github.luben.zstd.ZstdOutputStream;

import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;

public class InstallationArchiveTest {
    @Test
    public void xattrNamesRoundTrip() {
        for (String name : new String[]{"user.lindeck.owner", "user.a=b%c", "user.ü x"}) {
            String encoded = InstallationArchive.encodeXattrName(name);
            assertEquals(-1, encoded.indexOf('='));
            assertEquals(name, InstallationArchive.decodeXattrName(encoded));
        }
        assertEquals("user.a%3Db%25c", InstallationArchive.encodeXattrName("user.a=b%c"));
    }

    @Test
    public void xattrsSurviveTarAndZstd() throws Exception {
        byte[] capability = {0, 0, 0, 2, (byte) 0xff, 0x20, 0, 0, '=', '\n'};
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (TarArchiveOutputStream tar = InstallationArchive.newTar(new ZstdOutputStream(bytes, 3))) {
            TarArchiveEntry e = new TarArchiveEntry("rootfs/usr/bin/ping");
            e.setSize(4);
            InstallationArchive.addXattr(e, "user.lindeck.owner", "10234:10234".getBytes(StandardCharsets.UTF_8));
            InstallationArchive.addXattr(e, "user.lindeck.capability", capability);
            tar.putArchiveEntry(e);
            tar.write(new byte[]{1, 2, 3, 4});
            tar.closeArchiveEntry();
            tar.finish();
        }
        try (TarArchiveInputStream tar = new TarArchiveInputStream(
                new ZstdInputStream(new ByteArrayInputStream(bytes.toByteArray())), "UTF-8")) {
            TarArchiveEntry e = tar.getNextEntry();
            Map<String, byte[]> x = InstallationArchive.xattrs(e);
            assertEquals(2, x.size());
            assertArrayEquals("10234:10234".getBytes(StandardCharsets.UTF_8), x.get("user.lindeck.owner"));
            assertArrayEquals(capability, x.get("user.lindeck.capability"));
        }
    }

    @Test
    public void imageFoundInEarlierExports() throws Exception {
        String[] before = {"rootfs/", "rootfs/bin", "rootfs/etc/", "rootfs/etc/lindeck/", "rootfs/etc/lindeck/image-settings"};
        assertTrue(hasImageMarker(before, "rootfs/etc/lindeck-image.json", "rootfs/usr/"));
        // The search ends after the place where the marker would be.
        assertFalse(hasImageMarker(before, "rootfs/etc/locale.conf", "rootfs/etc/lindeck-image.json"));
        assertFalse(hasImageMarker(before));
    }

    private static boolean hasImageMarker(String[] before, String... after) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (TarArchiveOutputStream tar = InstallationArchive.newTar(bytes)) {
            for (String[] names : new String[][]{before, after}) {
                for (String name : names) {
                    tar.putArchiveEntry(new TarArchiveEntry(name));
                    tar.closeArchiveEntry();
                }
            }
            tar.finish();
        }
        return InstallationArchive.hasImageMarker(
                new TarArchiveInputStream(new ByteArrayInputStream(bytes.toByteArray()), "UTF-8"));
    }

    @Test
    public void symlinksIntoTheOldStorageMove() {
        String pkg = "io.github.aaron_gh.lindeck";
        String[] old = {"/data/data/" + pkg + "/files/rootfs", "/data/user/0/" + pkg + "/files/rootfs"};
        String[] same = old.clone();
        // The same paths: targets don't change.
        assertEquals(old[0] + "/usr/bin/.l2s.unzip0001", InstallationArchive.relink(old[0] + "/usr/bin/.l2s.unzip0001", old, same));
        // Another Android user: canonical to canonical, absolute to absolute.
        String[] other = {"/data/user/10/" + pkg + "/files/rootfs", "/data/user/10/" + pkg + "/files/rootfs"};
        assertEquals(other[0] + "/usr/lib/.l2s.libfoo0001",
                InstallationArchive.relink(old[0] + "/usr/lib/.l2s.libfoo0001", old, other));
        assertEquals(other[1] + "/x", InstallationArchive.relink(old[1] + "/x", old, other));
        // Not inside the folder: kept.
        assertEquals("/data/data/" + pkg + "/files/rootfs-ubuntu/x",
                InstallationArchive.relink("/data/data/" + pkg + "/files/rootfs-ubuntu/x", old, other));
        assertEquals("../lib/libc.so.6", InstallationArchive.relink("../lib/libc.so.6", old, other));
        assertEquals("/usr/bin/python3", InstallationArchive.relink("/usr/bin/python3", old, other));
    }

    @Test
    public void ownersOfTheOldAppGetTheNewIds() {
        assertEquals("10301:10301", InstallationArchive.remapOwner("10234:10234", 10234, 10234, 10301, 10301));
        assertEquals("0:10301", InstallationArchive.remapOwner("0:10234", 10234, 10234, 10301, 10301));
        assertEquals("100:101", InstallationArchive.remapOwner("100:101", 10234, 10234, 10301, 10301));
        assertEquals("garbage", InstallationArchive.remapOwner("garbage", 10234, 10234, 10301, 10301));
    }

    @Test
    public void nixosIdsChange() {
        String text = "{\n  lindeck.uid = 10234;\n  lindeck.gid = 10234;\n  lindeck.session.enable = true;\n}\n";
        String changed = InstallationArchive.setNixId(InstallationArchive.setNixId(text, "uid", 10301), "gid", 10302);
        assertEquals("{\n  lindeck.uid = 10301;\n  lindeck.gid = 10302;\n  lindeck.session.enable = true;\n}\n", changed);
    }
}
