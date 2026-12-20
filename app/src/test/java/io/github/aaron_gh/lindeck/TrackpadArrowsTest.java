package io.github.aaron_gh.lindeck;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class TrackpadArrowsTest {
    private final TrackpadArrows t = new TrackpadArrows();

    @Test public void oneSwipeMovesOnce() {
        // The Q25 sends a swipe as presses about 68 ms apart.
        assertTrue(t.pass(KeyCodes.DOWN, true, 0, 1000));
        assertTrue(t.pass(KeyCodes.DOWN, false, 0, 1010));
        assertFalse(t.pass(KeyCodes.DOWN, true, 0, 1068));
        assertFalse(t.pass(KeyCodes.DOWN, false, 0, 1078));
        assertFalse(t.pass(KeyCodes.DOWN, true, 0, 1136));
        assertFalse(t.pass(KeyCodes.DOWN, false, 0, 1146));
        // The next swipe, after a pause.
        assertTrue(t.pass(KeyCodes.DOWN, true, 0, 1400));
        assertTrue(t.pass(KeyCodes.DOWN, false, 0, 1410));
    }

    @Test public void diagonalSwipeMovesInTheFirstDirectionOnly() {
        assertTrue(t.pass(KeyCodes.RIGHT, true, 0, 1000));
        assertFalse(t.pass(KeyCodes.DOWN, true, 0, 1005));
        assertTrue(t.pass(KeyCodes.RIGHT, false, 0, 1010));
        assertFalse(t.pass(KeyCodes.DOWN, true, 1, 1012));
        assertFalse(t.pass(KeyCodes.DOWN, false, 0, 1015));
    }

    @Test public void otherKeysPass() {
        assertTrue(t.pass(KeyCodes.ENTER, true, 0, 1000));
        assertTrue(t.pass(KeyCodes.ENTER, true, 0, 1001));
    }
}
