import Foundation

// Keyboard and gesture profiles, their bindings and actions, as Profile.java, Binding.java and
// Action.java on Android. The JSON is the same as Android's input.json, so profiles can be moved
// between phones. Named KeyProfile, KeyBinding and KeyAction: SwiftUI has a Binding type.

/// JSON values read leniently, as org.json's opt methods.
enum JSONValue {
    static func int(_ v: Any?, _ fallback: Int = 0) -> Int {
        if let n = v as? NSNumber { return n.intValue }
        if let s = v as? String, let n = Int(s) { return n }
        return fallback
    }

    static func string(_ v: Any?, _ fallback: String = "") -> String {
        if let s = v as? String { return s }
        if let n = v as? NSNumber { return n.stringValue }
        return fallback
    }

    static func bool(_ v: Any?, _ fallback: Bool) -> Bool {
        if let b = v as? Bool { return b }
        if let s = v as? String { return s.lowercased() == "true" ? true : s.lowercased() == "false" ? false : fallback }
        return fallback
    }

    static func ints(_ v: Any?) -> [Int] {
        guard let a = v as? [Any] else { return [] }
        return a.map { int($0) }
    }

    /// Serialized as Android writes it (indented); keys sorted so that equal objects give equal data.
    static func data(_ object: Any) -> Data {
        (try? JSONSerialization.data(withJSONObject: object,
                                     options: [.prettyPrinted, .sortedKeys, .withoutEscapingSlashes])) ?? Data()
    }
}

/// What a key or gesture binding does.
struct KeyAction: Equatable, Sendable {
    enum Kind: String, CaseIterable, Sendable {
        /// Presses the keys in order and releases them in reverse.
        case keys
        /// Types the text.
        case text
        /// A modifier key: pressed alone, the next key is sent with this modifier (a second use locks
        /// it, a third ends it); held, the modifier is down for the keys pressed meanwhile.
        case latch
        /// The next key types its character from the keyboard layout's Alt layer.
        case altLayer = "alt_layer"
        case profile
        case nextProfile = "next_profile"
        case previousProfile = "previous_profile"
        /// Switches between direct keyboard input and profiles.
        case directMode = "direct_mode"
        /// Switches keyboard capture between Linux and iOS.
        case capture
        case typeTextDialog = "type_text_dialog"
        case gesturePad = "gesture_pad"
        case speakProfile = "speak_profile"
        /// Does nothing: the key or gesture is ignored.
        case none
    }

    /// How keys actions hold their keys.
    enum Hold: String, Sendable {
        /// Down while the key or touch that triggered them is held; a tap if that has ended.
        case whileHeld = "while_held"
        /// Pressed and released at once.
        case tap
        /// Down until the binding runs again.
        case toggle
    }

    let type: Kind
    let keys: [Int]
    let hold: Hold
    let text: String
    let profileId: String

    init(type: Kind, keys: [Int] = [], hold: Hold = .whileHeld, text: String = "", profileId: String = "") {
        self.type = type
        self.keys = keys
        self.hold = hold
        self.text = text
        self.profileId = profileId
    }

    static func keys(_ hold: Hold, _ keys: Int...) -> KeyAction { KeyAction(type: .keys, keys: keys, hold: hold) }
    static func keys(_ keys: Int...) -> KeyAction { KeyAction(type: .keys, keys: keys, hold: .whileHeld) }
    static func text(_ text: String) -> KeyAction { KeyAction(type: .text, text: text) }
    static func latch(_ key: Int) -> KeyAction { KeyAction(type: .latch, keys: [key]) }
    static func profile(_ id: String) -> KeyAction { KeyAction(type: .profile, profileId: id) }
    static func of(_ type: Kind) -> KeyAction { KeyAction(type: type) }

    func toJSON() -> [String: Any] {
        var o: [String: Any] = ["type": type.rawValue]
        if !keys.isEmpty { o["keys"] = keys }
        if type == .keys { o["hold"] = hold.rawValue }
        if !text.isEmpty { o["text"] = text }
        if !profileId.isEmpty { o["profile"] = profileId }
        return o
    }

    static func fromJSON(_ o: [String: Any]) -> KeyAction {
        let type = Kind(rawValue: JSONValue.string(o["type"], "none").lowercased()) ?? .none
        let hold = Hold(rawValue: JSONValue.string(o["hold"], "while_held").lowercased()) ?? .whileHeld
        return KeyAction(type: type, keys: JSONValue.ints(o["keys"]), hold: hold,
                         text: JSONValue.string(o["text"]), profileId: JSONValue.string(o["profile"]))
    }

    /// A short description, such as "Left Control+C" or "Type "hello"". [profileName]: a profile's
    /// name from its ID.
    func describe(profileName: (String) -> String? = { _ in nil }) -> String {
        switch type {
        case .keys:
            var s = keys.map(KeyCodes.name).joined(separator: "+")
            if hold == .tap { s += " (tap)" }
            if hold == .toggle { s += " (toggle)" }
            return s
        case .text: return "Type \"\(text)\""
        case .latch: return "Modifier key \(KeyCodes.name(keys.first ?? 0))"
        case .profile: return "Profile \(profileName(profileId) ?? profileId)"
        default: return Self.label(type)
        }
    }

