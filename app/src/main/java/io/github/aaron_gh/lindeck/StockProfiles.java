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
    static final int ONE = 2, F1 = 59, F2 = 60, F4 = 62, F7 = 65, F9 = 67, F10 = 68,
            PAGEUP = 104, PAGEDOWN = 109, END = 107, KP_MINUS = 74, KP2 = 80, KP5 = 76, KP_DOT = 83,
            KP_ENTER = 96;

    private static final int INS = KeyCodes.INSERT, CTRL = KeyCodes.LEFTCTRL, ALT = KeyCodes.LEFTALT,
            SHIFT = KeyCodes.LEFTSHIFT, TAB = KeyCodes.TAB, ENTER = KeyCodes.ENTER, SPACE = KeyCodes.SPACE,
            ESC = KeyCodes.ESC;

    private StockProfiles() {
    }

    /** Every stock profile, in the order they are listed and cycled through. */
    static List<Profile> all() {
        List<Profile> out = new ArrayList<>();
        out.add(compact());
        out.add(navigation());
        out.add(linda());
        out.add(lindaLaptop());
        out.add(desktop());
        out.add(fenrir());
        out.add(fullKeyboard());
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
        // Phone keyboards: double press Back for the next keyboard profile.
        out.add(new Binding(KeyCodes.BACK, Binding.Kind.DOUBLE, null, Action.of(Action.Type.NEXT_PROFILE)));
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

    /** Phone keyboards such as the Q25's: typing, with the keys a full keyboard has added. */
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

    /** Letters move: arrows on I J K L, Home/End, Page Up/Down, Tab, Escape. Held keys repeat. */
    static Profile navigation() {
        Profile p = new Profile("stock-navigation", "Navigation", Profile.Kind.KEYBOARD);
        press(p, I, held(KeyCodes.UP));
        press(p, K, held(KeyCodes.DOWN));
        press(p, J, held(KeyCodes.LEFT));
        press(p, L, held(KeyCodes.RIGHT));
        press(p, U, held(KeyCodes.HOME));
        press(p, O, held(END));
        press(p, Y, held(PAGEUP));
        press(p, H, held(PAGEDOWN));
        press(p, N, held(TAB));
        press(p, B, held(SHIFT, TAB));
        press(p, M, held(ENTER));
        press(p, Q, tap(ESC));
        press(p, A, tap(ALT));
        press(p, P, tap(KeyCodes.COMPOSE));
        press(p, E, held(KeyCodes.DELETE));
        // Word and document movement.
        press(p, W, held(CTRL, KeyCodes.LEFT));
        press(p, R, held(CTRL, KeyCodes.RIGHT));
        press(p, T, tap(CTRL, KeyCodes.HOME));
        press(p, G, tap(CTRL, END));
        // Selection.
        press(p, S, held(SHIFT, KeyCodes.LEFT));
        press(p, F, held(SHIFT, KeyCodes.RIGHT));
        press(p, D, held(SHIFT, KeyCodes.DOWN));
        press(p, Z, tap(CTRL, Z));
        press(p, X, tap(CTRL, X));
        press(p, C, tap(CTRL, C));
        press(p, V, tap(CTRL, V));
        return p;
    }

    /**
     * LINDA (NVDA desktop layout) commands on single letters; Y U I, H J K and B N M are the
     * review cursor's numpad keys. Space stops speech.
     */
    static Profile linda() {
        Profile p = new Profile("stock-linda", "LINDA (desktop layout)", Profile.Kind.KEYBOARD);
        press(p, Q, tap(INS, F7));          // Elements list
        press(p, W, tap(INS, KeyCodes.KP8)); // Parent object
        press(p, E, tap(INS, END));          // Status bar
        press(p, R, tap(INS, KeyCodes.DOWN)); // Say all
        press(p, T, tap(INS, T));            // Window title
        press(p, A, tap(INS, KeyCodes.KP4)); // Previous object
        press(p, S, tap(INS, KP5));          // Current object
        press(p, D, tap(INS, KeyCodes.KP6)); // Next object
        press(p, F, tap(INS, TAB));          // Focus
        press(p, G, tap(INS, SPACE));        // Browse mode or focus mode
        press(p, Z, tap(INS, B));            // Read window
        press(p, X, tap(INS, KP2));          // First child object
        press(p, C, tap(INS, KeyCodes.UP));  // Current line
        press(p, V, tap(INS, KP_MINUS));     // Navigator to focus
        press(p, O, tap(INS, N));            // LINDA menu
        press(p, P, tap(INS, ONE));          // Input help
        press(p, L, tap(INS, KeyCodes.F12)); // Time
        press(p, Y, tap(KeyCodes.KP7));      // Review: previous line
        press(p, U, tap(KeyCodes.KP8));      // Review: current line
        press(p, I, tap(KeyCodes.KP9));      // Review: next line
        press(p, H, tap(KeyCodes.KP4));      // Review: previous word
        press(p, J, tap(KP5));               // Review: current word
        press(p, K, tap(KeyCodes.KP6));      // Review: next word
        press(p, B, tap(KeyCodes.KP1));      // Review: previous character
        press(p, N, tap(KP2));               // Review: current character
        press(p, M, tap(KeyCodes.KP3));      // Review: next character
        press(p, SPACE, tap(CTRL));          // Stop speech
        hold(p, SPACE, tap(SHIFT));          // Pause speech
        return p;
    }

    /**
     * The same keys as {@link #linda()}, with the commands of NVDA's laptop layout: no numpad, so
     * object navigation and the review cursor are on Insert with the arrows.
     */
    static Profile lindaLaptop() {
        Profile p = new Profile("stock-linda-laptop", "LINDA (laptop layout)", Profile.Kind.KEYBOARD);
        final int PERIOD = 52, BACKSPACE = KeyCodes.BACKSPACE;
        press(p, Q, tap(INS, F7));                              // Elements list
        press(p, W, tap(INS, SHIFT, KeyCodes.UP));              // Parent object
        press(p, E, tap(INS, SHIFT, END));                      // Status bar
        press(p, R, tap(INS, A));                               // Say all
        press(p, T, tap(INS, T));                               // Window title
        press(p, A, tap(INS, SHIFT, KeyCodes.LEFT));            // Previous object
        press(p, S, tap(INS, SHIFT, O));                        // Current object
        press(p, D, tap(INS, SHIFT, KeyCodes.RIGHT));           // Next object
        press(p, F, tap(INS, TAB));                             // Focus
        press(p, G, tap(INS, SPACE));                           // Browse mode or focus mode
        press(p, Z, tap(INS, B));                               // Read window
        press(p, X, tap(INS, SHIFT, KeyCodes.DOWN));            // First child object
        press(p, C, tap(INS, L));                               // Current line
        press(p, V, tap(INS, BACKSPACE));                       // Navigator to focus
        press(p, O, tap(INS, N));                               // LINDA menu
        press(p, P, tap(INS, ONE));                             // Input help
        press(p, L, tap(INS, KeyCodes.F12));                    // Time
        press(p, Y, tap(INS, KeyCodes.UP));                     // Review: previous line
        press(p, U, tap(INS, SHIFT, PERIOD));                   // Review: current line
        press(p, I, tap(INS, KeyCodes.DOWN));                   // Review: next line
        press(p, H, tap(INS, CTRL, KeyCodes.LEFT));             // Review: previous word
        press(p, J, tap(INS, CTRL, PERIOD));                    // Review: current word
        press(p, K, tap(INS, CTRL, KeyCodes.RIGHT));            // Review: next word
        press(p, B, tap(INS, KeyCodes.LEFT));                   // Review: previous character
        press(p, N, tap(INS, PERIOD));                          // Review: current character
        press(p, M, tap(INS, KeyCodes.RIGHT));                  // Review: next character
        press(p, SPACE, tap(CTRL));                             // Stop speech
        hold(p, SPACE, tap(SHIFT));                             // Pause speech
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

    /** MATE desktop shortcuts on single letters. */
    static Profile desktop() {
        Profile p = new Profile("stock-desktop", "Desktop Shortcuts", Profile.Kind.KEYBOARD);
        press(p, M, tap(ALT, F1));                      // Applications menu
        press(p, R, tap(ALT, F2));                      // Run application
        press(p, D, tap(CTRL, ALT, D));                 // Show desktop
        press(p, W, tap(ALT, TAB));                     // Next window
        press(p, Q, tap(ALT, SHIFT, TAB));              // Previous window
        press(p, C, tap(ALT, F4));                      // Close window
        press(p, P, tap(CTRL, ALT, TAB));               // Panels and desktop
        press(p, S, tap(ALT, SPACE));                   // Window menu
        press(p, X, tap(ALT, F10));                     // Maximize or restore
        press(p, N, tap(ALT, F9));                      // Minimize
        press(p, T, tap(CTRL, ALT, T));                 // Terminal
        press(p, J, tap(CTRL, ALT, KeyCodes.LEFT));     // Previous workspace
        press(p, L, tap(CTRL, ALT, KeyCodes.RIGHT));    // Next workspace
        press(p, F, tap(F10));                          // Menu bar
        press(p, K, tap(SHIFT, F10));                   // Context menu
        press(p, E, tap(ESC));
        press(p, A, tap(TAB));
        press(p, Z, tap(SHIFT, TAB));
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
