import Foundation

/// Where the key engine's output goes, and the state it reads. Main thread.
@MainActor
protocol KeySink: AnyObject {
    /// Presses a Linux key (evdev code).
    func press(_ code: Int)

    func release(_ code: Int)

    func text(_ text: String)

    /// Runs an action that is not keys, text or a latch.
    func run(_ action: KeyAction)

    /// The character the keyboard layout gives the key with Alt (Option), or nil. [event]: from
    /// KeyEngine.onKey.
    func altChar(_ event: Any?) -> Character?

    /// The operating system's action for a short press of a system key that waited for a hold,
    /// double press or combination (Android's Back, Home, App Switch, Call). False when there is none.
    func replaySystem(_ code: Int) -> Bool

    /// Whether keys go to Linux: capture is on and a session receives keys.
    var captureActive: Bool { get }

    /// Whether a session receives keys. Without one, no binding applies, the capture switch included.
    var sessionConnected: Bool { get }

    /// A short sound for state changes (latches, Alt lock).
    func cue(_ on: Bool)
}

/// Delayed work for the key engine. Cancelled timers don't run.
@MainActor
final class KeyTimer {
    private let work: () -> Void
    private(set) var cancelled = false

    init(_ work: @escaping () -> Void) {
        self.work = work
    }

    func cancel() {
        cancelled = true
    }

    /// Runs the work unless the timer was cancelled. Called by the scheduler.
    func fire() {
        if !cancelled { work() }
    }
}

/// Runs the key engine's timers on its thread.
@MainActor
protocol KeyScheduler: AnyObject {
    func post(_ timer: KeyTimer, afterMs ms: Int)
}

/// Timers on the main queue.
@MainActor
final class MainQueueKeyScheduler: KeyScheduler {
    func post(_ timer: KeyTimer, afterMs ms: Int) {
        DispatchQueue.main.asyncAfter(deadline: .now() + .milliseconds(ms)) {
            MainActor.assumeIsolated { timer.fire() }
        }
    }
}

/// Turns hardware key events into Linux keys, text and actions. A port of KeyEngine.java; key codes
/// are Linux evdev codes.
///
/// Direct mode: every key goes to Linux as it is, with remaps. Profile mode: the active keyboard
/// profile's bindings apply. A key with only a press binding acts at once. A key with a hold or
/// double press binding waits: released before the hold time, it is a tap (its press binding, or the
/// key itself); held past it, the hold binding runs; pressed again within the double press time, the
/// double press binding runs. Another key pressed meanwhile settles the waiting key as a tap first,
/// so typing keeps its order. Keys without bindings go to Linux at once. The global bindings apply in
/// both modes. While capture is off, only global bindings that switch capture apply; other keys go
/// to iOS. Without a session, every key goes to iOS.
///
/// A key other than a modifier that a binding names as held with another key (such as Home in
/// Home+J) waits as well: another key pressed meanwhile with a binding for the combination uses it
/// as held, and it does nothing of its own; released alone, it is a tap. For a typing key, such as
/// Space, the order of the releases decides: the other key released first is the combination, as is
/// holding both for the hold time; the typing key released first, or a third key pressed, is typing,
/// as when rolling from Space to the next letter. A typing key that typed while held doesn't count as
/// held for combinations until it is released.
///
/// A key whose press binding is a modifier (latch) waits too: released alone, it applies the
/// modifier to the next key; held while other keys are pressed, the modifier is down in Linux for
/// all of them until the key is released.
///
/// In a profile with the Alt layer, Left Alt with a key that has no Alt symbol (Space, Enter, the
/// arrow keys, a bound key's keys) sends Alt with the key: held for as long as Left Alt is.
///
/// Runs on the main thread.
@MainActor
final class KeyEngine {
    private unowned let sink: KeySink
    private let config: InputConfig
    private let scheduler: KeyScheduler

    private static let swallow: () -> Void = {}

