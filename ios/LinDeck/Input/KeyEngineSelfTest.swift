#if DEBUG
import Foundation

/// Key engine tests with a fake clock and a recording sink. Returns the failures. On the Mac, with a
/// main.swift that calls MainActor.assumeIsolated { KeyEngineSelfTest.run() } and prints the result:
/// swiftc -swift-version 6 -D DEBUG KeyCodes.swift KeyProfile.swift StockProfiles.swift
///   InputConfig.swift KeyEngine.swift KeyEngineSelfTest.swift main.swift -o key-engine-test
@MainActor
enum KeyEngineSelfTest {
    /// Timers run when the fake clock passes their time.
    final class FakeScheduler: KeyScheduler {
        private(set) var now = 0
        private var timers: [(due: Int, seq: Int, timer: KeyTimer)] = []
        private var seq = 0

        func post(_ timer: KeyTimer, afterMs ms: Int) {
            seq += 1
            timers.append((now + ms, seq, timer))
        }

        func advance(_ ms: Int) {
            let end = now + ms
            while let next = timers.filter({ $0.due <= end }).min(by: { ($0.due, $0.seq) < ($1.due, $1.seq) }) {
                timers.removeAll { $0.seq == next.seq }
                now = next.due
                next.timer.fire()
            }
            now = end
        }
    }

    /// Records output as "+code", "-code", "text:x", "run:type", "cue:on|off".
    final class RecordingSink: KeySink {
        var log: [String] = []
        var capture = true
        var connected = true
        /// Alt characters by key code, for events that are the key code.
        var altChars: [Int: Character] = [:]
        weak var engine: KeyEngine?

        func press(_ code: Int) { log.append("+\(code)") }
        func release(_ code: Int) { log.append("-\(code)") }
        func text(_ text: String) { log.append("text:\(text)") }

        func run(_ action: KeyAction) {
            log.append("run:\(action.type.rawValue)")
            if action.type == .capture {
                if capture { engine?.releaseAll() }
                capture.toggle()
            }
        }

        func altChar(_ event: Any?) -> Character? {
            guard let code = event as? Int else { return nil }
            return altChars[code]
        }

        func replaySystem(_ code: Int) -> Bool {
            log.append("replay:\(code)")
            return true
        }

        var captureActive: Bool { capture && connected }
        var sessionConnected: Bool { connected }
        func cue(_ on: Bool) { log.append(on ? "cue:on" : "cue:off") }
    }

    @MainActor
    final class Rig {
        let sink = RecordingSink()
        let clock = FakeScheduler()
        let config = InputConfig(file: nil, defaults: nil)
        let engine: KeyEngine

        /// [profile]: the active keyboard profile's ID, or nil for direct mode.
        init(profile: String?) {
            engine = KeyEngine(sink: sink, config: config, scheduler: clock)
            sink.engine = engine
            if let profile, let p = config.profile(profile) {
                config.direct = false
                config.setActive(p)
            }
        }

        func down(_ code: Int) { _ = engine.onKey(down: true, code: code, event: code) }
        func up(_ code: Int) { _ = engine.onKey(down: false, code: code) }
        func wait(_ ms: Int) { clock.advance(ms) }

        /// The output since the last call.
        func take() -> [String] {
            defer { sink.log.removeAll() }
            return sink.log
        }
    }

    private static let A = 30, I = 23, W = 17, SPACE = KeyCodes.SPACE, RSHIFT = KeyCodes.RIGHTSHIFT,
                       LALT = KeyCodes.LEFTALT, ENTER = KeyCodes.ENTER, META = KeyCodes.LEFTMETA,
                       GRAVE = KeyCodes.GRAVE, CTRL = KeyCodes.LEFTCTRL, SHIFT = KeyCodes.LEFTSHIFT

