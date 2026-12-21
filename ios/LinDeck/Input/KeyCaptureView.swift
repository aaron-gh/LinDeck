import SwiftUI
import UIKit

/// Takes the hardware keyboard's keys while it is the first responder and sends them through the key
/// engine (KeyInput.shared) to Linux. The global capture binding, Meta+Grave (Command+Grave) by
/// default, switches the keyboard between Linux and iOS, as on Android. Keys the engine doesn't take
/// go to iOS. iOS keeps Command+Tab, Command+Space and the Globe key; VoiceOver keeps its own commands.
class KeyCaptureUIView: UIView {
    var bridge: KeyBridge? {
        didSet { if let bridge { KeyInput.shared.bridge = bridge } }
    }
    var onCaptureChanged: ((Bool) -> Void)?
    var capturing: Bool { KeyInput.shared.capturing }

    override var canBecomeFirstResponder: Bool { true }

    override func didMoveToWindow() {
        super.didMoveToWindow()
        KeyInput.shared.register(self)
        if window != nil { becomeFirstResponder() }
        isAccessibilityElement = true
        accessibilityLabel = "Linux keyboard"
        accessibilityTraits = [.allowsDirectInteraction]
    }

    /// The presses with an evdev code, in the order they happened, and the presses without one.
    private func sorted(_ presses: Set<UIPress>) -> (keys: [(UIPress, UIKey, Int)], other: Set<UIPress>) {
        var keys: [(UIPress, UIKey, Int)] = []
        var other = Set<UIPress>()
        for press in presses {
            if let key = press.key, let code = HIDKeys.evdev(key.keyCode) {
                keys.append((press, key, Int(code)))
            } else {
                other.insert(press)
            }
        }
        keys.sort { $0.0.timestamp < $1.0.timestamp }
        return (keys, other)
    }

    override func pressesBegan(_ presses: Set<UIPress>, with event: UIPressesEvent?) {
        if let bridge { KeyInput.shared.bridge = bridge }
        let (keys, other) = sorted(presses)
        var passed = other
        for (press, key, code) in keys where !KeyInput.shared.engine.onKey(down: true, code: code, event: key) {
            passed.insert(press)
        }
        if !passed.isEmpty { super.pressesBegan(passed, with: event) }
    }

    override func pressesEnded(_ presses: Set<UIPress>, with event: UIPressesEvent?) {
        let passed = release(presses)
        if !passed.isEmpty { super.pressesEnded(passed, with: event) }
    }

    override func pressesCancelled(_ presses: Set<UIPress>, with event: UIPressesEvent?) {
        let passed = release(presses)
        if !passed.isEmpty { super.pressesCancelled(passed, with: event) }
    }

    /// Releases the keys in the engine. Returns the presses it didn't take.
    private func release(_ presses: Set<UIPress>) -> Set<UIPress> {
        let (keys, other) = sorted(presses)
        var passed = other
        for (press, _, code) in keys where !KeyInput.shared.engine.onKey(down: false, code: code) {
            passed.insert(press)
        }
        return passed
    }

    /// Releases the keys held in Linux and ends latches; the physical releases that follow are dropped.
    func releaseAll() {
        KeyInput.shared.engine.releaseAll()
    }

    override func resignFirstResponder() -> Bool {
        releaseAll()
        return super.resignFirstResponder()
    }
}

struct KeyCaptureView: UIViewRepresentable {
    let bridge: KeyBridge
    var onCaptureChanged: (Bool) -> Void = { _ in }

    func makeUIView(context: Context) -> KeyCaptureUIView {
        let v = KeyCaptureUIView()
        v.bridge = bridge
        v.onCaptureChanged = onCaptureChanged
        return v
    }

    func updateUIView(_ view: KeyCaptureUIView, context: Context) {
        view.bridge = bridge
        view.onCaptureChanged = onCaptureChanged
        if view.window != nil && !view.isFirstResponder { view.becomeFirstResponder() }
    }
}
