package io.github.aaron_gh.lindeck;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class ProgressTest {
    private static final double EPSILON = 1e-9;

    @Test
    public void stepMarker() {
        Progress.Step s = Progress.step("@lindeck-step 3 9 Installing Firefox");
        assertEquals(3, s.index);
        assertEquals(9, s.count);
        assertEquals("Installing Firefox", s.text);
        assertNull(Progress.step("== Installing Firefox"));
        assertTrue(Progress.hidden("@lindeck-step 3 9 Installing Firefox"));
    }

    @Test
    public void apt() {
        assertEquals(0.25, Progress.within("dlstatus:3:50.0000:Retrieving file 3 of 40"), EPSILON);
        assertEquals(0.75, Progress.within("pmstatus:firefox-esr:50.0000:Installing firefox-esr (arm64)"), EPSILON);
        assertTrue(Progress.hidden("pmstatus:firefox-esr:50.0000:Installing firefox-esr (arm64)"));
        assertFalse(Progress.hidden("Setting up firefox-esr (128.0) ..."));
    }

    @Test
    public void dnf() {
        assertEquals(0.75, Progress.within("[ 5/10] Installing firefox-0:140.0-1.fc45.aarch64 100% |   1.0 MiB/s |"), EPSILON);
        assertEquals(0.25, Progress.within("[ 5/10] firefox-0:140.0-1.fc45.aarch64 100% |  12.0 MiB/s |  80.0 MiB |  00m07s"), EPSILON);
    }

    @Test
    public void pacman() {
        assertEquals(0.5, Progress.within("( 5/10) installing firefox"), EPSILON);
        assertEquals(-1, Progress.within("( 5/10) checking package integrity"), EPSILON);
    }

    @Test
    public void ninja() {
        assertEquals(0.5, Progress.within("[50/100] Compiling C object source/foo.o"), EPSILON);
    }

    @Test
    public void otherLines() {
        assertEquals(-1, Progress.within("Get:1 http://deb.debian.org/debian trixie InRelease"), EPSILON);
        assertEquals(-1, Progress.within("Exit status 0"), EPSILON);
    }
}
