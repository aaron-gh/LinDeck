package io.github.aaron_gh.lindeck;

import java.util.ArrayList;
import java.util.List;

/**
 * The profiles LinDeck ships. Their IDs are fixed so that profiles added in later versions can be
 * added to an existing configuration without duplicating the ones already there.
 */
final class StockProfiles {
    // Letter keys (evdev).
    static final int Q = 16, W = 17, E = 18, R = 19, T = 20, Y = 21, U = 22, I = 23, O = 24, P = 25,
            A = 30, S = 31, D = 32, F = 33, G = 34, H = 35, J = 36, K = 37, L = 38,
            Z = 44, X = 45, C = 46, V = 47, B = 48, N = 49, M = 50;
    static final int ZERO = 11, F1 = 59, F7 = 65, PAGEUP = 104, PAGEDOWN = 109, END = 107, KP2 = 80, KP5 = 76,
            KP_DOT = 83, KP_ENTER = 96;

    private static final int INS = KeyCodes.INSERT, CTRL = KeyCodes.LEFTCTRL, ALT = KeyCodes.LEFTALT,
            SHIFT = KeyCodes.LEFTSHIFT, TAB = KeyCodes.TAB, ENTER = KeyCodes.ENTER, SPACE = KeyCodes.SPACE,
            ESC = KeyCodes.ESC;

    private StockProfiles() {
    }

    /** Every stock profile, in the order they are listed and cycled through. */
    static List<Profile> all() {
        List<Profile> out = new ArrayList<>();
        out.add(keyboardPhone());
        out.add(fullKeyboard());
        out.add(fenrir());
        out.add(navigationGestures());
        out.add(webGestures());
        out.add(reviewGestures());
        return out;
    }

    /** Global bindings: keyboard capture, profile switching and direct mode. */
    static List<Binding> globalBindings() {
        List<Binding> out = new ArrayList<>();
        out.addAll(captureShortcut());
        out.add(new Binding(KeyCodes.BACK, Binding.Kind.HOLD, null, Action.of(Action.Type.CAPTURE)));
        // Phone keyboards: hold App Switch for the next keyboard profile.
        out.add(new Binding(KeyCodes.APPSELECT, Binding.Kind.HOLD, null, Action.of(Action.Type.NEXT_PROFILE)));
        // Full keyboards.
        out.add(new Binding(PAGEDOWN, Binding.Kind.PRESS, new int[]{KeyCodes.LEFTMETA}, Action.of(Action.Type.NEXT_PROFILE)));
        out.add(new Binding(PAGEUP, Binding.Kind.PRESS, new int[]{KeyCodes.LEFTMETA}, Action.of(Action.Type.PREVIOUS_PROFILE)));
        out.add(new Binding(KeyCodes.HOME, Binding.Kind.PRESS, new int[]{KeyCodes.LEFTMETA}, Action.of(Action.Type.DIRECT_MODE)));
        return out;
    }

    /** The default keyboard capture shortcut: Meta+Grave, with either Meta key. */
    static List<Binding> captureShortcut() {
        List<Binding> out = new ArrayList<>();
        out.add(new Binding(KeyCodes.GRAVE, Binding.Kind.PRESS, new int[]{KeyCodes.LEFTMETA}, Action.of(Action.Type.CAPTURE)));
        out.add(new Binding(KeyCodes.GRAVE, Binding.Kind.PRESS, new int[]{KeyCodes.RIGHTMETA}, Action.of(Action.Type.CAPTURE)));
        return out;
    }

    private static Action tap(int... keys) {
        return Action.keys(Action.Hold.TAP, keys);
    }

    private static Action held(int... keys) {
        return Action.keys(Action.Hold.WHILE_HELD, keys);
    }

    private static void press(Profile p, int key, Action a) {
        p.put(new Binding(key, Binding.Kind.PRESS, null, a));
    }