    /// Keys physically down, in press order.
    private var held: [Int] = []
    /// What each held key's release does. A key absent here was left to iOS.
    private var onRelease: [Int: () -> Void] = [:]
    /// Linux key codes down through this engine, with how many holders each has, in press order.
    private var down: [(key: Int, count: Int)] = []
    /// Latched modifiers, in latch order: locked, or for the next key only.
    private var latches: [(key: Int, locked: Bool)] = []
    /// Keys down through toggle actions.
    private var toggled: Set<Int> = []
    /// Keys held that typed as a tap: they don't count as held for combinations.
    private var spent: Set<Int> = []

    private var pending: Pending?
    /// A typing key held with a key bound with it, until a release or the hold time decides.
    private var chord: Chord?
    private var altHeld = false
    private var altUsed = false
    /// 0 off, 1 next key, 2 locked.
    private var altState = 0
    /// Alt is down in Linux for keys pressed while Left Alt is held.
    private var altDown = false

    private final class Pending {
        let code: Int
        let event: Any?
        let press: KeyBinding?
        let hold: KeyBinding?
        let dbl: KeyBinding?
        let replay: Bool
        var released = false
        var timer: KeyTimer?

        init(code: Int, event: Any?, press: KeyBinding?, hold: KeyBinding?, dbl: KeyBinding?, replay: Bool) {
            self.code = code
            self.event = event
            self.press = press
            self.hold = hold
            self.dbl = dbl
            self.replay = replay
        }
    }

    private final class Chord {
        /// The typing key held, such as Space.
        let with: Pending
        let key: Int
        let event: Any?
        var timer: KeyTimer?

        init(with: Pending, key: Int, event: Any?) {
            self.with = with
            self.key = key
            self.event = event
        }
    }

    init(sink: KeySink, config: InputConfig, scheduler: KeyScheduler) {
        self.sink = sink
        self.config = config
        self.scheduler = scheduler
    }

    /// Keys held now other than [code], for binding editors.
    func heldExcept(_ code: Int) -> [Int] {
        held.filter { $0 != code }
    }

    /// A key event. [event] is passed back to KeySink.altChar. [repeatCount]: 0 for the first press;
    /// iOS doesn't deliver repeats. Returns true when the event is consumed, false when iOS should
    /// handle it.
    func onKey(down isDown: Bool, repeatCount: Int = 0, code: Int, event: Any? = nil) -> Bool {
        if isDown {
            if repeatCount > 0 {
                return onRelease[code] != nil || pending?.code == code
                    || (chord.map { $0.key == code || $0.with.code == code } ?? false)
            }
            return down(code, event)
        }
        return up(code)
    }

    private func addHeld(_ code: Int) {
        if !held.contains(code) { held.append(code) }
    }

    private func removeHeld(_ code: Int) {
        held.removeAll { $0 == code }
    }

