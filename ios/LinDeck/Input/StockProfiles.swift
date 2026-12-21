import Foundation

/// The profiles LinDeck ships, as StockProfiles.java on Android (same IDs, keys and actions). Their
/// IDs are fixed so that profiles added in later versions can be added to an existing configuration
/// without duplicating the ones already there.
///
/// Bindings on Android's phone keys (Back, App Switch, Call) are kept so that the configuration
/// matches Android's and survives export and import; iOS keyboards don't send these keys.
enum StockProfiles {
    // Letter keys (evdev).
    static let Q = 16, W = 17, E = 18, R = 19, T = 20, Y = 21, U = 22, I = 23, O = 24, P = 25,
               A = 30, S = 31, D = 32, F = 33, G = 34, H = 35, J = 36, K = 37, L = 38,
               Z = 44, X = 45, C = 46, V = 47, B = 48, N = 49, M = 50
    static let ZERO = 11, F1 = 59, F7 = 65, PAGEUP = 104, PAGEDOWN = 109, END = 107, KP2 = 80, KP5 = 76,
               KP_DOT = 83, KP_ENTER = 96

    private static let INS = KeyCodes.INSERT, CTRL = KeyCodes.LEFTCTRL, ALT = KeyCodes.LEFTALT,
                       SHIFT = KeyCodes.LEFTSHIFT, TAB = KeyCodes.TAB, ENTER = KeyCodes.ENTER,
                       SPACE = KeyCodes.SPACE, ESC = KeyCodes.ESC

    /// Every stock profile, in the order they are listed and cycled through.
    static func all() -> [KeyProfile] {
        [keyboardPhone(), fullKeyboard(), fenrir(), navigationGestures(), webGestures(), reviewGestures()]
    }

    /// Global bindings: keyboard capture, profile switching and direct mode.
    static func globalBindings() -> [KeyBinding] {
        var out = captureShortcut()
        // Android: hold Back to switch capture, hold App Switch for the next keyboard profile.
        out.append(KeyBinding(key: KeyCodes.BACK, kind: .hold, action: .of(.capture)))
        out.append(KeyBinding(key: KeyCodes.APPSELECT, kind: .hold, action: .of(.nextProfile)))
        // Full keyboards.
        out.append(KeyBinding(key: PAGEDOWN, kind: .press, with: [KeyCodes.LEFTMETA], action: .of(.nextProfile)))
        out.append(KeyBinding(key: PAGEUP, kind: .press, with: [KeyCodes.LEFTMETA], action: .of(.previousProfile)))
        out.append(KeyBinding(key: KeyCodes.HOME, kind: .press, with: [KeyCodes.LEFTMETA], action: .of(.directMode)))
        return out
    }

    /// The default keyboard capture shortcut: Meta+Grave (Command+Grave), with either Meta key.
    static func captureShortcut() -> [KeyBinding] {
        [KeyBinding(key: KeyCodes.GRAVE, kind: .press, with: [KeyCodes.LEFTMETA], action: .of(.capture)),
         KeyBinding(key: KeyCodes.GRAVE, kind: .press, with: [KeyCodes.RIGHTMETA], action: .of(.capture))]
    }

    private static func tap(_ keys: Int...) -> KeyAction { KeyAction(type: .keys, keys: keys, hold: .tap) }
    private static func held(_ keys: Int...) -> KeyAction { KeyAction(type: .keys, keys: keys, hold: .whileHeld) }

    private static func press(_ p: KeyProfile, _ key: Int, _ a: KeyAction) {
        p.put(KeyBinding(key: key, kind: .press, action: a))
    }

    private static func hold(_ p: KeyProfile, _ key: Int, _ a: KeyAction) {
        p.put(KeyBinding(key: key, kind: .hold, action: a))
    }

    private static func withSpace(_ p: KeyProfile, _ key: Int, _ a: KeyAction) {
        p.put(KeyBinding(key: key, kind: .press, with: [SPACE], action: a))
    }

    static let keyboardPhoneID = "stock-keyboard-phone"

    /// Phone keyboards such as the Q25's, for typing, moving and shortcuts without changing profile.
    /// Typing keys type at once; the keys typing doesn't use add what a full keyboard has. Sym (Right
    /// Alt) is Insert and Right Shift is Ctrl, as modifier keys; Right Shift pressed twice is Alt.
    /// Call is Tab, Back is Escape and App Switch is Menu. Left Alt types the keys' symbols, and is
    /// Alt with keys without one. Space held with a key gives the other keys: arrows, Home, End,
    /// Page Up, Page Down, Delete and F1 to F12.
    static func keyboardPhone() -> KeyProfile {
        let p = KeyProfile(id: keyboardPhoneID, name: "Keyboard Phone", kind: .keyboard)
        p.altLayer = true
        p.holdLetter = .capital
        press(p, KeyCodes.RIGHTALT, .latch(INS))
        press(p, KeyCodes.RIGHTSHIFT, .latch(CTRL))
        p.put(KeyBinding(key: KeyCodes.RIGHTSHIFT, kind: .double, action: .latch(ALT)))
        press(p, KeyCodes.SEND, held(TAB))
        press(p, KeyCodes.BACK, tap(ESC))
        press(p, KeyCodes.APPSELECT, tap(KeyCodes.COMPOSE))
        withSpace(p, I, held(KeyCodes.UP))
        withSpace(p, K, held(KeyCodes.DOWN))
        withSpace(p, J, held(KeyCodes.LEFT))
        withSpace(p, L, held(KeyCodes.RIGHT))
        withSpace(p, U, held(KeyCodes.HOME))
        withSpace(p, O, held(END))
        withSpace(p, Y, held(PAGEUP))
        withSpace(p, H, held(PAGEDOWN))
        withSpace(p, KeyCodes.BACKSPACE, held(KeyCodes.DELETE))
        // F1 to F10 on the keys with the digits 1 to 9 as their Alt symbols, and 0.
        let digits = [W, E, R, S, D, F, Z, X, C, ZERO]
        for (i, k) in digits.enumerated() { withSpace(p, k, tap(F1 + i)) }
        addF11F12(p)
        return p
    }