    private static void hold(Profile p, int key, Action a) {
        p.put(new Binding(key, Binding.Kind.HOLD, null, a));
    }

    private static void withSpace(Profile p, int key, Action a) {
        p.put(new Binding(key, Binding.Kind.PRESS, new int[]{SPACE}, a));
    }

    static final String KEYBOARD_PHONE = "stock-keyboard-phone";

    /**
     * Phone keyboards such as the Q25's, for typing, moving and shortcuts without changing profile.
     * Typing keys type at once; the keys typing doesn't use add what a full keyboard has. Sym (Right
     * Alt) is Insert and Right Shift is Ctrl, as modifier keys; Right Shift pressed twice is Alt.
     * Call is Tab, Back is Escape and App Switch is Menu. Left Alt types the keys' symbols, and is
     * Alt with keys without one. Space held with a key gives the other keys: arrows, Home, End,
     * Page Up, Page Down, Delete and F1 to F12.
     */
    static Profile keyboardPhone() {
        Profile p = new Profile(KEYBOARD_PHONE, "Keyboard Phone", Profile.Kind.KEYBOARD);
        p.altLayer = true;
        p.holdLetter = Profile.HoldLetter.CAPITAL;
        press(p, KeyCodes.RIGHTALT, Action.latch(INS));
        press(p, KeyCodes.RIGHTSHIFT, Action.latch(CTRL));
        p.put(new Binding(KeyCodes.RIGHTSHIFT, Binding.Kind.DOUBLE, null, Action.latch(ALT)));
        press(p, KeyCodes.SEND, held(TAB));
        press(p, KeyCodes.BACK, tap(ESC));
        press(p, KeyCodes.APPSELECT, tap(KeyCodes.COMPOSE));
        withSpace(p, I, held(KeyCodes.UP));
        withSpace(p, K, held(KeyCodes.DOWN));
        withSpace(p, J, held(KeyCodes.LEFT));
        withSpace(p, L, held(KeyCodes.RIGHT));
        withSpace(p, U, held(KeyCodes.HOME));
        withSpace(p, O, held(END));
        withSpace(p, Y, held(PAGEUP));
        withSpace(p, H, held(PAGEDOWN));
        withSpace(p, KeyCodes.BACKSPACE, held(KeyCodes.DELETE));
        // F1 to F10 on the keys with the digits 1 to 9 as their Alt symbols, and 0.
        int[] digits = {W, E, R, S, D, F, Z, X, C, ZERO};
        for (int i = 0; i < digits.length; i++) withSpace(p, digits[i], tap(F1 + i));
        addF11F12(p);
        return p;
    }

    /** F11 and F12 with Space held, on T and G, to the right of the digits' first two rows. */
    static void addF11F12(Profile p) {
        withSpace(p, T, tap(KeyCodes.F11));
        withSpace(p, G, tap(KeyCodes.F12));
    }

    /** The phone keyboard profile before Keyboard Phone, to replace when unchanged. */
    static Profile compact() {
        Profile p = new Profile("p1", "Compact Keyboard", Profile.Kind.KEYBOARD);
        p.altLayer = true;
        p.holdLetter = Profile.HoldLetter.CAPITAL;
        press(p, KeyCodes.RIGHTALT, Action.latch(INS));
        hold(p, KeyCodes.RIGHTALT, held(INS));
        press(p, KeyCodes.RIGHTSHIFT, Action.latch(CTRL));
        hold(p, KeyCodes.RIGHTSHIFT, held(CTRL));
        p.put(new Binding(KeyCodes.RIGHTSHIFT, Binding.Kind.DOUBLE, null, Action.latch(ALT)));
        hold(p, SPACE, tap(TAB));
        hold(p, ENTER, tap(ESC));
        p.put(new Binding(KeyCodes.BACKSPACE, Binding.Kind.DOUBLE, null, Action.of(Action.Type.TYPE_TEXT_DIALOG)));
        return p;
    }

