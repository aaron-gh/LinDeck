import Combine
import Foundation

/// Keyboard and gesture profiles, the global bindings, the keyboard mode and timings, as
/// InputConfig.java on Android. Stored in Application Support/input.json in Android's format, so
/// that exportData() and importData(_:) move profiles between Android and iOS. Key remaps are stored
/// separately in UserDefaults ("remaps", "source:target,..." as Android's preference). Main thread.
@MainActor
final class InputConfig: ObservableObject {
    static let globalID = "global"
    static let currentStockVersion = 8

    private(set) var profiles: [KeyProfile] = []
    private(set) var global = KeyProfile(id: InputConfig.globalID, name: "Global", kind: .keyboard)
    var activeKeyboard = ""
    var activeGesture = ""
    /// True: keys go to Linux as they are (with remaps); false: the active keyboard profile applies.
    var direct = true
    var holdMs = 400
    var doubleMs = 300
    /// Which stock profiles this configuration has: see addNewStock().
    private(set) var stockVersion = 0
    /// Source evdev code to target evdev code; target 0 drops the key.
    private(set) var remaps: [Int: Int] = [:]

    private let file: URL?
    private let defaults: UserDefaults?
    private static let remapsKey = "remaps"

    /// [file]: input.json, or nil for a configuration that isn't stored. [defaults]: where remaps are
    /// stored, or nil.
    init(file: URL?, defaults: UserDefaults?) {
        self.file = file
        self.defaults = defaults
        loadRemaps()
        if let o = readFile(), apply(o) {
            addNewStock()
        } else {
            restoreDefaults()
        }
    }

    /// The app's configuration: Application Support/input.json and the standard UserDefaults.
    static func standard() -> InputConfig {
        let fm = FileManager.default
        let dir = fm.urls(for: .applicationSupportDirectory, in: .userDomainMask).first
        if let dir { try? fm.createDirectory(at: dir, withIntermediateDirectories: true) }
        return InputConfig(file: dir?.appendingPathComponent("input.json"), defaults: .standard)
    }

    func profile(_ id: String) -> KeyProfile? {
        if id == Self.globalID { return global }
        return profiles.first { $0.id == id }
    }

    func profiles(_ kind: KeyProfile.Kind) -> [KeyProfile] {
        profiles.filter { $0.kind == kind }
    }

    func active(_ kind: KeyProfile.Kind) -> KeyProfile? {
        let list = profiles(kind)
        let id = kind == .keyboard ? activeKeyboard : activeGesture
        return list.first { $0.id == id } ?? list.first
    }

    /// The active gesture profile's binding for a gesture ID (Gestures), or nil.
    func gestureBinding(_ id: String) -> KeyBinding? {
        active(.gesture)?.gesture(id)
    }

    func setActive(_ p: KeyProfile) {
        if p.kind == .keyboard { activeKeyboard = p.id } else { activeGesture = p.id }
        save()
    }

    /// Moves the active profile of a kind by one place, wrapping. Returns the new active profile.
    @discardableResult
    func step(_ kind: KeyProfile.Kind, by: Int) -> KeyProfile? {
        let list = profiles(kind)
        guard !list.isEmpty else { return nil }
        let i = active(kind).flatMap { a in list.firstIndex { $0 === a } } ?? -1
        let n = list.count
        let next = list[(((i + by) % n) + n) % n]
        setActive(next)
        return next
    }

    @discardableResult
    func add(name: String, kind: KeyProfile.Kind) -> KeyProfile {
        var n = 1
        while profile("p\(n)") != nil { n += 1 }
        let p = KeyProfile(id: "p\(n)", name: name, kind: kind)
        if kind == .gesture { StockProfiles.addProfileGestures(p) }
        profiles.append(p)
        save()
        return p
    }

    @discardableResult
    func copy(_ source: KeyProfile, name: String) -> KeyProfile {
        let p = add(name: name, kind: source.kind)
        p.bindings = source.bindings
        p.altLayer = source.altLayer
        p.holdLetter = source.holdLetter
        profiles.removeAll { $0 === p }
        let at = (profiles.firstIndex { $0 === source } ?? profiles.count - 1) + 1
        profiles.insert(p, at: at)
        save()
        return p
    }