    static func label(_ type: Kind) -> String {
        switch type {
        case .keys: return "Send keys"
        case .text: return "Type text"
        case .latch: return "Modifier key"
        case .altLayer: return "One-shot Alt symbol"
        case .profile: return "Switch to profile"
        case .nextProfile: return "Next profile"
        case .previousProfile: return "Previous profile"
        case .directMode: return "Switch direct keyboard mode"
        case .capture: return "Switch keyboard capture"
        case .typeTextDialog: return "Type Text dialog"
        case .gesturePad: return "Open or close Gesture Pad"
        case .speakProfile: return "Speak active profile"
        case .none: return "Nothing"
        }
    }
}

/// A trigger and its action. Key triggers: a key, how it is used (press, hold, double press) and the
/// keys that must be held with it. Gesture triggers: a gesture ID (Gestures.java on Android).
struct KeyBinding: Equatable, Sendable {
    enum Kind: String, Sendable {
        case press, hold, double
    }

    /// Key binding: evdev code. 0 for gesture bindings.
    let key: Int
    let kind: Kind
    /// Keys held with it, sorted.
    let with: [Int]
    /// Gesture binding: gesture ID. Empty for key bindings.
    let gesture: String
    let action: KeyAction

    init(key: Int, kind: Kind, with: [Int] = [], action: KeyAction) {
        self.key = key
        self.kind = kind
        self.with = with.sorted()
        self.gesture = ""
        self.action = action
    }

    init(gesture: String, action: KeyAction) {
        self.key = 0
        self.kind = .press
        self.with = []
        self.gesture = gesture
        self.action = action
    }

    var isGesture: Bool { !gesture.isEmpty }

    /// Same trigger: a profile holds one binding per trigger.
    func sameTrigger(_ o: KeyBinding) -> Bool {
        if isGesture || o.isGesture { return gesture == o.gesture }
        return key == o.key && kind == o.kind && with == o.with
    }

    func withHeld(_ held: Set<Int>) -> Bool {
        with.allSatisfy { held.contains($0) }
    }

    /// Such as "Press Space+I" or "Hold A".
    func describeTrigger() -> String {
        if isGesture { return gesture }
        let keys = (with + [key]).map(KeyCodes.name).joined(separator: "+")
        switch kind {
        case .press: return "Press \(keys)"
        case .hold: return "Hold \(keys)"
        case .double: return "Double press \(keys)"
        }
    }

    func toJSON() -> [String: Any] {
        var o: [String: Any] = [:]
        if isGesture {
            o["gesture"] = gesture
        } else {
            o["key"] = key
            o["kind"] = kind.rawValue
            if !with.isEmpty { o["with"] = with }
        }
        o["action"] = action.toJSON()
        return o
    }

    static func fromJSON(_ o: [String: Any]) -> KeyBinding {
        let action = KeyAction.fromJSON(o["action"] as? [String: Any] ?? [:])
        let gesture = JSONValue.string(o["gesture"])
        if !gesture.isEmpty { return KeyBinding(gesture: gesture, action: action) }
        let kind = Kind(rawValue: JSONValue.string(o["kind"], "press").lowercased()) ?? .press
        return KeyBinding(key: JSONValue.int(o["key"]), kind: kind, with: JSONValue.ints(o["with"]), action: action)
    }
}

/// A named set of key or gesture bindings.
final class KeyProfile: Identifiable {
    enum Kind: String, Sendable {
        case keyboard, gesture
    }

    /// What holding a letter key does in a keyboard profile.
    enum HoldLetter: String, Sendable {
        case none, capital
        case altLayer = "alt_layer"
    }

    let id: String
    var name: String
    let kind: Kind
    /// Keyboard profiles: Left Alt selects the keyboard layout's Alt layer instead of reaching Linux.
    var altLayer = false
    var holdLetter = HoldLetter.none
    var bindings: [KeyBinding] = []

    init(id: String, name: String, kind: Kind) {
        self.id = id
        self.name = name
        self.kind = kind
    }

    func put(_ b: KeyBinding) {
        if let i = bindings.firstIndex(where: { $0.sameTrigger(b) }) {
            bindings[i] = b
        } else {
            bindings.append(b)
        }
    }

    func gesture(_ id: String) -> KeyBinding? {
        bindings.first { $0.gesture == id }
    }

    func toJSON() -> [String: Any] {
        var o: [String: Any] = ["id": id, "name": name, "kind": kind.rawValue]
        if altLayer { o["altLayer"] = true }
        if holdLetter != .none { o["holdLetter"] = holdLetter.rawValue }
        o["bindings"] = bindings.map { $0.toJSON() }
        return o
    }

    static func fromJSON(_ o: [String: Any]) -> KeyProfile {
        let kind: Kind = JSONValue.string(o["kind"]) == "gesture" ? .gesture : .keyboard
        let p = KeyProfile(id: JSONValue.string(o["id"]), name: JSONValue.string(o["name"]), kind: kind)
        p.altLayer = JSONValue.bool(o["altLayer"], false)
        if let h = HoldLetter(rawValue: JSONValue.string(o["holdLetter"], "none").lowercased()) { p.holdLetter = h }
        if let a = o["bindings"] as? [Any] {
            for case let b as [String: Any] in a { p.bindings.append(KeyBinding.fromJSON(b)) }
        }
        return p
    }
}
