package io.github.aaron_gh.lindeck;

import android.util.SparseArray;
import android.util.SparseIntArray;
import android.view.KeyEvent;

/** Linux evdev key codes (input-event-codes.h), their names, and Android key code fallbacks. */
final class KeyCodes {
    static final int ESC = 1, GRAVE = 41, BACKSPACE = 14, TAB = 15, ENTER = 28, LEFTCTRL = 29, LEFTSHIFT = 42,
            RIGHTSHIFT = 54, LEFTALT = 56, SPACE = 57, CAPSLOCK = 58, NUMLOCK = 69, SCROLLLOCK = 70,
            KP7 = 71, KP8 = 72, KP9 = 73, KP4 = 75, KP6 = 77, KP_PLUS = 78, KP1 = 79, KP3 = 81,
            F11 = 87, F12 = 88, RIGHTCTRL = 97, RIGHTALT = 100, HOME = 102, UP = 103, LEFT = 105,
            RIGHT = 106, DOWN = 108, INSERT = 110, DELETE = 111, LEFTMETA = 125,
            RIGHTMETA = 126, COMPOSE = 127, BACK = 158, HOMEPAGE = 172, SEND = 231, APPSELECT = 580,
            POWER = 116, MUTE = 113, VOLUMEDOWN = 114, VOLUMEUP = 115;

    /** Modifier keys: held with other keys rather than typing. */
    static boolean isModifier(int code) {
        return code == LEFTCTRL || code == RIGHTCTRL || code == LEFTSHIFT || code == RIGHTSHIFT || code == LEFTALT
                || code == RIGHTALT || code == LEFTMETA || code == RIGHTMETA || code == INSERT || code == CAPSLOCK;
    }

    /** Android keys whose short press LinDeck can carry out: global actions, and Call's dialer. */
    static boolean isReplayable(int code) {
        return code == BACK || code == HOMEPAGE || code == APPSELECT || code == SEND;
    }

    /** Letter keys A to Z. */
    static boolean isLetter(int code) {
        return (code >= 16 && code <= 25) || (code >= 30 && code <= 38) || (code >= 44 && code <= 50);
    }

    /**
     * Keys Android keeps unless a binding or a remap names them: phone and system keys. When Back,
     * Home, App Switch or Call waits for a hold, double press or combination, its short press runs
     * Android's action.
     */
    static boolean isAndroidKey(int code) {
        return code == BACK || code == HOMEPAGE || code == SEND || code == APPSELECT || code == POWER
                || code == MUTE || code == VOLUMEDOWN || code == VOLUMEUP || code == 217 || code == 0x8b;
    }

    private static final SparseArray<String> NAMES = new SparseArray<>();
    private static final SparseIntArray FROM_ANDROID = new SparseIntArray();

    private static void key(int evdev, String name, int android) {
        NAMES.put(evdev, name);
        if (android != 0) FROM_ANDROID.put(android, evdev);
    }