    /// F11 and F12 with Space held, on T and G, to the right of the digits' first two rows.
    static func addF11F12(_ p: KeyProfile) {
        withSpace(p, T, tap(KeyCodes.F11))
        withSpace(p, G, tap(KeyCodes.F12))
    }

    /// The phone keyboard profile before Keyboard Phone, to replace when unchanged (imported
    /// configurations from older Android versions).
    static func compact() -> KeyProfile {
        let p = KeyProfile(id: "p1", name: "Compact Keyboard", kind: .keyboard)
        p.altLayer = true
        p.holdLetter = .capital
        press(p, KeyCodes.RIGHTALT, .latch(INS))
        hold(p, KeyCodes.RIGHTALT, held(INS))
        press(p, KeyCodes.RIGHTSHIFT, .latch(CTRL))
        hold(p, KeyCodes.RIGHTSHIFT, held(CTRL))
        p.put(KeyBinding(key: KeyCodes.RIGHTSHIFT, kind: .double, action: .latch(ALT)))
        hold(p, SPACE, tap(TAB))
        hold(p, ENTER, tap(ESC))
        p.put(KeyBinding(key: KeyCodes.BACKSPACE, kind: .double, action: .of(.typeTextDialog)))
        return p
    }

    /// Console mode (Fenrir's desktop layout) on letter keys, for keyboards without a keypad: the
    /// review keys on Y U I, H J K, B N M as on the keypad, and Fenrir key (Insert) combinations.
    static func fenrir() -> KeyProfile {
        let p = KeyProfile(id: "stock-speakup", name: "Fenrir (console)", kind: .keyboard)
        press(p, Y, tap(KeyCodes.KP7))       // Previous line
        press(p, U, tap(KeyCodes.KP8))       // Current line
        press(p, I, tap(KeyCodes.KP9))       // Next line
        press(p, H, tap(KeyCodes.KP4))       // Previous word
        press(p, J, tap(KP5))                // Current word
        press(p, K, tap(KeyCodes.KP6))       // Next word
        press(p, B, tap(KeyCodes.KP1))       // Previous character
        press(p, N, tap(KP2))                // Current character
        press(p, M, tap(KeyCodes.KP3))       // Next character
        press(p, O, tap(INS, KP5))           // Read screen
        press(p, P, tap(KP_DOT))             // Position
        press(p, T, tap(INS, KeyCodes.KP7))  // Top
        press(p, G, tap(INS, KeyCodes.KP9))  // Bottom
        press(p, R, tap(INS, KeyCodes.KP8))  // Screen before cursor
        press(p, F, tap(INS, KP2))           // Screen after cursor
        press(p, A, tap(INS, KP_DOT))        // Follow cursor
        press(p, L, tap(KP_ENTER))           // Temporary speech silence
        press(p, Q, tap(INS, F1))            // Tutorial
        press(p, SPACE, tap(CTRL))           // Stop speech
        return p
    }

    /// The console profile before Fenrir 2026 (Speakup layout), to replace when unchanged.
    static func speakup() -> KeyProfile {
        let p = KeyProfile(id: "stock-speakup", name: "Speakup (console)", kind: .keyboard)
        press(p, Y, tap(KeyCodes.KP7))
        press(p, U, tap(KeyCodes.KP8))
        press(p, I, tap(KeyCodes.KP9))
        press(p, H, tap(KeyCodes.KP4))
        press(p, J, tap(KP5))
        press(p, K, tap(KeyCodes.KP6))
        press(p, B, tap(KeyCodes.KP1))
        press(p, N, tap(KP2))
        press(p, M, tap(KeyCodes.KP3))
        press(p, O, tap(KeyCodes.KP_PLUS))
        press(p, P, tap(KP_DOT))
        press(p, T, tap(INS, KeyCodes.KP3))
        press(p, G, tap(INS, KeyCodes.KP9))
        press(p, R, tap(INS, KeyCodes.KP8))
        press(p, F, tap(INS, KeyCodes.KP_PLUS))
        press(p, L, tap(KP_ENTER))
        press(p, Q, tap(INS, H))
        press(p, SPACE, tap(CTRL))
        return p
    }

