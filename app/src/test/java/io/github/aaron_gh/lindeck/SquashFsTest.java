package io.github.aaron_gh.lindeck;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.Map;

/**
 * Reads a real image: LINDECK_SQUASHFS_TEST names a squashfs image, and LINDECK_SQUASHFS_TREE the same
 * image extracted by unsquashfs, to compare every file, link and folder with. Skipped without them.
 */
public class SquashFsTest {
    @Test
    public void matchesUnsquashfs() throws Exception {
        String image = System.getenv("LINDECK_SQUASHFS_TEST");
        String tree = System.getenv("LINDECK_SQUASHFS_TREE");
        assumeTrue(image != null && tree != null);
        Map<Integer, Integer> counts = new HashMap<>();
        long[] bytes = {0};
        try (SquashFs fs = new SquashFs(new File(image))) {
            fs.walk(e -> {
                counts.merge(e.type, 1, Integer::sum);
                File f = new File(tree, e.path);
                switch (e.type) {
                    case SquashFs.DIR:
                        assertTrue(e.path, f.isDirectory());
                        break;
                    case SquashFs.SYMLINK:
                        assertEquals(e.path, Files.readSymbolicLink(f.toPath()).toString(), e.linkTarget);
                        break;
                    case SquashFs.FILE: {
                        ByteArrayOutputStream out = new ByteArrayOutputStream();
                        fs.copy(e, out);
                        assertEquals(e.path, e.size, out.size());
                        assertArrayEquals(e.path, Files.readAllBytes(f.toPath()), out.toByteArray());
                        bytes[0] += e.size;
                        break;
                    }
                    default:
                        break;
                }
            });
        }
        System.out.println("squashfs: " + counts + ", " + bytes[0] + " bytes");
        assertTrue(counts.getOrDefault(SquashFs.FILE, 0) > 0);
    }

    /** LINDECK_SQUASHFS_TEST's signature (the .asc beside it), by the linuxcontainers.org image key. */
    @Test
    public void signature() throws Exception {
        String image = System.getenv("LINDECK_SQUASHFS_TEST");
        assumeTrue(image != null && new File(image + ".asc").isFile());
        PgpSignature s = RootfsInstaller.linuxContainersSignature(
                new String(Files.readAllBytes(new File(image + ".asc").toPath()), java.nio.charset.StandardCharsets.UTF_8));
        byte[] data = Files.readAllBytes(new File(image).toPath());
        s.update(data, 0, data.length);
        assertTrue(s.verify());
    }
}