    static {
        key(ESC, "Escape", KeyEvent.KEYCODE_ESCAPE);
        String digits = "1234567890";
        for (int i = 0; i < 10; i++) {
            char d = digits.charAt(i);
            key(2 + i, String.valueOf(d), KeyEvent.KEYCODE_0 + (d - '0'));
        }
        key(12, "Minus", KeyEvent.KEYCODE_MINUS);
        key(13, "Equals", KeyEvent.KEYCODE_EQUALS);
        key(BACKSPACE, "Backspace", KeyEvent.KEYCODE_DEL);
        key(TAB, "Tab", KeyEvent.KEYCODE_TAB);
        String row1 = "QWERTYUIOP", row2 = "ASDFGHJKL", row3 = "ZXCVBNM";
        for (int i = 0; i < row1.length(); i++) key(16 + i, row1.substring(i, i + 1), KeyEvent.KEYCODE_A + row1.charAt(i) - 'A');
        for (int i = 0; i < row2.length(); i++) key(30 + i, row2.substring(i, i + 1), KeyEvent.KEYCODE_A + row2.charAt(i) - 'A');
        for (int i = 0; i < row3.length(); i++) key(44 + i, row3.substring(i, i + 1), KeyEvent.KEYCODE_A + row3.charAt(i) - 'A');
        key(26, "Left Bracket", KeyEvent.KEYCODE_LEFT_BRACKET);
        key(27, "Right Bracket", KeyEvent.KEYCODE_RIGHT_BRACKET);
        key(ENTER, "Enter", KeyEvent.KEYCODE_ENTER);
        key(LEFTCTRL, "Left Control", KeyEvent.KEYCODE_CTRL_LEFT);
        key(39, "Semicolon", KeyEvent.KEYCODE_SEMICOLON);
        key(40, "Apostrophe", KeyEvent.KEYCODE_APOSTROPHE);
        key(GRAVE, "Grave", KeyEvent.KEYCODE_GRAVE);
        key(LEFTSHIFT, "Left Shift", KeyEvent.KEYCODE_SHIFT_LEFT);
        key(43, "Backslash", KeyEvent.KEYCODE_BACKSLASH);
        key(51, "Comma", KeyEvent.KEYCODE_COMMA);
        key(52, "Period", KeyEvent.KEYCODE_PERIOD);
        key(53, "Slash", KeyEvent.KEYCODE_SLASH);
        key(RIGHTSHIFT, "Right Shift", KeyEvent.KEYCODE_SHIFT_RIGHT);
        key(55, "Numpad Multiply", KeyEvent.KEYCODE_NUMPAD_MULTIPLY);
        key(LEFTALT, "Left Alt", KeyEvent.KEYCODE_ALT_LEFT);
        key(SPACE, "Space", KeyEvent.KEYCODE_SPACE);
        key(CAPSLOCK, "Caps Lock", KeyEvent.KEYCODE_CAPS_LOCK);
        for (int i = 0; i < 10; i++) key(59 + i, "F" + (i + 1), KeyEvent.KEYCODE_F1 + i);
        key(NUMLOCK, "Num Lock", KeyEvent.KEYCODE_NUM_LOCK);
        key(SCROLLLOCK, "Scroll Lock", KeyEvent.KEYCODE_SCROLL_LOCK);
        key(71, "Numpad 7", KeyEvent.KEYCODE_NUMPAD_7);
        key(72, "Numpad 8", KeyEvent.KEYCODE_NUMPAD_8);
        key(73, "Numpad 9", KeyEvent.KEYCODE_NUMPAD_9);
        key(74, "Numpad Minus", KeyEvent.KEYCODE_NUMPAD_SUBTRACT);
        key(75, "Numpad 4", KeyEvent.KEYCODE_NUMPAD_4);
        key(76, "Numpad 5", KeyEvent.KEYCODE_NUMPAD_5);
        key(77, "Numpad 6", KeyEvent.KEYCODE_NUMPAD_6);
        key(78, "Numpad Plus", KeyEvent.KEYCODE_NUMPAD_ADD);
        key(79, "Numpad 1", KeyEvent.KEYCODE_NUMPAD_1);
        key(80, "Numpad 2", KeyEvent.KEYCODE_NUMPAD_2);
        key(81, "Numpad 3", KeyEvent.KEYCODE_NUMPAD_3);
        key(82, "Numpad 0", KeyEvent.KEYCODE_NUMPAD_0);
        key(83, "Numpad Decimal", KeyEvent.KEYCODE_NUMPAD_DOT);
        key(86, "Less Than (ISO key)", 0);
        key(F11, "F11", KeyEvent.KEYCODE_F11);
        key(F12, "F12", KeyEvent.KEYCODE_F12);
        key(96, "Numpad Enter", KeyEvent.KEYCODE_NUMPAD_ENTER);
        key(RIGHTCTRL, "Right Control", KeyEvent.KEYCODE_CTRL_RIGHT);
        key(98, "Numpad Divide", KeyEvent.KEYCODE_NUMPAD_DIVIDE);
        key(99, "Print Screen", KeyEvent.KEYCODE_SYSRQ);
        key(RIGHTALT, "Right Alt", KeyEvent.KEYCODE_ALT_RIGHT);
        key(102, "Home", KeyEvent.KEYCODE_MOVE_HOME);
        key(103, "Up Arrow", KeyEvent.KEYCODE_DPAD_UP);
        key(104, "Page Up", KeyEvent.KEYCODE_PAGE_UP);
        key(105, "Left Arrow", KeyEvent.KEYCODE_DPAD_LEFT);
        key(106, "Right Arrow", KeyEvent.KEYCODE_DPAD_RIGHT);
        key(107, "End", KeyEvent.KEYCODE_MOVE_END);
        key(108, "Down Arrow", KeyEvent.KEYCODE_DPAD_DOWN);
        key(109, "Page Down", KeyEvent.KEYCODE_PAGE_DOWN);
        key(INSERT, "Insert", KeyEvent.KEYCODE_INSERT);
        key(111, "Delete", KeyEvent.KEYCODE_FORWARD_DEL);
        key(113, "Mute", KeyEvent.KEYCODE_VOLUME_MUTE);
        key(117, "Numpad Equals", KeyEvent.KEYCODE_NUMPAD_EQUALS);
        key(119, "Pause", KeyEvent.KEYCODE_BREAK);
        key(121, "Numpad Comma", KeyEvent.KEYCODE_NUMPAD_COMMA);
        key(LEFTMETA, "Left Super", KeyEvent.KEYCODE_META_LEFT);
        key(RIGHTMETA, "Right Super", KeyEvent.KEYCODE_META_RIGHT);
        key(COMPOSE, "Menu", KeyEvent.KEYCODE_MENU);
        key(BACK, "Back", KeyEvent.KEYCODE_BACK);
        key(HOMEPAGE, "Home Button", KeyEvent.KEYCODE_HOME);
        key(SEND, "Call", KeyEvent.KEYCODE_CALL);
        key(APPSELECT, "App Switch", KeyEvent.KEYCODE_APP_SWITCH);
        key(114, "Volume Down", KeyEvent.KEYCODE_VOLUME_DOWN);
        key(115, "Volume Up", KeyEvent.KEYCODE_VOLUME_UP);
        key(163, "Next Track", KeyEvent.KEYCODE_MEDIA_NEXT);
        key(164, "Play/Pause", KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE);
        key(165, "Previous Track", KeyEvent.KEYCODE_MEDIA_PREVIOUS);
        for (int i = 0; i < 12; i++) key(183 + i, "F" + (13 + i), 0);
    }

    private KeyCodes() {
    }

    /** The evdev code of a hardware key event: its scan code, else the Android key code's usual key. */
    static int evdev(KeyEvent event) {
        int scan = event.getScanCode();
        if (scan > 0 && scan < 768) return scan;
        return FROM_ANDROID.get(event.getKeyCode(), 0);
    }

    static String name(int evdev) {
        if (evdev == 0) return "Disabled";
        String n = NAMES.get(evdev);
        return n != null ? n : "Key " + evdev;
    }

    /** Remap targets offered first: the LINDA/NVDA modifier candidates and common modifiers. */
    static final int[] COMMON_TARGETS = {INSERT, CAPSLOCK, LEFTMETA, RIGHTMETA, RIGHTCTRL, LEFTCTRL, LEFTALT,
            RIGHTALT, ESC, COMPOSE, 0};

    static int[] allCodes() {
        int[] out = new int[NAMES.size()];
        for (int i = 0; i < out.length; i++) out[i] = NAMES.keyAt(i);
        return out;
    }
}