    private func down(_ code: Int, _ e: Any?) -> Bool {
        // A third key: the two before it were typing.
        if chord != nil { chordTyped() }
        if let p = pending {
            if p.code == code && p.released, let dbl = p.dbl {
                cancel(p)
                pending = nil
                addHeld(code)
                if p.replay && !sink.captureActive {
                    onRelease[code] = Self.swallow
                    runOutsideSession(dbl.action)
                } else {
                    trigger(code, dbl, stillHeld: true)
                }
                return true
            }
            if !p.released && p.code != code && !KeyCodes.isSystemKey(p.code)
                && boundWith(code, p.code, keyboardProfile()) {
                // A typing key held with a key bound with it: a release or the hold time decides.
                cancel(p)
                pending = nil
                addHeld(code)
                let c = Chord(with: p, key: code, event: e)
                let timer = KeyTimer { [weak self, weak c] in
                    guard let self, let c, self.chord === c else { return }
                    self.chordHeld(stillHeld: true)
                }
                c.timer = timer
                chord = c
                scheduler.post(timer, afterMs: config.holdMs)
                return true
            }
            if !p.released && p.code != code && boundWith(code, p.code, keyboardProfile()) {
                // The waiting key is held for a combination: it doesn't act on its own.
                cancel(p)
                pending = nil
                onRelease[p.code] = Self.swallow
            } else if !p.released && p.code != code && sink.captureActive && isModifierBinding(p.press),
                      let modifier = p.press?.action.keys.first {
                // A modifier key held while another key is pressed: its modifier is down until it
                // is released.
                cancel(p)
                pending = nil
                pressKey(modifier)
                onRelease[p.code] = { [weak self] in self?.releaseKey(modifier) }
            } else {
                settle(interrupted: true)
                if held.contains(p.code) { spent.insert(p.code) }
            }
        }
        addHeld(code)
        let capture = sink.captureActive
        if !capture && !sink.sessionConnected { return false }
        let profile = keyboardProfile()

        var press = find(config.global, code, .press, captureOnly: !capture)
        var hold = find(config.global, code, .hold, captureOnly: !capture)
        var dbl = find(config.global, code, .double, captureOnly: !capture)
        if let profile {
            if press == nil { press = find(profile, code, .press, captureOnly: false) }
            if hold == nil { hold = find(profile, code, .hold, captureOnly: false) }
            if dbl == nil { dbl = find(profile, code, .double, captureOnly: false) }
            if hold == nil && KeyCodes.isLetter(code) && heldExcept(code).isEmpty {
                hold = letterHold(profile, code, e)
            }
        }
        let own = press != nil || hold != nil || dbl != nil

        if !capture {
            let replay = KeyCodes.isReplayable(code)
            // Held for a global combination: only a key whose tap can still be carried out.
            let withKey = (replay || own) && isWithKey(code, nil)
            if press == nil && !(replay && (hold != nil || dbl != nil)) && !withKey {
                return false
            }
            if hold == nil && dbl == nil && !withKey, let press {
                onRelease[code] = Self.swallow
                runOutsideSession(press.action)
                return true
            }
            startPending(code, e, press, hold, dbl, replay: true)
            return true
        }

        let withKey = isWithKey(code, profile)
        let system = KeyCodes.isSystemKey(code) && !config.remapped(code)
        if !own && !withKey {
            if system { return false }
            if let profile, profile.altLayer, code == KeyCodes.LEFTALT {
                altHeld = true
                altUsed = false
                onRelease[code] = { [weak self] in self?.altReleased() }
                return true
            }
            type(code, e, stillHeld: true)
            return true
        }
        if hold == nil && dbl == nil && !withKey && !isModifierBinding(press), let press {
            trigger(code, press, stillHeld: true)
            return true
        }
        startPending(code, e, press, hold, dbl, replay: system)
        return true
    }

    /// A binding that makes its key a modifier key.
    private func isModifierBinding(_ b: KeyBinding?) -> Bool {
        guard let b else { return false }
        return b.action.type == .latch && !b.action.keys.isEmpty
    }

    /// The chord's keys are the combination: its key runs its binding, and the typing key is used.
    private func chordHeld(stillHeld: Bool) {
        guard let c = chord else { return }
        chord = nil
        c.timer?.cancel()
        onRelease[c.with.code] = Self.swallow
        let b = find(config.global, c.key, .press, captureOnly: false)
            ?? find(keyboardProfile(), c.key, .press, captureOnly: false)
        if let b {
            trigger(c.key, b, stillHeld: stillHeld)
        } else if stillHeld {
            onRelease[c.key] = Self.swallow
        }
    }

    /// The chord's keys were typing: the typing key taps, then its key acts as pressed alone.
    private func chordTyped() {
        guard let c = chord else { return }
        chord = nil
        c.timer?.cancel()
        let withHeld = held.contains(c.with.code)
        tap(c.with, stillHeld: withHeld)
        if withHeld { spent.insert(c.with.code) }
        removeHeld(c.key)
        _ = down(c.key, c.event)
    }

    /// Keys held that count for combinations.
    private func heldForBindings() -> Set<Int> {
        Set(held).subtracting(spent)
    }

    /// The active keyboard profile while capture is on in profile mode, else nil.
    private func keyboardProfile() -> KeyProfile? {
        sink.captureActive && !config.direct ? config.active(.keyboard) : nil
    }