    /// Removes a profile unless it is the last of its kind.
    @discardableResult
    func delete(_ p: KeyProfile) -> Bool {
        if p === global || profiles(p.kind).count <= 1 { return false }
        profiles.removeAll { $0 === p }
        let refersToP: (KeyBinding) -> Bool = { $0.action.type == .profile && $0.action.profileId == p.id }
        for other in profiles { other.bindings.removeAll(where: refersToP) }
        global.bindings.removeAll(where: refersToP)
        save()
        return true
    }

    // MARK: - Remaps

    /// The key [code] is sent as (0: dropped).
    func remapTarget(_ code: Int) -> Int {
        remaps[code] ?? code
    }

    /// Whether [code] has a remap.
    func remapped(_ code: Int) -> Bool {
        remaps[code] != nil
    }

    func setRemaps(_ map: [Int: Int]) {
        remaps = map
        let s = map.keys.sorted().map { "\($0):\(map[$0]!)" }.joined(separator: ",")
        defaults?.set(s, forKey: Self.remapsKey)
        objectWillChange.send()
    }

    private func loadRemaps() {
        var out: [Int: Int] = [:]
        for pair in (defaults?.string(forKey: Self.remapsKey) ?? "").split(separator: ",") {
            let parts = pair.split(separator: ":", omittingEmptySubsequences: false)
            guard parts.count == 2, !parts[0].isEmpty, let k = Int(parts[0]), let v = Int(parts[1]) else { continue }
            out[k] = v
        }
        remaps = out
    }

    // MARK: - Storage

    /// The configuration as Android's input.json.
    func toJSON() -> [String: Any] {
        [
            "version": 1,
            "stockVersion": stockVersion,
            "direct": direct,
            "holdMs": holdMs,
            "doubleMs": doubleMs,
            "activeKeyboard": activeKeyboard,
            "activeGesture": activeGesture,
            "global": global.toJSON(),
            "profiles": profiles.map { $0.toJSON() },
        ]
    }

    func save() {
        if let file {
            do {
                try JSONValue.data(toJSON()).write(to: file, options: .atomic)
            } catch {
                NSLog("LinDeck: saving input profiles failed: %@", error.localizedDescription)
            }
        }
        objectWillChange.send()
    }

    private func readFile() -> [String: Any]? {
        guard let file, let data = try? Data(contentsOf: file) else { return nil }
        return (try? JSONSerialization.jsonObject(with: data)) as? [String: Any]
    }

    /// Takes the settings and profiles of [o]. False when it lacks a keyboard or a gesture profile.
    private func apply(_ o: [String: Any]) -> Bool {
        direct = JSONValue.bool(o["direct"], true)
        holdMs = JSONValue.int(o["holdMs"], 400)
        doubleMs = JSONValue.int(o["doubleMs"], 300)
        stockVersion = JSONValue.int(o["stockVersion"], 1)
        activeKeyboard = JSONValue.string(o["activeKeyboard"])
        activeGesture = JSONValue.string(o["activeGesture"])
        if let g = o["global"] as? [String: Any] {
            global = KeyProfile.fromJSON(g)
        } else {
            global = KeyProfile(id: Self.globalID, name: "Global", kind: .keyboard)
        }
        profiles = []
        if let a = o["profiles"] as? [Any] {
            for case let p as [String: Any] in a { profiles.append(KeyProfile.fromJSON(p)) }
        }
        return !profiles(.keyboard).isEmpty && !profiles(.gesture).isEmpty
    }

    /// The configuration as input.json, for export (Android's installation archive stores this file).
    func exportData() -> Data {
        JSONValue.data(toJSON())
    }

    enum ImportError: Error {
        case notAConfiguration
    }