    static func run() -> [String] {
        var failures: [String] = []
        func check(_ name: String, _ got: [String], _ want: [String]) {
            if got != want { failures.append("\(name): got \(got), want \(want)") }
        }
        let phone = StockProfiles.keyboardPhoneID

        do {
            let r = Rig(profile: nil)
            r.down(A); r.up(A)
            check("direct: key", r.take(), ["+30", "-30"])
            r.config.setRemaps([A: 31])
            r.down(A); r.up(A)
            check("direct: remap", r.take(), ["+31", "-31"])
            r.config.setRemaps([A: 0])
            r.down(A); r.up(A)
            check("direct: remap to nothing", r.take(), [])
        }
        do {
            let r = Rig(profile: phone)
            r.down(A)
            check("letter waits for hold", r.take(), [])
            r.wait(100); r.up(A)
            check("letter tap", r.take(), ["+30", "-30"])
            r.down(A); r.wait(400)
            check("letter hold: capital", r.take(), ["+42", "+30", "-30", "-42"])
            r.up(A)
            check("letter hold: release dropped", r.take(), [])
            r.down(A); r.down(W)
            check("letter interrupted by a key: typed in order", r.take(), ["+30", "+17"])
            r.up(A); r.up(W)
            check("letter interrupted: releases", r.take(), ["-30", "-17"])
        }
        do {
            let r = Rig(profile: phone)
            r.down(SPACE); r.down(I)
            check("Space+I waits", r.take(), [])
            r.up(I); r.up(SPACE)
            check("Space+I, I released first: Up Arrow", r.take(), ["+103", "-103"])
            r.down(SPACE); r.down(I); r.up(SPACE)
            check("Space then I, Space released first: typing", r.take(), ["+57", "-57"])
            r.up(I)
            check("Space then I, typing: I taps", r.take(), ["+23", "-23"])
            r.down(SPACE); r.down(I); r.wait(400)
            check("Space+I held for the hold time: Up Arrow down", r.take(), ["+103"])
            r.up(I)
            check("Space+I held: Up Arrow released with I", r.take(), ["-103"])
            r.up(SPACE)
            check("Space+I held: Space release dropped", r.take(), [])
            r.down(SPACE); r.down(I); r.down(A)
            check("Space, I, A: a third key is typing", r.take(), ["+57", "+23", "+30"])
            r.up(A); r.up(I); r.up(SPACE)
            check("Space, I, A: releases", r.take(), ["-30", "-23", "-57"])
            r.down(SPACE); r.up(SPACE)
            check("Space alone taps", r.take(), ["+57", "-57"])
        }
        do {
            let r = Rig(profile: phone)
            r.down(RSHIFT); r.up(RSHIFT)
            check("Right Shift waits for a double press", r.take(), [])
            r.wait(300)
            check("Right Shift: Ctrl latched", r.take(), ["cue:on"])
            r.down(A); r.up(A)
            check("latched Ctrl with A", r.take(), ["+29", "+30", "-30", "-29"])
            r.down(A); r.up(A)
            check("latch used once", r.take(), ["+30", "-30"])
            r.down(RSHIFT); r.up(RSHIFT); r.wait(300)
            r.down(RSHIFT); r.up(RSHIFT); r.wait(300)
            check("Ctrl latched twice: locked", r.take(), ["cue:on", "cue:on"])
            r.down(A); r.up(A); r.down(A); r.up(A)
            check("locked Ctrl stays", r.take(), ["+29", "+30", "-30", "-29", "+29", "+30", "-30", "-29"])
            r.down(RSHIFT); r.up(RSHIFT); r.wait(300)
            check("third use ends the latch", r.take(), ["cue:off"])
            r.down(RSHIFT); r.up(RSHIFT); r.wait(100); r.down(RSHIFT); r.up(RSHIFT)
            check("Right Shift double press: Alt latched", r.take(), ["cue:on"])
            r.down(A); r.up(A)
            check("latched Alt with A", r.take(), ["+56", "+30", "-30", "-56"])
            r.down(RSHIFT); r.down(A)
            check("Right Shift held with A: Ctrl down", r.take(), ["+29", "+30"])
            r.up(A); r.up(RSHIFT)
            check("Right Shift held with A: releases", r.take(), ["-30", "-29"])
        }
        do {
            let r = Rig(profile: phone)
            r.sink.altChars = [W: "1"]
            r.down(LALT); r.down(ENTER)
            check("Alt layer: Enter with Alt", r.take(), ["+56", "+28"])
            r.up(ENTER); r.up(LALT)
            check("Alt layer: releases", r.take(), ["-28", "-56"])
            r.down(LALT); r.down(W); r.up(W); r.up(LALT)
            check("Alt layer: symbol", r.take(), ["text:1"])
            r.down(LALT); r.up(LALT)
            check("Left Alt alone: one-shot", r.take(), ["cue:on"])
            r.down(ENTER); r.up(ENTER)
            check("one-shot Alt with Enter", r.take(), ["+56", "+28", "-28", "-56"])
            r.down(ENTER); r.up(ENTER)
            check("one-shot Alt used", r.take(), ["+28", "-28"])
        }
        do {
            let r = Rig(profile: "stock-speakup")
            r.down(SPACE)
            check("Fenrir: Space is Ctrl at once", r.take(), ["+29", "-29"])
            r.up(SPACE)
            check("Fenrir: Space release dropped", r.take(), [])
            r.down(I); r.up(I)
            check("Fenrir: I is Numpad 9", r.take(), ["+73", "-73"])
        }
        do {
            let r = Rig(profile: nil)
            r.down(META); r.down(GRAVE)
            check("Meta+Grave: capture off", r.take(), ["+125", "run:capture", "-125"])
            r.up(GRAVE); r.up(META)
            check("capture off: releases dropped", r.take(), [])
            let metaTaken = r.engine.onKey(down: true, code: META, event: META)
            let aTaken = r.engine.onKey(down: true, code: A, event: A)
            _ = r.engine.onKey(down: false, code: A)
            let graveTaken = r.engine.onKey(down: true, code: GRAVE, event: GRAVE)
            check("capture off: keys to iOS, Meta+Grave on",
                  [String(metaTaken), String(aTaken), String(graveTaken)] + r.take(), ["false", "false", "true", "run:capture"])
            r.up(GRAVE)
            let metaUp = r.engine.onKey(down: false, code: META)
            check("capture on: Meta release to iOS", [String(metaUp)] + r.take(), ["false"])
            r.down(A); r.up(A)
            check("capture on again", r.take(), ["+30", "-30"])
        }
        do {
            let r = Rig(profile: nil)
            r.sink.connected = false
            r.sink.capture = false
            let taken = r.engine.onKey(down: true, code: GRAVE, event: GRAVE)
            check("no session: keys to iOS", [String(taken)] + r.take(), ["false"])
        }
        do {
            let r = Rig(profile: phone)
            r.down(META); r.down(109)
            check("Meta+Page Down: next profile", r.take(), ["+125", "run:next_profile"])
            r.up(109); r.up(META)
            check("Meta+Page Down: releases", r.take(), ["-125"])
        }
        do {
            let r = Rig(profile: phone)
            r.down(SHIFT); r.down(A); r.up(A); r.up(SHIFT)
            check("Shift+A: no letter hold with another key held", r.take(), ["+42", "+30", "-30", "-42"])
            r.down(CTRL); r.down(A); r.engine.releaseAll(); r.up(A); r.up(CTRL)
            check("releaseAll lets go of keys and drops releases", r.take(), ["+29", "+30", "-29", "-30"])
        }
        do {
            // JSON: export and import keep the configuration.
            let a = InputConfig(file: nil, defaults: nil)
            a.direct = false
            a.holdMs = 500
            let data = a.exportData()
            let b = InputConfig(file: nil, defaults: nil)
            try? b.importData(data)
            check("export and import", [String(decoding: b.exportData(), as: UTF8.self) == String(decoding: data, as: UTF8.self) ? "same" : "differs"], ["same"])
            // An Android configuration from before Keyboard Phone gets it, replacing Compact Keyboard.
            var old = a.toJSON()
            old["stockVersion"] = 6
            old["activeKeyboard"] = "p1"
            var profiles = (old["profiles"] as? [[String: Any]] ?? []).filter { JSONValue.string($0["id"]) != StockProfiles.keyboardPhoneID }
            profiles.insert(StockProfiles.compact().toJSON(), at: 0)
            old["profiles"] = profiles
            let c = InputConfig(file: nil, defaults: nil)
            try? c.importData(JSONValue.data(old))
            check("old configuration: Keyboard Phone replaces Compact Keyboard",
                  c.profiles(.keyboard).map(\.id) + [c.activeKeyboard],
                  [StockProfiles.keyboardPhoneID, "p2", "stock-speakup", StockProfiles.keyboardPhoneID])
        }
        return failures
    }
}
#endif
