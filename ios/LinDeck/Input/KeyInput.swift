import AudioToolbox
import Combine
import UIKit

/// Owns the key engine and the input configuration, and runs the actions of keys, as
/// InputController.java on Android. Keyboard capture is app-wide: every KeyCaptureUIView sends its
/// keys here. Main thread only.
@MainActor
final class KeyInput: KeySink, ObservableObject {
    static let shared = KeyInput()

    let config: InputConfig
    private(set) var engine: KeyEngine!
    /// The session's key socket. Set by KeyCaptureUIView.
    weak var bridge: KeyBridge?
    /// Keys go to Linux (true) or to iOS. Switched by the capture binding (Meta+Grave).
    @Published private(set) var capturing = true
    /// Runs actions that open app screens: .typeTextDialog and .gesturePad.
    var onAction: ((KeyAction) -> Void)?
    /// Set while the Gesture Pad is shown: receives .typeTextDialog and .gesturePad before onAction.
    /// Returns true when it carried out the action.
    var padAction: ((KeyAction) -> Bool)?

    private let views = NSHashTable<KeyCaptureUIView>.weakObjects()

    private init() {
        config = InputConfig.standard()
        engine = KeyEngine(sink: self, config: config, scheduler: MainQueueKeyScheduler())
    }

    /// Views told about capture changes (KeyCaptureUIView.onCaptureChanged).
    func register(_ view: KeyCaptureUIView) {
        views.add(view)
    }

    /// Switches capture. Keys held in Linux are released when it goes off.
    func setCapture(_ on: Bool) {
        guard on != capturing else { return }
        if !on { engine.releaseAll() }
        capturing = on
        cue(on)
        announce(on ? "Keyboard: Linux" : "Keyboard: iOS")
        for v in views.allObjects { v.onCaptureChanged?(on) }
    }

    /// Selects direct mode, or a keyboard profile with direct mode off.
    func select(_ profile: KeyProfile?) {
        engine.releaseAll()
        if let profile {
            config.direct = false
            config.setActive(profile)
        } else {
            config.direct = true
            config.save()
        }
    }

    // MARK: - KeySink

    func press(_ code: Int) {
        guard let c = UInt16(exactly: code) else { return }
        bridge?.key(c, down: true)
    }

    func release(_ code: Int) {
        guard let c = UInt16(exactly: code) else { return }
        bridge?.key(c, down: false)
    }

    func text(_ text: String) {
        bridge?.text(text)
    }

    func run(_ action: KeyAction) {
        switch action.type {
        case .capture:
            setCapture(!capturing)
        case .directMode:
            engine.releaseAll()
            config.direct.toggle()
            config.save()
            let p = config.active(.keyboard)
            announce(config.direct ? "Direct keyboard" : "Keyboard profile \(p?.name ?? "")")
        case .typeTextDialog, .gesturePad:
            if padAction?(action) != true { onAction?(action) }
        case .nextProfile, .previousProfile, .profile, .speakProfile:
            runProfileAction(action, .keyboard)
        default:
            break
        }
    }

    /// A gesture from the Gesture Pad: runs the active gesture profile's binding, as
    /// InputController.gesture on Android. Profile actions apply to gesture profiles. Returns the
    /// binding's action, or nil when the gesture has none.
    @discardableResult
    func gesture(_ id: String) -> KeyAction? {
        guard let a = config.gestureBinding(id)?.action else { return nil }
        switch a.type {
        case .nextProfile, .previousProfile, .profile, .speakProfile:
            runProfileAction(a, .gesture)
        case .keys, .text, .latch, .altLayer:
            if sessionConnected {
                engine.runGesture(a)
            } else {
                announce("No session running.")
            }
        default:
            run(a)
        }
        return a
    }

    private func runProfileAction(_ a: KeyAction, _ kind: KeyProfile.Kind) {
        let p: KeyProfile?
        switch a.type {
        case .nextProfile:
            engine.releaseAll()
            p = config.step(kind, by: 1)
        case .previousProfile:
            engine.releaseAll()
            p = config.step(kind, by: -1)
        case .profile:
            p = config.profile(a.profileId)
            if let p, p !== config.global {
                engine.releaseAll()
                config.setActive(p)
            }
        default:
            p = config.active(kind)
        }
        guard let p else { return }
        announce(p.kind == .keyboard && config.direct ? "\(p.name), direct keyboard mode on" : p.name)
    }

    /// The UIKey's characters when it was pressed with Option, if Option changed them. iOS has no API
    /// for a layout's Option characters without Option held, so a latched Alt, or a letter held in a
    /// profile with Hold letter: Alt layer, finds none (the key is sent with Alt, or the hold does nothing).
    func altChar(_ event: Any?) -> Character? {
        guard let key = event as? UIKey, key.modifierFlags.contains(.alternate) else { return nil }
        let s = key.characters
        guard s.count == 1, s != key.charactersIgnoringModifiers, let c = s.first else { return nil }
        // Dead keys (combining accents) are not symbols.
        if c.unicodeScalars.contains(where: { $0.properties.generalCategory == .nonspacingMark }) { return nil }
        return c
    }

    /// iOS has no counterpart of Android's Back, Home, App Switch or Call short press for an app to
    /// carry out, and its keyboards don't send these keys.
    func replaySystem(_ code: Int) -> Bool {
        false
    }

    var captureActive: Bool {
        capturing && sessionConnected
    }

    var sessionConnected: Bool {
        bridge?.connected ?? false
    }

    func cue(_ on: Bool) {
        // System sounds 1103 (Tink) and 1104 (Tock).
        AudioServicesPlaySystemSound(on ? 1103 : 1104)
    }

    private func announce(_ text: String) {
        UIAccessibility.post(notification: .announcement, argument: text)
    }
}
