package io.github.aaron_gh.lindeck;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.graphics.Rect;
import android.graphics.Region;
import android.os.Handler;
import android.os.Looper;
import android.view.Display;
import android.view.InputDevice;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityWindowInfo;

/**
 * Takes hardware keyboard events before Android handles them and passes them to {@link KeyEngine}.
 * Phone buttons (volume, power) on non-keyboard devices and virtual keyboards are never taken.
 *
 * While the gesture pad is open, sets Android 11's touch exploration passthrough region to it, so
 * touches reach the pad past the Android screen reader. Screen readers can reset the region on
 * window changes; it is set again after each.
 */
public class KeyForwardService extends AccessibilityService {
    interface CaptureListener {
        /** [held]: other keys held when [evdev] was pressed. */
        void onKey(int evdev, int[] held);
    }

    /** Set by binding and remap editors: the next press is reported instead of being handled. */
    static volatile CaptureListener captureListener;
    private static volatile KeyForwardService running;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable reassert = this::applyRegion;
    private InputController input;
    /** Keys whose press went to a capture listener: their releases are dropped. */
    private final java.util.Set<Integer> captured = new java.util.HashSet<>();
    /** Recording: keys held that a key pressed next is reported with. */
    private final java.util.LinkedHashSet<Integer> recordingHeld = new java.util.LinkedHashSet<>();
    private boolean recordingUsed;
    /** Devices whose keys were left to Android because they aren't hardware keyboards; logged once each. */
    private final java.util.Set<String> ignoredDevices = new java.util.HashSet<>();
    private final TrackpadArrows trackpad = new TrackpadArrows();

    private void report(CaptureListener listener, int code) {
        int[] held = new int[recordingHeld.size()];
        int i = 0;
        for (int m : recordingHeld) if (m != code) held[i++] = m;
        int[] with = java.util.Arrays.copyOf(held, i);
        main.post(() -> listener.onKey(code, with));
    }

    static boolean isRunning() {
        return running != null;
    }

    static KeyForwardService instance() {
        return running;
    }

    @Override
    protected void onServiceConnected() {
        running = this;
        KeyLog.init(this);
        input = InputController.get(this);
        AccessibilityServiceInfo info = getServiceInfo();
        info.flags |= AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS
                | AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS;
        setServiceInfo(info);
        applyRegion();
        Log.line("LinDeck Keyboard connected");
        SandFlyKeys.update();
        Gamepads.update();
    }

    @Override
    public boolean onUnbind(android.content.Intent intent) {
        if (input != null) input.engine.releaseAll();
        clearRegion();
        running = null;
        SandFlyKeys.update();
        return super.onUnbind(intent);
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (GesturePadActivity.showing == null && DesktopViewActivity.showing == null && XServer.display == null) return;
        int t = event.getEventType();
        if (t == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED || t == AccessibilityEvent.TYPE_WINDOWS_CHANGED) {
            main.removeCallbacks(reassert);
            main.postDelayed(reassert, 120);
        }
    }

    @Override
    public void onInterrupt() {
    }

    /** Timing mode, on while files/run/key-timing exists: logs key delays and accepts adb input keys. */
    private boolean timing() {
        return new java.io.File(getFilesDir(), "run/key-timing").exists();
    }

    /**
     * Android 14 and later: joystick motion (sticks, triggers) comes to this service instead of the
     * app in front while [on], for {@link Gamepads}.
     */
    void setJoystickCapture(boolean on) {
        if (android.os.Build.VERSION.SDK_INT < 34) return;
        main.post(() -> {
            AccessibilityServiceInfo info = getServiceInfo();
            if (info == null) return;
            int sources = on ? InputDevice.SOURCE_JOYSTICK : 0;
            if (info.getMotionEventSources() == sources) return;
            try {
                info.setMotionEventSources(sources);
                setServiceInfo(info);
            } catch (RuntimeException e) {
                Log.line("Game controllers: sticks and triggers go to Android: " + e.getMessage());
            }
        });
    }

    @Override
    public void onMotionEvent(MotionEvent e) {
        Gamepads.motion(e);
    }

    @Override
    protected boolean onKeyEvent(KeyEvent e) {
        // Game controllers' buttons, while controllers go to Linux.
        if (Gamepads.key(e)) return true;
        long received = android.os.SystemClock.uptimeMillis();
        boolean timing = timing();
        KeyLog.init(this);
        boolean log = KeyLog.on();
        if (log) {
            InputDevice d = e.getDevice();
            KeyLog.line("in " + (e.getAction() == KeyEvent.ACTION_DOWN ? "down" : e.getAction() == KeyEvent.ACTION_UP ? "up" : "action " + e.getAction())
                    + " scan " + e.getScanCode() + " " + KeyEvent.keyCodeToString(e.getKeyCode()) + " repeat " + e.getRepeatCount()
                    + " meta 0x" + Integer.toHexString(e.getMetaState()) + " event " + e.getEventTime()
                    + " device " + (d == null ? "none" : d.getName() + (d.isVirtual() ? " (virtual)" : "") + " type " + d.getKeyboardType()));
        }
        if (!fromKeyboard(e) && !(timing && e.getDeviceId() == KeyCharacterMap.VIRTUAL_KEYBOARD)) {
            logIgnored(e);
            if (log) KeyLog.line("  to Android: not from an alphabetic hardware keyboard");
            return false;
        }
        int code = KeyCodes.evdev(e);
        if (code == 0) {
            if (log) KeyLog.line("  to Android: no evdev code");
            return false;
        }
        // While keys go to Linux: one arrow key per trackpad swipe.
        if (TrackpadArrows.isArrow(code) && captureListener == null && input.captureActive()
                && TrackpadArrows.isTrackpad(e.getDevice())
                && (e.getAction() == KeyEvent.ACTION_DOWN || e.getAction() == KeyEvent.ACTION_UP)
                && !trackpad.pass(code, e.getAction() == KeyEvent.ACTION_DOWN, e.getRepeatCount(), e.getEventTime())) {
            if (log) KeyLog.line("  key " + KeyLog.key(code) + " dropped: same trackpad swipe");
            return true;
        }
        if (log) {
            boolean r = handle(e, code);
            InputConfig c = input.config;
            Profile p = c.active(Profile.Kind.KEYBOARD);
            KeyLog.line("  key " + KeyLog.key(code) + (r ? " consumed" : " to Android") + "; capture " + input.captureActive()
                    + ", session " + input.sessionConnected() + ", " + (c.direct ? "direct mode" : "profile " + (p == null ? "none" : p.name)));
            return r;
        }
        if (timing && e.getAction() == KeyEvent.ACTION_DOWN) {
            boolean r = handle(e, code);
            Log.line("timing: key " + code + " event " + e.getEventTime() + " service +" + (received - e.getEventTime())
                    + " ms, handled +" + (android.os.SystemClock.uptimeMillis() - e.getEventTime()) + " ms");
            return r;
        }
        return handle(e, code);
    }