    /// Whether a binding holds [code] with another key, so that its press waits to see whether it is
    /// used that way. Modifiers go to Linux at once instead and are let go for the action.
    private func isWithKey(_ code: Int, _ profile: KeyProfile?) -> Bool {
        if KeyCodes.isModifier(code) { return false }
        let captureOnly = !sink.captureActive
        for p in [config.global, profile] {
            guard let p else { continue }
            for b in p.bindings {
                if b.isGesture || (captureOnly && b.action.type != .capture) { continue }
                if b.with.contains(code) { return true }
            }
        }
        return false
    }

    /// Whether [code] has a binding with [with] held, whose held keys are all down.
    private func boundWith(_ code: Int, _ with: Int, _ profile: KeyProfile?) -> Bool {
        let captureOnly = !sink.captureActive
        let heldNow = heldForBindings()
        for p in [config.global, profile] {
            guard let p else { continue }
            for b in p.bindings {
                if b.isGesture || b.key != code || !b.withHeld(heldNow) { continue }
                if captureOnly && b.action.type != .capture { continue }
                if b.with.contains(with) { return true }
            }
        }
        return false
    }

    private func up(_ code: Int) -> Bool {
        if let c = chord, code == c.key || code == c.with.code {
            removeHeld(code)
            if code == c.key {
                chordHeld(stillHeld: false)
            } else {
                chordTyped()
            }
            return true
        }
        removeHeld(code)
        spent.remove(code)
        if let p = pending, p.code == code, !p.released {
            p.timer?.cancel()
            if p.dbl != nil {
                p.released = true
                let timer = KeyTimer { [weak self, weak p] in
                    guard let self, let p, self.pending === p else { return }
                    self.settle(interrupted: false)
                }
                p.timer = timer
                scheduler.post(timer, afterMs: config.doubleMs)
            } else {
                pending = nil
                tap(p, stillHeld: false)
            }
            return true
        }
        guard let r = onRelease.removeValue(forKey: code) else { return false }
        r()
        return true
    }

    private func startPending(_ code: Int, _ e: Any?, _ press: KeyBinding?, _ hold: KeyBinding?, _ dbl: KeyBinding?,
                              replay: Bool) {
        let p = Pending(code: code, event: e, press: press, hold: hold, dbl: dbl, replay: replay)
        pending = p
        if let hold {
            let timer = KeyTimer { [weak self, weak p] in
                guard let self, let p, self.pending === p, !p.released else { return }
                self.pending = nil
                if !self.sink.captureActive {
                    self.onRelease[p.code] = Self.swallow
                    self.runOutsideSession(hold.action)
                } else {
                    self.trigger(p.code, hold, stillHeld: self.held.contains(p.code))
                }
            }
            p.timer = timer
            scheduler.post(timer, afterMs: config.holdMs)
        }
    }

    /// Settles the waiting key as a tap. [interrupted]: another key was pressed, so it may still be down.
    private func settle(interrupted: Bool) {
        guard let p = pending else { return }
        pending = nil
        cancel(p)
        tap(p, stillHeld: interrupted && !p.released && held.contains(p.code))
    }

    private func tap(_ p: Pending, stillHeld: Bool) {
        if !sink.captureActive {
            if let press = p.press {
                runOutsideSession(press.action)
            } else if p.replay {
                _ = sink.replaySystem(p.code)
            }
            if stillHeld { onRelease[p.code] = Self.swallow }
            return
        }
        if let press = p.press {
            trigger(p.code, press, stillHeld: stillHeld)
        } else if p.replay && KeyCodes.isSystemKey(p.code) {
            _ = sink.replaySystem(p.code)
            if stillHeld { onRelease[p.code] = Self.swallow }
        } else {
            type(p.code, p.event, stillHeld: stillHeld)
        }
    }

    private func cancel(_ p: Pending) {
        p.timer?.cancel()
    }

    /// The most specific binding for a key and kind whose other keys are held. [captureOnly]: only
    /// bindings that switch keyboard capture.
    private func find(_ profile: KeyProfile?, _ code: Int, _ kind: KeyBinding.Kind, captureOnly: Bool) -> KeyBinding? {
        guard let profile else { return nil }
        let heldNow = heldForBindings()
        var best: KeyBinding?
        for b in profile.bindings {
            if b.isGesture || b.key != code || b.kind != kind || !b.withHeld(heldNow) { continue }
            if captureOnly && b.action.type != .capture { continue }
            if best == nil || b.with.count > best!.with.count { best = b }
        }
        return best
    }

