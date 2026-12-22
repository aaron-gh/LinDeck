package io.github.aaron_gh.lindeck;

import android.content.Context;
import android.hardware.input.InputManager;
import android.os.Handler;
import android.os.HandlerThread;
import android.system.ErrnoException;
import android.system.Os;
import android.util.SparseArray;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * Game controllers connected to Android, as Linux evdev devices: each is an Xbox 360 controller at
 * /dev/input/eventN (N from 64) for SDL, Wine and other Linux programs. liblindeck-hid.so
 * (lindeck-evdev.c) reads the description in /run/lindeck/input/eventN, which proot shows as
 * /dev/input, and the events from /run/lindeck/pads/eventN.sock.
 *
 * Buttons come from LinDeck Keyboard's key events; sticks and triggers from its motion events
 * (Android 14 and later) or from Desktop View while it is in front. While keyboard capture is off,
 * controllers go to Android.
 */
final class Gamepads {
    private static final int FIRST_EVENT = 64;

    // Linux input event types and codes (linux/input-event-codes.h).
    private static final int EV_SYN = 0, EV_KEY = 1, EV_ABS = 3;
    private static final int BTN_A = 0x130, BTN_B = 0x131, BTN_X = 0x133, BTN_Y = 0x134, BTN_TL = 0x136,
            BTN_TR = 0x137, BTN_SELECT = 0x13a, BTN_START = 0x13b, BTN_MODE = 0x13c, BTN_THUMBL = 0x13d,
            BTN_THUMBR = 0x13e;
    private static final int ABS_X = 0, ABS_Y = 1, ABS_Z = 2, ABS_RX = 3, ABS_RY = 4, ABS_RZ = 5,
            ABS_HAT0X = 0x10, ABS_HAT0Y = 0x11;
    private static final int[] BUTTONS = {BTN_A, BTN_B, BTN_X, BTN_Y, BTN_TL, BTN_TR, BTN_SELECT, BTN_START,
            BTN_MODE, BTN_THUMBL, BTN_THUMBR};

    private static final HandlerThread thread = new HandlerThread("game controllers");
    private static Handler handler;
    private static Context context;
    private static File inputDir;
    private static File socketDir;
    private static volatile boolean running;
    private static InputManager inputManager;
    /** By Android input device ID. */
    private static final SparseArray<Pad> pads = new SparseArray<>();

    private static final InputManager.InputDeviceListener listener = new InputManager.InputDeviceListener() {
        @Override
        public void onInputDeviceAdded(int id) {
            added(id);
        }

        @Override
        public void onInputDeviceRemoved(int id) {
            removed(id);
        }

        @Override
        public void onInputDeviceChanged(int id) {
            removed(id);
            added(id);
        }
    };

    private Gamepads() {
    }

    /** At session start. */
    static synchronized void start(Context c, Paths paths) {
        if (running) return;
        if (handler == null) {
            thread.start();
            handler = new Handler(thread.getLooper());
        }
        context = c.getApplicationContext();
        inputDir = new File(paths.run, "input");
        socketDir = new File(paths.run, "pads");
        handler.post(() -> {
            clear(inputDir);
            clear(socketDir);
            inputManager = context.getSystemService(InputManager.class);
            running = true;
            inputManager.registerInputDeviceListener(listener, handler);
            for (int id : inputManager.getInputDeviceIds()) added(id);
            update();
        });
    }

    /** At session end. */
    static synchronized void stop() {
        if (handler == null) return;
        handler.post(() -> {
            if (!running) return;
            running = false;
            inputManager.unregisterInputDeviceListener(listener);
            synchronized (Gamepads.class) {
                for (int i = 0; i < pads.size(); i++) pads.valueAt(i).close();
                pads.clear();
            }
            clear(inputDir);
            clear(socketDir);
            update();
        });
    }