    /**
     * Console mode (Fenrir's desktop layout) on letter keys, for keyboards without a keypad: the
     * review keys on Y U I, H J K, B N M as on the keypad, and Fenrir key (Insert) combinations.
     */
    static Profile fenrir() {
        Profile p = new Profile("stock-speakup", "Fenrir (console)", Profile.Kind.KEYBOARD);
        press(p, Y, tap(KeyCodes.KP7));               // Previous line
        press(p, U, tap(KeyCodes.KP8));               // Current line
        press(p, I, tap(KeyCodes.KP9));               // Next line
        press(p, H, tap(KeyCodes.KP4));               // Previous word
        press(p, J, tap(KP5));                        // Current word
        press(p, K, tap(KeyCodes.KP6));               // Next word
        press(p, B, tap(KeyCodes.KP1));               // Previous character
        press(p, N, tap(KP2));                        // Current character
        press(p, M, tap(KeyCodes.KP3));               // Next character
        press(p, O, tap(INS, KP5));                   // Read screen
        press(p, P, tap(KP_DOT));                     // Position
        press(p, T, tap(INS, KeyCodes.KP7));          // Top
        press(p, G, tap(INS, KeyCodes.KP9));          // Bottom
        press(p, R, tap(INS, KeyCodes.KP8));          // Screen before cursor
        press(p, F, tap(INS, KP2));                   // Screen after cursor
        press(p, A, tap(INS, KP_DOT));                // Follow cursor
        press(p, L, tap(KP_ENTER));                   // Temporary speech silence
        press(p, Q, tap(INS, F1));                    // Tutorial
        press(p, SPACE, tap(CTRL));                   // Stop speech
        return p;
    }

    /** The console profile before Fenrir 2026 (Speakup layout), to replace when unchanged. */
    static Profile speakup() {
        Profile p = new Profile("stock-speakup", "Speakup (console)", Profile.Kind.KEYBOARD);
        press(p, Y, tap(KeyCodes.KP7));
        press(p, U, tap(KeyCodes.KP8));
        press(p, I, tap(KeyCodes.KP9));
        press(p, H, tap(KeyCodes.KP4));
        press(p, J, tap(KP5));
        press(p, K, tap(KeyCodes.KP6));
        press(p, B, tap(KeyCodes.KP1));
        press(p, N, tap(KP2));
        press(p, M, tap(KeyCodes.KP3));
        press(p, O, tap(KeyCodes.KP_PLUS));
        press(p, P, tap(KP_DOT));
        press(p, T, tap(INS, KeyCodes.KP3));
        press(p, G, tap(INS, KeyCodes.KP9));
        press(p, R, tap(INS, KeyCodes.KP8));
        press(p, F, tap(INS, KeyCodes.KP_PLUS));
        press(p, L, tap(KP_ENTER));
        press(p, Q, tap(INS, H));
        press(p, SPACE, tap(CTRL));
        return p;
    }

    static Profile fullKeyboard() {
        return new Profile("p2", "Full Keyboard", Profile.Kind.KEYBOARD);
    }

    /** Every gesture profile starts with these, so the profile can be left. */
    static void addProfileGestures(Profile p) {
        p.put(new Binding("three-finger-swipe-right", Action.of(Action.Type.NEXT_PROFILE)));
        p.put(new Binding("three-finger-swipe-left", Action.of(Action.Type.PREVIOUS_PROFILE)));
        p.put(new Binding("three-finger-swipe-up", Action.of(Action.Type.TYPE_TEXT_DIALOG)));
        p.put(new Binding("three-finger-swipe-down", Action.of(Action.Type.GESTURE_PAD)));
        p.put(new Binding("three-finger-tap", Action.of(Action.Type.SPEAK_PROFILE)));
    }

    private static void g(Profile p, String gesture, Action a) {
        p.put(new Binding(gesture, a));
    }