    private func letterHold(_ profile: KeyProfile, _ code: Int, _ e: Any?) -> KeyBinding? {
        switch profile.holdLetter {
        case .capital:
            return KeyBinding(key: code, kind: .hold, action: KeyAction(type: .keys, keys: [KeyCodes.LEFTSHIFT, code], hold: .tap))
        case .altLayer:
            guard let c = sink.altChar(e) else { return nil }
            return KeyBinding(key: code, kind: .hold, action: .text(String(c)))
        case .none:
            return nil
        }
    }

    /// A key without a binding: its Alt layer character, or the key (remapped, with latches).
    private func type(_ code: Int, _ e: Any?, stillHeld: Bool) {
        let profile = keyboardProfile()
        let alt = altActive(profile) && !KeyCodes.isModifier(code)
        if alt, let c = sink.altChar(e), Self.isSymbol(c) {
            altUsed = true
            if altState == 1 { altState = 0 }
            sink.text(String(c))
            if stillHeld { onRelease[code] = Self.swallow }
            return
        }
        let target = config.remapTarget(code)
        if target <= 0 {
            if stillHeld { onRelease[code] = Self.swallow }
            return
        }
        sendKeys(code, alt ? withAlt([target]) : [target], stillHeld: stillHeld, lift: [])
    }

    /// Whether Left Alt of the Alt layer applies to the next key.
    private func altActive(_ profile: KeyProfile?) -> Bool {
        guard let profile else { return false }
        return profile.altLayer && (altHeld || altState != 0)
    }

    /// A character the keyboard prints: not a control character or a private use one.
    static func isSymbol(_ c: Character) -> Bool {
        guard let s = c.unicodeScalars.first else { return false }
        if s.value == 0 { return false }
        switch s.properties.generalCategory {
        case .control, .privateUse: return false
        default: return true
        }
    }

    /// [keys] with Alt, for a key pressed with Left Alt of the Alt layer: Alt goes down in Linux until
    /// Left Alt is released, or, pressed once before the key, is added to the keys.
    private func withAlt(_ keys: [Int]) -> [Int] {
        altUsed = true
        if altHeld {
            if !altDown {
                altDown = true
                pressKey(KeyCodes.LEFTALT)
            }
            return keys
        }
        if altState == 1 { altState = 0 }
        return [KeyCodes.LEFTALT] + keys
    }

    /// Runs a binding triggered by key [code].
    private func trigger(_ code: Int, _ b: KeyBinding, stillHeld: Bool) {
        let a = b.action
        // Keys held with the trigger are let go in Linux for the action, then put back.
        let lift = b.with
        switch a.type {
        case .keys:
            if a.hold == .toggle {
                toggle(a.keys)
                if stillHeld { onRelease[code] = Self.swallow }
            } else {
                let keys = altActive(keyboardProfile()) ? withAlt(a.keys) : a.keys
                sendKeys(code, keys, stillHeld: stillHeld && a.hold == .whileHeld, lift: lift)
                if stillHeld && a.hold == .tap { onRelease[code] = Self.swallow }
            }
            return
        case .text:
            liftAround(lift) { sink.text(a.text) }
        case .latch:
            if let k = a.keys.first { latch(k) }
        case .altLayer:
            stepAltState()
        case .capture, .directMode:
            if stillHeld { onRelease[code] = Self.swallow }
            sink.run(a)
            return
        default:
            sink.run(a)
        }
        if stillHeld { onRelease[code] = Self.swallow }
    }

    private func stepAltState() {
        altState = altState == 0 ? 1 : altState == 1 ? 2 : 0
        sink.cue(altState != 0)
    }

