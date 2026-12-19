package io.github.aaron_gh.lindeck;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.List;

/** Update System's carry-over (ArchImage.SystemUpdate). */
public class ArchImageTest {
    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void userLineReplaced() {
        String image = "root:*:20000::::::\nuser::20000:0:99999:7:::\nbin:!*:20000::::::\n";
        String replaced = ArchImage.replaceUserLine(image, "user:$6$abc:20100:0:99999:7:::");
        assertEquals("root:*:20000::::::\nuser:$6$abc:20100:0:99999:7:::\nbin:!*:20000::::::\n", replaced);
        assertNull(ArchImage.replaceUserLine("root:*:20000::::::\n", "user:x:1:::::::"));
    }

    @Test
    public void passwordCarriesOver() throws IOException {
        File current = tmp.newFolder("current");
        File incoming = tmp.newFolder("incoming");
        write(new File(current, "etc/shadow"), "root:*:1::::::\nuser:$6$secret:2:0:99999:7:::\n");
        write(new File(incoming, "etc/shadow"), "root:*:3::::::\nuser::3:0:99999:7:::\n");
        ArchImage.copyUserPassword(current, incoming);
        assertEquals("root:*:3::::::\nuser:$6$secret:2:0:99999:7:::\n", read(new File(incoming, "etc/shadow")));
    }

    @Test
    public void userFilesOfOptAndLocalBin() throws IOException {
        File current = tmp.newFolder("current");
        File incoming = tmp.newFolder("incoming");
        // The user's.
        new File(current, "opt/myapp").mkdirs();
        write(new File(current, "usr/local/bin/backup.sh"), "#!/bin/sh\nrsync -a ~ /sdcard/backup\n");
        // LinDeck's earlier LINDA build and LinDeck Classic's launchers.
        new File(current, "opt/linda-src").mkdirs();
        new File(current, "opt/python").mkdirs();
        write(new File(current, "usr/local/bin/lindeck-wm"), "#!/bin/sh\nexec python3 /run/lindeck/distro/lindeck-wm.py \"$@\"\n");
        write(new File(current, "usr/local/bin/xdg-terminal-exec"), "#!/bin/sh\nexec lindeck-cmd -x \"$@\"\n");
        write(new File(current, "usr/local/bin/sudo"), "#!/usr/bin/python3\n");
        // In the image too.
        new File(current, "opt/linda").mkdirs();
        new File(incoming, "opt/linda").mkdirs();
        write(new File(current, "usr/local/bin/bwrap"), "#!/bin/sh\n");
        write(new File(incoming, "usr/local/bin/bwrap"), "#!/bin/sh\n");
        List<String> files = ArchImage.userFiles(current, incoming);
        files.sort(null);
        assertEquals(Arrays.asList("opt/myapp", "usr/local/bin/backup.sh"), files);
    }

    @Test
    public void launchersRecognized() throws IOException {
        File f = tmp.newFile("lindeck-calc");
        write(f, "#!/bin/sh\nexec python3 /run/lindeck/distro/lindeck-calc.py \"$@\"\n");
        assertTrue(ArchImage.isLinDeckLauncher(f));
        write(f, "#!/bin/sh\necho hello\n");
        assertFalse(ArchImage.isLinDeckLauncher(f));
    }

    private static void write(File f, String text) throws IOException {
        f.getParentFile().mkdirs();
        Files.write(f.toPath(), text.getBytes(StandardCharsets.UTF_8));
    }

    private static String read(File f) throws IOException {
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
    }
}
