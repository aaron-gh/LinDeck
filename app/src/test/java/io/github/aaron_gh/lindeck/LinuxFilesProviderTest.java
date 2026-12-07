package io.github.aaron_gh.lindeck;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

public class LinuxFilesProviderTest {
    private static File resolve(File rootfs, String path, boolean followLast) throws Exception {
        return LinuxFilesProvider.resolve(rootfs, path, followLast);
    }

    @Test
    public void linksResolveInsideTheDistribution() throws Exception {
        File rootfs = Files.createTempDirectory("rootfs").toFile();
        Path home = rootfs.toPath().resolve("home/user");
        Files.createDirectories(home.resolve("Documents"));
        Files.createDirectories(rootfs.toPath().resolve("opt/app"));
        // Absolute target: from the distribution's root, not the host's.
        Files.createSymbolicLink(home.resolve("app"), Paths.get("/opt/app"));
        // Relative target.
        Files.createSymbolicLink(home.resolve("docs"), Paths.get("Documents"));
        // proot --link2symlink: a host path into the root file system.
        Files.createSymbolicLink(home.resolve("hard"), rootfs.toPath().resolve("opt/app"));

        assertEquals(new File(rootfs, "opt/app"), resolve(rootfs, "/home/user/app", true));
        assertEquals(new File(rootfs, "opt/app/x"), resolve(rootfs, "/home/user/app/x", true));
        assertEquals(new File(rootfs, "home/user/app"), resolve(rootfs, "/home/user/app", false));
        assertEquals(new File(rootfs, "home/user/Documents/a"), resolve(rootfs, "/home/user/docs/a", false));
        assertEquals(new File(rootfs, "opt/app"), resolve(rootfs, "/home/user/hard", true));
        // ".." stops at the distribution's root.
        assertEquals(new File(rootfs, "etc"), resolve(rootfs, "/home/user/../../../../etc", true));
    }

    @Test(expected = java.io.FileNotFoundException.class)
    public void linkLoopFails() throws Exception {
        File rootfs = Files.createTempDirectory("rootfs").toFile();
        Path home = Files.createDirectories(rootfs.toPath().resolve("home/user"));
        Files.createSymbolicLink(home.resolve("a"), Paths.get("b"));
        Files.createSymbolicLink(home.resolve("b"), Paths.get("a"));
        resolve(rootfs, "/home/user/a", true);
    }
}