    /// Replaces the configuration with exported data from Android or iOS.
    func importData(_ data: Data) throws {
        guard let o = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any] else {
            throw ImportError.notAConfiguration
        }
        if apply(o) {
            addNewStock()
        } else {
            restoreDefaults()
        }
        save()
    }

    /// Restores the built-in profiles.
    func restoreDefaults() {
        global = KeyProfile(id: Self.globalID, name: "Global", kind: .keyboard)
        for b in StockProfiles.globalBindings() { global.put(b) }
        profiles = StockProfiles.all()
        activeKeyboard = StockProfiles.keyboardPhoneID
        activeGesture = "p3"
        direct = true
        stockVersion = Self.currentStockVersion
        save()
    }

    /// The global key bindings that switch keyboard capture when pressed; Back held is not one.
    func captureShortcuts() -> [KeyBinding] {
        global.bindings.filter { !$0.isGesture && $0.kind == .press && $0.action.type == .capture }
    }

    /// Makes [key] pressed with [with] held the only keyboard capture shortcut. Back held stays.
    func setCaptureShortcut(key: Int, with: [Int]) {
        let old = captureShortcuts()
        global.bindings.removeAll { old.contains($0) }
        global.put(KeyBinding(key: key, kind: .press, with: with, action: .of(.capture)))
        save()
    }

    /// Restores the default keyboard capture shortcut, Meta+Grave.
    func resetCaptureShortcut() {
        let old = captureShortcuts()
        global.bindings.removeAll { old.contains($0) }
        for b in StockProfiles.captureShortcut() { global.put(b) }
        save()
    }

    /// Whether [p] has the same settings and bindings as [stock].
    private static func sameAs(_ p: KeyProfile, _ stock: KeyProfile) -> Bool {
        JSONValue.data(KeyProfile.fromJSON(stock.toJSON()).toJSON()) == JSONValue.data(p.toJSON())
    }

    /// Adds the stock profiles and global bindings that came after this configuration was made (an
    /// older Android configuration, imported). Profiles and bindings the user has are left as they are.
    private func addNewStock() {
        if stockVersion >= Self.currentStockVersion { return }
        // Version 6: Fenrir 2026's key layout in the console profile, unless the user changed it.
        if stockVersion < 6, let console = profile("stock-speakup"), Self.sameAs(console, StockProfiles.speakup()),
           let i = profiles.firstIndex(where: { $0 === console }) {
            profiles[i] = StockProfiles.fenrir()
        }
        // Version 7: Keyboard Phone in place of Compact Keyboard, first and active; an unchanged
        // Compact Keyboard is replaced. Back pressed twice no longer switches profiles.
        if stockVersion < 7 && profile(StockProfiles.keyboardPhoneID) == nil {
            let phone = StockProfiles.keyboardPhone()
            if let compact = profile("p1"), Self.sameAs(compact, StockProfiles.compact()),
               let i = profiles.firstIndex(where: { $0 === compact }) {
                profiles[i] = phone
            } else {
                let first = profiles.firstIndex { $0.kind == .keyboard } ?? profiles.count
                profiles.insert(phone, at: first)
            }
            if activeKeyboard.isEmpty || activeKeyboard == "p1" { activeKeyboard = phone.id }
            global.bindings.removeAll {
                !$0.isGesture && $0.key == KeyCodes.BACK && $0.kind == .double && $0.with.isEmpty
                    && $0.action.type == .nextProfile
            }
        }
        // Version 8: F11 and F12 in Keyboard Phone, where T and G with Space held are free.
        if stockVersion < 8, let phone = profile(StockProfiles.keyboardPhoneID) {
            let keys = KeyProfile(id: "", name: "", kind: .keyboard)
            StockProfiles.addF11F12(keys)
            for b in keys.bindings where !phone.bindings.contains(where: { $0.sameTrigger(b) }) {
                phone.put(b)
            }
        }
        for p in StockProfiles.all() where profile(p.id) == nil {
            profiles.append(p)
        }
        for b in StockProfiles.globalBindings() where !global.bindings.contains(where: { $0.sameTrigger(b) }) {
            global.put(b)
        }
        stockVersion = Self.currentStockVersion
        save()
    }
}