    private boolean handle(KeyEvent e, int code) {

        CaptureListener listener = captureListener;
        if (listener != null) {
            // Recording: a key pressed while others are held is reported with them. Modifiers, and
            // a key pressed while none is held, wait: released without another key, they are the key.
            if (e.getAction() == KeyEvent.ACTION_DOWN) {
                if (e.getRepeatCount() > 0) return true;
                if (KeyCodes.isModifier(code) || recordingHeld.isEmpty()) {
                    recordingHeld.add(code);
                } else {
                    report(listener, code);
                    recordingUsed = true;
                    captured.add(code);
                }
                return true;
            }
            if (recordingHeld.remove(code)) {
                if (!recordingUsed) report(listener, code);
                recordingUsed = !recordingHeld.isEmpty();
                return true;
            }
            captured.remove(code);
            return true;
        }
        // Keys still held from a recording: their releases are dropped.
        captured.addAll(recordingHeld);
        recordingHeld.clear();
        recordingUsed = false;
        if (e.getAction() == KeyEvent.ACTION_UP && captured.remove(code)) return true;
        int action = e.getAction();
        if (action != KeyEvent.ACTION_DOWN && action != KeyEvent.ACTION_UP) return false;
        return input.engine.onKey(action == KeyEvent.ACTION_DOWN, e.getRepeatCount(), code, e);
    }

    /** Called when capture is switched from the app's UI. */
    static void onCaptureChanged(boolean on) {
        KeyForwardService s = running;
        if (s != null && !on) s.main.post(() -> s.input.engine.releaseAll());
    }

    /** Sets the passthrough region to the gesture pad's screen, or clears it. */
    void applyRegion() {
        GesturePadActivity pad = GesturePadActivity.showing;
        DesktopViewActivity view = DesktopViewActivity.showing;
        Rect area = pad != null ? pad.touchArea() : view != null ? view.touchArea() : XServer.touchArea();
        if (area == null) {
            clearRegion();
            return;
        }
        Region region = new Region(area);
        Rect bounds = new Rect();
        for (AccessibilityWindowInfo w : getWindows()) {
            int type = w.getType();
            if (type == AccessibilityWindowInfo.TYPE_SYSTEM || type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY
                    || type == AccessibilityWindowInfo.TYPE_INPUT_METHOD) {
                w.getBoundsInScreen(bounds);
                region.op(bounds, Region.Op.DIFFERENCE);
            }
        }
        try {
            setTouchExplorationPassthroughRegion(Display.DEFAULT_DISPLAY, region);
        } catch (RuntimeException ignored) {
        }
    }

    void clearRegion() {
        main.removeCallbacks(reassert);
        try {
            setTouchExplorationPassthroughRegion(Display.DEFAULT_DISPLAY, new Region());
        } catch (RuntimeException ignored) {
        }
    }

    private void logIgnored(KeyEvent e) {
        InputDevice d = e.getDevice();
        if (d == null || e.isSystem() || KeyEvent.isGamepadButton(e.getKeyCode())) return;
        if (!ignoredDevices.add(d.getDescriptor())) return;
        Log.line("Keys from " + d.getName() + " go to Android: "
                + (d.isVirtual() ? "virtual device" : "keyboard type " + d.getKeyboardType()));
    }

    private static final int[] ALPHABETIC_KEYS = {
            KeyEvent.KEYCODE_A, KeyEvent.KEYCODE_Q, KeyEvent.KEYCODE_Z,
            KeyEvent.KEYCODE_SPACE, KeyEvent.KEYCODE_ENTER
    };

    /**
     * True for non-virtual hardware keyboards, including external keyboards that expose joystick
     * axes and cause Android to report {@link InputDevice#KEYBOARD_TYPE_NON_ALPHABETIC}.
     */
    static boolean isHardwareKeyboard(InputDevice d) {
        if (d == null || d.isVirtual()) return false;
        if (d.getKeyboardType() == InputDevice.KEYBOARD_TYPE_ALPHABETIC) return true;
        if (d.getKeyboardType() == InputDevice.KEYBOARD_TYPE_NON_ALPHABETIC
                && d.isExternal()
                && (d.getSources() & InputDevice.SOURCE_KEYBOARD) == InputDevice.SOURCE_KEYBOARD) {
            for (boolean has : d.hasKeys(ALPHABETIC_KEYS)) {
                if (!has) return false;
            }
            return true;
        }
        return false;
    }

    private static boolean fromKeyboard(KeyEvent e) {
        return isHardwareKeyboard(e.getDevice());
    }
}