    static Profile navigationGestures() {
        Profile p = new Profile("p3", "Navigation", Profile.Kind.GESTURE);
        addProfileGestures(p);
        g(p, "swipe-right", tap(TAB));
        g(p, "swipe-left", tap(SHIFT, TAB));
        g(p, "swipe-down", tap(KeyCodes.DOWN));
        g(p, "swipe-up", tap(KeyCodes.UP));
        g(p, "double-tap", tap(ENTER));
        g(p, "triple-tap", tap(SPACE));
        g(p, "two-finger-tap", tap(CTRL));
        g(p, "two-finger-double-tap", tap(INS, KeyCodes.DOWN));
        g(p, "two-finger-swipe-right", tap(KeyCodes.RIGHT));
        g(p, "two-finger-swipe-left", tap(KeyCodes.LEFT));
        g(p, "two-finger-swipe-up", tap(ESC));
        g(p, "two-finger-swipe-down", tap(ALT));
        g(p, "swipe-up-down", tap(INS, SPACE));
        g(p, "swipe-down-up", tap(ALT, TAB));
        return p;
    }

    /** Browse mode letters (Shift with them moves back), Tab, Shift+Tab, Enter and Space. */
    static Profile webGestures() {
        Profile p = new Profile("stock-web", "Web", Profile.Kind.GESTURE);
        addProfileGestures(p);
        pair(p, "swipe-down", "swipe-up", H);                          // Headings
        pair(p, "swipe-right", "swipe-left", K);                       // Links
        pair(p, "two-finger-swipe-down", "two-finger-swipe-up", F);    // Form fields
        pair(p, "four-finger-swipe-down", "four-finger-swipe-up", D);  // Landmarks
        pair(p, "four-finger-swipe-right", "four-finger-swipe-left", T); // Tables
        pair(p, "swipe-up-down", "swipe-down-up", L);                  // Lists
        pair(p, "swipe-right-left", "swipe-left-right", B);            // Buttons
        pair(p, "swipe-down-right", "swipe-down-left", E);             // Edit fields
        pair(p, "swipe-up-right", "swipe-up-left", G);                 // Graphics
        pair(p, "swipe-right-down", "swipe-left-down", I);             // List items
        pair(p, "swipe-right-up", "swipe-left-up", C);                 // Combo boxes
        g(p, "two-finger-swipe-right", tap(TAB));
        g(p, "two-finger-swipe-left", tap(SHIFT, TAB));
        g(p, "double-tap", tap(ENTER));
        g(p, "triple-tap", tap(SPACE));
        g(p, "two-finger-tap", tap(CTRL));                // Stop speech
        g(p, "two-finger-double-tap", tap(INS, KeyCodes.DOWN)); // Say all
        g(p, "two-finger-triple-tap", tap(ESC));
        g(p, "hold", tap(INS, SPACE));                    // Browse mode or focus mode
        g(p, "double-tap-hold", tap(INS, F7));            // Elements list
        return p;
    }

    private static void pair(Profile p, String next, String previous, int letter) {
        g(p, next, tap(letter));
        g(p, previous, tap(SHIFT, letter));
    }

    static Profile reviewGestures() {
        Profile p = new Profile("p4", "Review Cursor", Profile.Kind.GESTURE);
        addProfileGestures(p);
        g(p, "swipe-up", tap(KeyCodes.KP7));
        g(p, "swipe-down", tap(KeyCodes.KP9));
        g(p, "swipe-left", tap(KeyCodes.KP4));
        g(p, "swipe-right", tap(KeyCodes.KP6));
        g(p, "two-finger-swipe-left", tap(KeyCodes.KP1));
        g(p, "two-finger-swipe-right", tap(KeyCodes.KP3));
        g(p, "double-tap", tap(KeyCodes.KP8));
        g(p, "two-finger-tap", tap(CTRL));
        g(p, "triple-tap", tap(KeyCodes.KP_PLUS));
        return p;
    }
}