    static func fullKeyboard() -> KeyProfile {
        KeyProfile(id: "p2", name: "Full Keyboard", kind: .keyboard)
    }

    /// Every gesture profile starts with these, so the profile can be left.
    static func addProfileGestures(_ p: KeyProfile) {
        p.put(KeyBinding(gesture: "three-finger-swipe-right", action: .of(.nextProfile)))
        p.put(KeyBinding(gesture: "three-finger-swipe-left", action: .of(.previousProfile)))
        p.put(KeyBinding(gesture: "three-finger-swipe-up", action: .of(.typeTextDialog)))
        p.put(KeyBinding(gesture: "three-finger-swipe-down", action: .of(.gesturePad)))
        p.put(KeyBinding(gesture: "three-finger-tap", action: .of(.speakProfile)))
    }

    private static func g(_ p: KeyProfile, _ gesture: String, _ a: KeyAction) {
        p.put(KeyBinding(gesture: gesture, action: a))
    }

    // Gesture profiles, for the Gesture Pad (GesturePadView).

    static func navigationGestures() -> KeyProfile {
        let p = KeyProfile(id: "p3", name: "Navigation", kind: .gesture)
        addProfileGestures(p)
        g(p, "swipe-right", tap(TAB))
        g(p, "swipe-left", tap(SHIFT, TAB))
        g(p, "swipe-down", tap(KeyCodes.DOWN))
        g(p, "swipe-up", tap(KeyCodes.UP))
        g(p, "double-tap", tap(ENTER))
        g(p, "triple-tap", tap(SPACE))
        g(p, "two-finger-tap", tap(CTRL))
        g(p, "two-finger-double-tap", tap(INS, KeyCodes.DOWN))
        g(p, "two-finger-swipe-right", tap(KeyCodes.RIGHT))
        g(p, "two-finger-swipe-left", tap(KeyCodes.LEFT))
        g(p, "two-finger-swipe-up", tap(ESC))
        g(p, "two-finger-swipe-down", tap(ALT))
        g(p, "swipe-up-down", tap(INS, SPACE))
        g(p, "swipe-down-up", tap(ALT, TAB))
        return p
    }

    /// Browse mode letters (Shift with them moves back), Tab, Shift+Tab, Enter and Space.
    static func webGestures() -> KeyProfile {
        let p = KeyProfile(id: "stock-web", name: "Web", kind: .gesture)
        addProfileGestures(p)
        pair(p, "swipe-down", "swipe-up", H)                            // Headings
        pair(p, "swipe-right", "swipe-left", K)                         // Links
        pair(p, "two-finger-swipe-down", "two-finger-swipe-up", F)      // Form fields
        pair(p, "four-finger-swipe-down", "four-finger-swipe-up", D)    // Landmarks
        pair(p, "four-finger-swipe-right", "four-finger-swipe-left", T) // Tables
        pair(p, "swipe-up-down", "swipe-down-up", L)                    // Lists
        pair(p, "swipe-right-left", "swipe-left-right", B)              // Buttons
        pair(p, "swipe-down-right", "swipe-down-left", E)               // Edit fields
        pair(p, "swipe-up-right", "swipe-up-left", G)                   // Graphics
        pair(p, "swipe-right-down", "swipe-left-down", I)               // List items
        pair(p, "swipe-right-up", "swipe-left-up", C)                   // Combo boxes
        g(p, "two-finger-swipe-right", tap(TAB))
        g(p, "two-finger-swipe-left", tap(SHIFT, TAB))
        g(p, "double-tap", tap(ENTER))
        g(p, "triple-tap", tap(SPACE))
        g(p, "two-finger-tap", tap(CTRL))                 // Stop speech
        g(p, "two-finger-double-tap", tap(INS, KeyCodes.DOWN)) // Say all
        g(p, "two-finger-triple-tap", tap(ESC))
        g(p, "hold", tap(INS, SPACE))                     // Browse mode or focus mode
        g(p, "double-tap-hold", tap(INS, F7))             // Elements list
        return p
    }

    private static func pair(_ p: KeyProfile, _ next: String, _ previous: String, _ letter: Int) {
        g(p, next, tap(letter))
        g(p, previous, tap(SHIFT, letter))
    }

    static func reviewGestures() -> KeyProfile {
        let p = KeyProfile(id: "p4", name: "Review Cursor", kind: .gesture)
        addProfileGestures(p)
        g(p, "swipe-up", tap(KeyCodes.KP7))
        g(p, "swipe-down", tap(KeyCodes.KP9))
        g(p, "swipe-left", tap(KeyCodes.KP4))
        g(p, "swipe-right", tap(KeyCodes.KP6))
        g(p, "two-finger-swipe-left", tap(KeyCodes.KP1))
        g(p, "two-finger-swipe-right", tap(KeyCodes.KP3))
        g(p, "double-tap", tap(KeyCodes.KP8))
        g(p, "two-finger-tap", tap(CTRL))
        g(p, "triple-tap", tap(KeyCodes.KP_PLUS))
        return p
    }
}
