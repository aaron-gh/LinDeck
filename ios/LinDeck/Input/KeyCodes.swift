import Foundation

/// Linux evdev key codes (input-event-codes.h) and their names, as KeyCodes.java on Android. The key
/// engine, the profiles and their JSON use these codes; iOS HID usages are converted at the edge
/// (HIDKeys.evdev).
enum KeyCodes {
    static let ESC = 1, GRAVE = 41, BACKSPACE = 14, TAB = 15, ENTER = 28, LEFTCTRL = 29, LEFTSHIFT = 42,
               RIGHTSHIFT = 54, LEFTALT = 56, SPACE = 57, CAPSLOCK = 58, NUMLOCK = 69, SCROLLLOCK = 70,
               KP7 = 71, KP8 = 72, KP9 = 73, KP4 = 75, KP6 = 77, KP_PLUS = 78, KP1 = 79, KP3 = 81,
               F11 = 87, F12 = 88, RIGHTCTRL = 97, RIGHTALT = 100, HOME = 102, UP = 103, LEFT = 105,
               RIGHT = 106, DOWN = 108, INSERT = 110, DELETE = 111, LEFTMETA = 125,
               RIGHTMETA = 126, COMPOSE = 127, BACK = 158, HOMEPAGE = 172, SEND = 231, APPSELECT = 580,
               POWER = 116, MUTE = 113, VOLUMEDOWN = 114, VOLUMEUP = 115

    /// Modifier keys: held with other keys rather than typing.
    static func isModifier(_ code: Int) -> Bool {
        code == LEFTCTRL || code == RIGHTCTRL || code == LEFTSHIFT || code == RIGHTSHIFT || code == LEFTALT
            || code == RIGHTALT || code == LEFTMETA || code == RIGHTMETA || code == INSERT || code == CAPSLOCK
    }

    /// Android keys whose short press Android LinDeck carries out itself (Back, Home, App Switch,
    /// Call). Kept so the engine's rules match Android; on iOS their replay does nothing.
    static func isReplayable(_ code: Int) -> Bool {
        code == BACK || code == HOMEPAGE || code == APPSELECT || code == SEND
    }

    /// Letter keys A to Z.
    static func isLetter(_ code: Int) -> Bool {
        (16...25).contains(code) || (30...38).contains(code) || (44...50).contains(code)
    }

    /// Keys the operating system keeps unless a binding or a remap names them: phone and system keys
    /// (KeyCodes.isAndroidKey on Android).
    static func isSystemKey(_ code: Int) -> Bool {
        code == BACK || code == HOMEPAGE || code == SEND || code == APPSELECT || code == POWER
            || code == MUTE || code == VOLUMEDOWN || code == VOLUMEUP || code == 217 || code == 0x8b
    }

    private static let names: [Int: String] = {
        var n: [Int: String] = [:]
        n[ESC] = "Escape"
        for (i, d) in "1234567890".enumerated() { n[2 + i] = String(d) }
        n[12] = "Minus"
        n[13] = "Equals"
        n[BACKSPACE] = "Backspace"
        n[TAB] = "Tab"
        for (i, c) in "QWERTYUIOP".enumerated() { n[16 + i] = String(c) }
        for (i, c) in "ASDFGHJKL".enumerated() { n[30 + i] = String(c) }
        for (i, c) in "ZXCVBNM".enumerated() { n[44 + i] = String(c) }
        n[26] = "Left Bracket"
        n[27] = "Right Bracket"
        n[ENTER] = "Enter"
        n[LEFTCTRL] = "Left Control"
        n[39] = "Semicolon"
        n[40] = "Apostrophe"
        n[GRAVE] = "Grave"
        n[LEFTSHIFT] = "Left Shift"
        n[43] = "Backslash"
        n[51] = "Comma"
        n[52] = "Period"
        n[53] = "Slash"
        n[RIGHTSHIFT] = "Right Shift"
        n[55] = "Numpad Multiply"
        n[LEFTALT] = "Left Alt"
        n[SPACE] = "Space"
        n[CAPSLOCK] = "Caps Lock"
        for i in 0..<10 { n[59 + i] = "F\(i + 1)" }
        n[NUMLOCK] = "Num Lock"
        n[SCROLLLOCK] = "Scroll Lock"
        n[71] = "Numpad 7"
        n[72] = "Numpad 8"
        n[73] = "Numpad 9"
        n[74] = "Numpad Minus"
        n[75] = "Numpad 4"
        n[76] = "Numpad 5"
        n[77] = "Numpad 6"
        n[78] = "Numpad Plus"
        n[79] = "Numpad 1"
        n[80] = "Numpad 2"
        n[81] = "Numpad 3"
        n[82] = "Numpad 0"
        n[83] = "Numpad Decimal"
        n[86] = "Less Than (ISO key)"
        n[F11] = "F11"
        n[F12] = "F12"
        n[96] = "Numpad Enter"
        n[RIGHTCTRL] = "Right Control"
        n[98] = "Numpad Divide"
        n[99] = "Print Screen"
        n[RIGHTALT] = "Right Alt"
        n[102] = "Home"
        n[103] = "Up Arrow"
        n[104] = "Page Up"
        n[105] = "Left Arrow"
        n[106] = "Right Arrow"
        n[107] = "End"
        n[108] = "Down Arrow"
        n[109] = "Page Down"
        n[INSERT] = "Insert"
        n[111] = "Delete"
        n[113] = "Mute"
        n[117] = "Numpad Equals"
        n[119] = "Pause"
        n[121] = "Numpad Comma"
        n[LEFTMETA] = "Left Super"
        n[RIGHTMETA] = "Right Super"
        n[COMPOSE] = "Menu"
        n[BACK] = "Back"
        n[HOMEPAGE] = "Home Button"
        n[SEND] = "Call"
        n[APPSELECT] = "App Switch"
        n[114] = "Volume Down"
        n[115] = "Volume Up"
        n[163] = "Next Track"
        n[164] = "Play/Pause"
        n[165] = "Previous Track"
        for i in 0..<12 { n[183 + i] = "F\(13 + i)" }
        return n
    }()

    static func name(_ evdev: Int) -> String {
        if evdev == 0 { return "Disabled" }
        return names[evdev] ?? "Key \(evdev)"
    }

    /// Remap targets offered first: the LINDA/NVDA modifier candidates and common modifiers.
    static let commonTargets = [INSERT, CAPSLOCK, LEFTMETA, RIGHTMETA, RIGHTCTRL, LEFTCTRL, LEFTALT,
                                RIGHTALT, ESC, COMPOSE, 0]

    /// Every named key code, ascending.
    static func allCodes() -> [Int] {
        names.keys.sorted()
    }
}