    /// A gesture's action: keys are tapped.
    func runGesture(_ a: KeyAction) {
        settle(interrupted: false)
        switch a.type {
        case .keys:
            if a.hold == .toggle {
                toggle(a.keys)
            } else {
                sendKeys(-1, a.keys, stillHeld: false, lift: [])
            }
        case .text:
            sink.text(a.text)
        case .latch:
            if let k = a.keys.first { latch(k) }
        case .altLayer:
            stepAltState()
        default:
            sink.run(a)
        }
    }

    private func runOutsideSession(_ a: KeyAction) {
        switch a.type {
        case .keys, .text, .latch, .altLayer: return
        default: sink.run(a)
        }
    }

    private func altReleased() {
        altHeld = false
        if altDown {
            altDown = false
            releaseKey(KeyCodes.LEFTALT)
        }
        if !altUsed { stepAltState() }
    }

    private func latch(_ key: Int) {
        if let i = latches.firstIndex(where: { $0.key == key }) {
            if !latches[i].locked {
                latches[i].locked = true
                sink.cue(true)
            } else {
                latches.remove(at: i)
                sink.cue(false)
            }
        } else {
            latches.append((key, false))
            sink.cue(true)
        }
    }

    private func downCount(_ k: Int) -> Int {
        down.first { $0.key == k }?.count ?? 0
    }

    /// Presses [keys] (after any latched modifiers) in Linux. Held: released when [code] is released;
    /// otherwise tapped.
    private func sendKeys(_ code: Int, _ keys: [Int], stillHeld: Bool, lift: [Int]) {
        let mods = latches.map(\.key).filter { !keys.contains($0) }
        let allModifiers = keys.allSatisfy(KeyCodes.isModifier)
        if !allModifiers { latches.removeAll { !$0.locked } }

        let sequence = mods + keys
        var lifted: [Int] = []
        for w in lift {
            let t = config.remapTarget(w)
            if t > 0 && downCount(t) > 0 && !sequence.contains(t) {
                sink.release(t)
                lifted.append(t)
            }
        }
        for k in sequence { pressKey(k) }
        let release = { [weak self] in
            guard let self else { return }
            for k in sequence.reversed() { self.releaseKey(k) }
            for t in lifted where self.downCount(t) > 0 { self.sink.press(t) }
        }
        if stillHeld && code >= 0 {
            onRelease[code] = release
        } else {
            release()
        }
    }

    private func liftAround(_ lift: [Int], _ r: () -> Void) {
        var lifted: [Int] = []
        for w in lift {
            let t = config.remapTarget(w)
            if t > 0 && downCount(t) > 0 {
                sink.release(t)
                lifted.append(t)
            }
        }
        r()
        for t in lifted { sink.press(t) }
    }

    private func toggle(_ keys: [Int]) {
        guard let first = keys.first else { return }
        if toggled.contains(first) {
            toggled.remove(first)
            for k in keys.reversed() { releaseKey(k) }
            sink.cue(false)
        } else {
            toggled.insert(first)
            for k in keys { pressKey(k) }
            sink.cue(true)
        }
    }

    private func pressKey(_ k: Int) {
        if let i = down.firstIndex(where: { $0.key == k }) {
            down[i].count += 1
        } else {
            down.append((k, 1))
            sink.press(k)
        }
    }

    private func releaseKey(_ k: Int) {
        guard let i = down.firstIndex(where: { $0.key == k }) else { return }
        if down[i].count <= 1 {
            down.remove(at: i)
            sink.release(k)
        } else {
            down[i].count -= 1
        }
    }

    /// Lets go of every Linux key; physical releases that follow are dropped. Clears latches.
    func releaseAll() {
        if let p = pending {
            cancel(p)
            pending = nil
        }
        if let c = chord {
            c.timer?.cancel()
            for k in [c.key, c.with.code] where held.contains(k) { onRelease[k] = Self.swallow }
            chord = nil
        }
        for k in Array(onRelease.keys) { onRelease[k] = Self.swallow }
        for d in down { sink.release(d.key) }
        down.removeAll()
        toggled.removeAll()
        latches.removeAll()
        spent.removeAll()
        altState = 0
        altHeld = false
        altDown = false
    }
}
