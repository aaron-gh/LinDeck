package io.github.aaron_gh.lindeck;

import android.view.InputDevice;

import java.util.HashSet;
import java.util.Set;

/**
 * The arrow keys of a keyboard phone's trackpad, such as the Zinwa Q25's: one swipe sends several
 * presses, and a diagonal swipe presses two directions. An arrow key pressed less than
 * {@link #SWIPE_GAP_MS} after the trackpad's last one, in any direction, is part of the same swipe
 * and is dropped, with its repeats and release: each swipe moves once, in the direction it started.
 */
final class TrackpadArrows {
    static final long SWIPE_GAP_MS = 150;

    private long lastPress = Long.MIN_VALUE / 2;
    private final Set<Integer> dropped = new HashSet<>();

    /** A built-in keyboard with a pointer: its arrow keys are a trackpad's. */
    static boolean isTrackpad(InputDevice d) {
        return d != null && !d.isVirtual() && !d.isExternal() && d.supportsSource(InputDevice.SOURCE_MOUSE);
    }

    static boolean isArrow(int code) {
        return code == KeyCodes.UP || code == KeyCodes.DOWN || code == KeyCodes.LEFT || code == KeyCodes.RIGHT;
    }

    /** Whether the key event goes on; false drops it. [time]: its event time in milliseconds. */
    boolean pass(int code, boolean down, int repeatCount, long time) {
        if (!isArrow(code)) return true;
        if (!down) return !dropped.remove(code);
        if (repeatCount > 0) return !dropped.contains(code);
        long last = lastPress;
        lastPress = time;
        if (time - last < SWIPE_GAP_MS) {
            dropped.add(code);
            return false;
        }
        dropped.remove(code);
        return true;
    }
}