    /**
     * The Linux folders, made at each start: /run/lindeck/input is proot's /dev/input. Devices below
     * FIRST_EVENT are LinDeck's seat's ({@link VirtualSeat}).
     */
    private static void clear(File dir) {
        File[] files = dir.listFiles();
        if (files != null) {
            for (File f : files) {
                java.util.regex.Matcher m = java.util.regex.Pattern.compile("\\.?event(\\d+)(\\.sock)?").matcher(f.getName());
                if (m.matches() && Integer.parseInt(m.group(1)) < FIRST_EVENT) continue;
                f.delete();
            }
        }
        dir.mkdirs();
        try {
            Os.chmod(dir.getAbsolutePath(), 0755);
        } catch (ErrnoException ignored) {
        }
    }

    static boolean isGamepad(InputDevice d) {
        if (d == null || d.isVirtual()) return false;
        int s = d.getSources();
        boolean pad = (s & InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD
                || (s & InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK;
        // Keyboards with game keys (keyboard phones, or external keyboards that expose joystick
        // axes and report KEYBOARD_TYPE_NON_ALPHABETIC) stay keyboards.
        return pad && !KeyForwardService.isHardwareKeyboard(d);
    }

    /** Whether controllers go to Linux now: a session runs, and keyboard capture is active. */
    static boolean capturing() {
        Context c = context;
        return running && c != null && Settings.gamepads(c) && InputController.captureActive(c);
    }

    /** After capture changes: LinDeck Keyboard takes joystick motion only while controllers go to Linux. */
    static void update() {
        KeyForwardService s = KeyForwardService.instance();
        if (s != null) s.setJoystickCapture(capturing() && hasPads());
    }

    private static synchronized boolean hasPads() {
        return pads.size() > 0;
    }

    private static synchronized Pad pad(int deviceId) {
        return pads.get(deviceId);
    }

    /** A controller's button; true when it went to Linux. Any thread. */
    static boolean key(KeyEvent e) {
        if (!capturing()) return false;
        Pad p = pad(e.getDeviceId());
        if (p == null) return false;
        int action = e.getAction();
        if (action != KeyEvent.ACTION_DOWN && action != KeyEvent.ACTION_UP) return true;
        if (e.getRepeatCount() == 0) p.key(e.getKeyCode(), action == KeyEvent.ACTION_DOWN);
        return true;
    }

    /** A controller's sticks, triggers and hat; true when they went to Linux. Any thread. */
    static boolean motion(MotionEvent e) {
        if ((e.getSource() & InputDevice.SOURCE_JOYSTICK) != InputDevice.SOURCE_JOYSTICK || !capturing()) return false;
        Pad p = pad(e.getDeviceId());
        if (p == null) return false;
        if (e.getActionMasked() == MotionEvent.ACTION_MOVE) p.motion(e);
        return true;
    }

    private static void added(int id) {
        if (!running || pad(id) != null) return;
        InputDevice d = InputDevice.getDevice(id);
        if (!isGamepad(d)) return;
        int n = FIRST_EVENT;
        synchronized (Gamepads.class) {
            for (boolean used = true; used; ) {
                used = false;
                for (int i = 0; i < pads.size(); i++) {
                    if (pads.valueAt(i).number == n) {
                        used = true;
                        n++;
                    }
                }
            }
        }
        try {
            Pad p = new Pad(d, n);
            synchronized (Gamepads.class) {
                pads.put(id, p);
            }
            Log.line("Game controller " + d.getName() + ": /dev/input/event" + n);
        } catch (IOException e) {
            Log.line("Game controller " + d.getName() + ": " + e.getMessage());
        }
        update();
    }

    private static void removed(int id) {
        Pad p;
        synchronized (Gamepads.class) {
            p = pads.get(id);
            pads.remove(id);
        }
        if (p == null) return;
        p.close();
        Log.line("Game controller removed: /dev/input/event" + p.number);
        update();
    }

    /** One controller: its description, its socket, and the state last sent. */
    private static final class Pad {
        final int number;
        final File description;
        final SecurityKeys.Server server;
        /** Right stick on AXIS_Z/AXIS_RZ (most controllers) or AXIS_RX/AXIS_RY. */
        final boolean rightOnZ;
        final boolean analogLeftTrigger;
        final boolean analogRightTrigger;
        private final int[] abs = new int[0x40];
        /** Hat values from d-pad keys, for controllers whose d-pad is buttons. */
        private int keyHatX, keyHatY;
        private int axisHatX, axisHatY;

        Pad(InputDevice d, int number) throws IOException {
            this.number = number;
            rightOnZ = d.getMotionRange(MotionEvent.AXIS_Z, InputDevice.SOURCE_JOYSTICK) != null
                    && d.getMotionRange(MotionEvent.AXIS_RZ, InputDevice.SOURCE_JOYSTICK) != null;
            analogLeftTrigger = has(d, MotionEvent.AXIS_LTRIGGER) || has(d, MotionEvent.AXIS_BRAKE)
                    || (rightOnZ && has(d, MotionEvent.AXIS_RX));
            analogRightTrigger = has(d, MotionEvent.AXIS_RTRIGGER) || has(d, MotionEvent.AXIS_GAS)
                    || (rightOnZ && has(d, MotionEvent.AXIS_RY));
            server = new SecurityKeys.Server(new File(socketDir, "event" + number + ".sock"), null);
            StringBuilder keys = new StringBuilder();
            for (int b : BUTTONS) keys.append(keys.length() > 0 ? " " : "").append(b);
            String stick = ":-32768:32767:16:128";
            String text = "NAME=Microsoft X-Box 360 pad\n"
                    + "PHYS=lindeck/android-" + d.getId() + "\n"
                    + "UNIQ=" + clean(d.getName()) + "\n"
                    + "BUS=0003\nVENDOR=045e\nPRODUCT=028e\nVERSION=0114\n"
                    + "KEYS=" + keys + "\n"
                    + "ABS=" + ABS_X + stick + " " + ABS_Y + stick + " " + ABS_Z + ":0:255:0:0 " + ABS_RX + stick + " "
                    + ABS_RY + stick + " " + ABS_RZ + ":0:255:0:0 " + ABS_HAT0X + ":-1:1:0:0 " + ABS_HAT0Y + ":-1:1:0:0\n";
            // Linux programs watch the folder: the description appears complete, after the socket.
            description = new File(inputDir, "event" + number);
            File tmp = new File(inputDir, ".event" + number);
            java.nio.file.Files.write(tmp.toPath(), text.getBytes(StandardCharsets.UTF_8));
            try {
                Os.chmod(tmp.getAbsolutePath(), 0644);
            } catch (ErrnoException ignored) {
            }
            if (!tmp.renameTo(description)) {
                server.close();
                throw new IOException("Could not write " + description);
            }
        }

        private static boolean has(InputDevice d, int axis) {
            return d.getMotionRange(axis, InputDevice.SOURCE_JOYSTICK) != null;
        }

        private static String clean(String s) {
            return s == null ? "" : s.replaceAll("[\\x00-\\x1f]", " ").trim();
        }

        synchronized void key(int keyCode, boolean down) {
            int button = button(keyCode);
            if (button != 0) {
                send(EV_KEY, button, down ? 1 : 0);
            } else if (keyCode == KeyEvent.KEYCODE_BUTTON_L2 && !analogLeftTrigger) {
                send(EV_ABS, ABS_Z, down ? 255 : 0);
            } else if (keyCode == KeyEvent.KEYCODE_BUTTON_R2 && !analogRightTrigger) {
                send(EV_ABS, ABS_RZ, down ? 255 : 0);
            } else if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                keyHatX = down ? (keyCode == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : 1) : 0;
                abs(ABS_HAT0X, keyHatX != 0 ? keyHatX : axisHatX);
            } else if (keyCode == KeyEvent.KEYCODE_DPAD_UP || keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                keyHatY = down ? (keyCode == KeyEvent.KEYCODE_DPAD_UP ? -1 : 1) : 0;
                abs(ABS_HAT0Y, keyHatY != 0 ? keyHatY : axisHatY);
            } else {
                return;
            }
            send(EV_SYN, 0, 0);
        }

        private static int button(int keyCode) {
            switch (keyCode) {
                case KeyEvent.KEYCODE_BUTTON_A: return BTN_A;
                case KeyEvent.KEYCODE_BUTTON_B: return BTN_B;
                case KeyEvent.KEYCODE_BUTTON_X: return BTN_X;
                case KeyEvent.KEYCODE_BUTTON_Y: return BTN_Y;
                case KeyEvent.KEYCODE_BUTTON_L1: return BTN_TL;
                case KeyEvent.KEYCODE_BUTTON_R1: return BTN_TR;
                case KeyEvent.KEYCODE_BUTTON_SELECT:
                case KeyEvent.KEYCODE_BACK: return BTN_SELECT;
                case KeyEvent.KEYCODE_BUTTON_START:
                case KeyEvent.KEYCODE_MENU: return BTN_START;
                case KeyEvent.KEYCODE_BUTTON_MODE: return BTN_MODE;
                case KeyEvent.KEYCODE_BUTTON_THUMBL: return BTN_THUMBL;
                case KeyEvent.KEYCODE_BUTTON_THUMBR: return BTN_THUMBR;
                default: return 0;
            }
        }

        synchronized void motion(MotionEvent e) {
            boolean changed = abs(ABS_X, stick(e.getAxisValue(MotionEvent.AXIS_X)));
            changed |= abs(ABS_Y, stick(e.getAxisValue(MotionEvent.AXIS_Y)));
            changed |= abs(ABS_RX, stick(e.getAxisValue(rightOnZ ? MotionEvent.AXIS_Z : MotionEvent.AXIS_RX)));
            changed |= abs(ABS_RY, stick(e.getAxisValue(rightOnZ ? MotionEvent.AXIS_RZ : MotionEvent.AXIS_RY)));
            if (analogLeftTrigger) {
                float t = Math.max(e.getAxisValue(MotionEvent.AXIS_LTRIGGER), e.getAxisValue(MotionEvent.AXIS_BRAKE));
                if (rightOnZ) t = Math.max(t, e.getAxisValue(MotionEvent.AXIS_RX));
                changed |= abs(ABS_Z, trigger(t));
            }
            if (analogRightTrigger) {
                float t = Math.max(e.getAxisValue(MotionEvent.AXIS_RTRIGGER), e.getAxisValue(MotionEvent.AXIS_GAS));
                if (rightOnZ) t = Math.max(t, e.getAxisValue(MotionEvent.AXIS_RY));
                changed |= abs(ABS_RZ, trigger(t));
            }
            axisHatX = Math.round(e.getAxisValue(MotionEvent.AXIS_HAT_X));
            axisHatY = Math.round(e.getAxisValue(MotionEvent.AXIS_HAT_Y));
            changed |= abs(ABS_HAT0X, keyHatX != 0 ? keyHatX : axisHatX);
            changed |= abs(ABS_HAT0Y, keyHatY != 0 ? keyHatY : axisHatY);
            if (changed) send(EV_SYN, 0, 0);
        }

        private static int stick(float v) {
            return Math.max(-32768, Math.min(32767, Math.round(v * 32767f)));
        }

        private static int trigger(float v) {
            return Math.max(0, Math.min(255, Math.round(v * 255f)));
        }

        /** Sends an axis value when it changed; true if it did. */
        private boolean abs(int axis, int value) {
            if (abs[axis] == value) return false;
            abs[axis] = value;
            send(EV_ABS, axis, value);
            return true;
        }

        /** struct input_event on arm64: time (two longs, set by the reader), type, code, value. */
        private void send(int type, int code, int value) {
            ByteBuffer b = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN);
            b.putLong(0).putLong(0).putShort((short) type).putShort((short) code).putInt(value);
            server.sendAll(b.array());
        }

        void close() {
            description.delete();
            server.close();
        }

        @Override
        public String toString() {
            return String.format(Locale.ROOT, "event%d", number);
        }
    }
}
