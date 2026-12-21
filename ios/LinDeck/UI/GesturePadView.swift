import SwiftUI
import UIKit

/// Full-screen touch surface: gestures run the active gesture profile's bindings, as
/// GesturePadActivity on Android. VoiceOver passes touches on the pad through (direct interaction);
/// the bar above it has Close, and the escape gesture (two-finger scrub) closes the pad.
struct GesturePadView: View {
    @Environment(\.dismiss) private var dismiss
    @ObservedObject private var config = KeyInput.shared.config
    @StateObject private var model = GesturePadModel()

    private var profileName: String { config.active(.gesture)?.name ?? "" }

    var body: some View {
        VStack(spacing: 0) {
            HStack {
                Text("Gesture Pad, \(profileName) profile")
                    .font(.headline)
                    .accessibilityAction(.escape) { dismiss() }
                Spacer()
                Button("Close") { dismiss() }
                    .accessibilityAction(.escape) { dismiss() }
            }
            .padding()
            GesturePadSurface(profileName: profileName, active: !model.typing,
                              onGestures: { model.run($0) }, onEscape: { dismiss() })
                .overlay {
                    VStack(spacing: 12) {
                        Text(model.gesture).font(.title)
                        Text(model.action).font(.title2)
                        if !KeyInput.shared.sessionConnected { Text("No session running.") }
                    }
                    .multilineTextAlignment(.center)
                    .foregroundStyle(.secondary)
                    .padding()
                    .allowsHitTesting(false)
                    .accessibilityHidden(true)
                }
        }
        .statusBarHidden()
        .persistentSystemOverlays(.hidden)
        .defersSystemGestures(on: .all)
        .sheet(isPresented: $model.typing) { NavigationStack { TypeTextView() } }
        .onChange(of: model.closing) { _, closing in
            if closing { dismiss() }
        }
        .onAppear {
            UIApplication.shared.isIdleTimerDisabled = true
            KeyInput.shared.padAction = { [weak model] action in
                guard let model else { return false }
                switch action.type {
                case .typeTextDialog: model.typing = true
                case .gesturePad: model.closing = true
                default: return false
                }
                return true
            }
        }
        .onDisappear {
            UIApplication.shared.isIdleTimerDisabled = false
            KeyInput.shared.padAction = nil
        }
    }
}

/// The pad's state: the last gesture and its action, shown on the pad, and requests from actions.
@MainActor
final class GesturePadModel: ObservableObject {
    @Published var gesture = ""
    @Published var action = ""
    /// The Type Text sheet is shown (the Type Text dialog action).
    @Published var typing = false
    /// The Open or close Gesture Pad action ran.
    @Published var closing = false

    /// Runs each gesture's binding and shows it. As on Android, actions aren't announced: the Linux
    /// screen reader speaks their result; profile actions announce the profile themselves.
    func run(_ ids: [String]) {
        for id in ids {
            gesture = Gestures.label(id)
            guard let a = KeyInput.shared.gesture(id) else {
                action = "No binding"
                continue
            }
            action = Self.name(a)
        }
    }

    /// The action's name: its keys without " (tap)", else its description.
    private static func name(_ a: KeyAction) -> String {
        if a.type == .keys && a.hold != .toggle { return a.keys.map(KeyCodes.name).joined(separator: "+") }
        return a.describe { KeyInput.shared.config.profile($0)?.name }
    }
}

/// The pad's touch view in SwiftUI.
struct GesturePadSurface: UIViewRepresentable {
    let profileName: String
    /// False while another view (the Type Text sheet) has the keyboard.
    let active: Bool
    let onGestures: ([String]) -> Void
    let onEscape: () -> Void

    func makeUIView(context: Context) -> GesturePadUIView {
        let v = GesturePadUIView()
        update(v)
        return v
    }

    func updateUIView(_ view: GesturePadUIView, context: Context) {
        update(view)
        if active && view.window != nil && !view.isFirstResponder { view.becomeFirstResponder() }
    }

    private func update(_ v: GesturePadUIView) {
        v.onGestures = onGestures
        v.onEscape = onEscape
        v.accessibilityValue = "\(profileName) profile"
    }

    static func dismantleUIView(_ view: GesturePadUIView, coordinator: ()) {
        view.reset()
    }
}

/// Feeds the view's touches to a GestureRecognizer and reports the gestures it recognizes. A key
/// capture view as well, so a hardware keyboard keeps sending keys to Linux while the pad is shown.
final class GesturePadUIView: KeyCaptureUIView {
    var onGestures: (([String]) -> Void)?
    var onEscape: (() -> Void)?

    private let recognizer = GestureRecognizer()
    /// Recognizer finger IDs of the touches on the view.
    private var ids: [ObjectIdentifier: Int] = [:]
    private var nextID = 0
    /// Ticks scheduled before the latest are ignored.
    private var tickGeneration = 0

    override init(frame: CGRect) {
        super.init(frame: frame)
        isMultipleTouchEnabled = true
        backgroundColor = .systemBackground
    }

    required init?(coder: NSCoder) {
        super.init(coder: coder)
        isMultipleTouchEnabled = true
    }

    override func didMoveToWindow() {
        super.didMoveToWindow()
        isAccessibilityElement = true
        accessibilityLabel = "Gesture Pad"
        accessibilityHint = "Three-finger swipe right or left: next or previous profile. Three-finger swipe down: close."
        accessibilityTraits = [.allowsDirectInteraction]
        accessibilityDirectTouchOptions = [.silentOnTouch]
        if window != nil {
            DispatchQueue.main.async { [weak self] in
                MainActor.assumeIsolated {
                    guard let self, self.window != nil else { return }
                    UIAccessibility.post(notification: .screenChanged, argument: self)
                }
            }
        } else {
            reset()
        }
    }

    override func accessibilityPerformEscape() -> Bool {
        guard let onEscape else { return false }
        onEscape()
        return true
    }

    override func touchesBegan(_ touches: Set<UITouch>, with event: UIEvent?) {
        feed(touches, event)
    }

    override func touchesMoved(_ touches: Set<UITouch>, with event: UIEvent?) {
        feed(touches, event)
    }

    override func touchesEnded(_ touches: Set<UITouch>, with event: UIEvent?) {
        feed(touches, event)
    }

    override func touchesCancelled(_ touches: Set<UITouch>, with event: UIEvent?) {
        feed(touches, event)
    }

    /// Every touch on the view, as Android's MotionEvent has every pointer. Ended and cancelled
    /// touches are up, as ACTION_UP and ACTION_CANCEL on Android.
    private func feed(_ changed: Set<UITouch>, _ event: UIEvent?) {
        let all = changed.union(event?.touches(for: self) ?? [])
        var list: [GestureTouch] = []
        var ended: [ObjectIdentifier] = []
        for t in all {
            let key = ObjectIdentifier(t)
            let id: Int
            if let known = ids[key] {
                id = known
            } else {
                nextID += 1
                id = nextID
                ids[key] = id
            }
            let up = t.phase == .ended || t.phase == .cancelled
            if up { ended.append(key) }
            let p = t.location(in: self)
            list.append(GestureTouch(id: id, x: Double(p.x), y: Double(p.y), down: !up))
        }
        list.sort { $0.id < $1.id }
        for key in ended { ids[key] = nil }
        let now = Self.ms(event?.timestamp ?? ProcessInfo.processInfo.systemUptime)
        deliver(recognizer.touch(list, now: now))
    }

    private func tick() {
        deliver(recognizer.tick(now: Self.ms(ProcessInfo.processInfo.systemUptime)))
    }

    /// Reports gestures and schedules the next tick.
    private func deliver(_ gestures: [String]) {
        if !gestures.isEmpty { onGestures?(gestures) }
        tickGeneration += 1
        guard let wake = recognizer.wakeIn(now: Self.ms(ProcessInfo.processInfo.systemUptime)) else { return }
        let generation = tickGeneration
        DispatchQueue.main.asyncAfter(deadline: .now() + .milliseconds(max(1, wake))) { [weak self] in
            MainActor.assumeIsolated {
                guard let self, self.tickGeneration == generation else { return }
                self.tick()
            }
        }
    }

    /// Forgets the touch in progress and taps waiting.
    func reset() {
        tickGeneration += 1
        recognizer.reset()
        ids.removeAll()
    }

    /// UIEvent and UITouch timestamps and systemUptime: seconds since boot.
    private static func ms(_ seconds: TimeInterval) -> Int {
        Int((seconds * 1000).rounded())
    }
}
