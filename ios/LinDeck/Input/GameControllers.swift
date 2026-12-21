import Foundation
import GameController

/// Game controllers connected to the phone, as Linux Xbox 360 controllers (lindeck-agent's
/// "gamepad": a uinput device each), as Gamepads.java on Android, for SDL games and Wine.
@MainActor
final class GameControllers {
    private var control: ControlChannel?
    private var pads: [ObjectIdentifier: ControlChannel.Stream] = [:]
    private var observers: [NSObjectProtocol] = []

    // Linux input event codes.
    private nonisolated static let evSyn: UInt16 = 0, evKey: UInt16 = 1, evAbs: UInt16 = 3
    private nonisolated static let btnA: UInt16 = 0x130, btnB: UInt16 = 0x131, btnX: UInt16 = 0x133, btnY: UInt16 = 0x134
    private nonisolated static let btnTL: UInt16 = 0x136, btnTR: UInt16 = 0x137, btnSelect: UInt16 = 0x13a, btnStart: UInt16 = 0x13b
    private nonisolated static let btnMode: UInt16 = 0x13c, btnThumbL: UInt16 = 0x13d, btnThumbR: UInt16 = 0x13e
    private nonisolated static let absX: UInt16 = 0, absY: UInt16 = 1, absZ: UInt16 = 2, absRX: UInt16 = 3, absRY: UInt16 = 4
    private nonisolated static let absRZ: UInt16 = 5, absHat0X: UInt16 = 0x10, absHat0Y: UInt16 = 0x11

    func start(control: ControlChannel) {
        self.control = control
        GCController.shouldMonitorBackgroundEvents = true
        for c in GCController.controllers() { attach(c) }
        observers.append(NotificationCenter.default.addObserver(forName: .GCControllerDidConnect, object: nil, queue: .main) { [weak self] n in
            // Delivered on the main queue.
            nonisolated(unsafe) let c = n.object as? GCController
            MainActor.assumeIsolated { if let c { self?.attach(c) } }
        })
        observers.append(NotificationCenter.default.addObserver(forName: .GCControllerDidDisconnect, object: nil, queue: .main) { [weak self] n in
            nonisolated(unsafe) let c = n.object as? GCController
            MainActor.assumeIsolated { if let c { self?.detach(c) } }
        })
    }

    func stop() {
        observers.forEach(NotificationCenter.default.removeObserver)
        observers.removeAll()
        for c in GCController.controllers() { c.extendedGamepad?.valueChangedHandler = nil }
        pads.values.forEach { $0.close() }
        pads.removeAll()
        control = nil
    }

    private func attach(_ controller: GCController) {
        guard let control, let pad = controller.extendedGamepad, pads[ObjectIdentifier(controller)] == nil else { return }
        let stream = control.open(["op": "gamepad"])
        pads[ObjectIdentifier(controller)] = stream
        pad.valueChangedHandler = { pad, _ in
            stream.send(Self.state(pad))
        }
    }

    private func detach(_ controller: GCController) {
        controller.extendedGamepad?.valueChangedHandler = nil
        pads.removeValue(forKey: ObjectIdentifier(controller))?.close()
    }

    /// The whole controller state as events, then a sync; the kernel drops values that didn't change.
    private nonisolated static func state(_ pad: GCExtendedGamepad) -> Data {
        var d = Data()
        func event(_ type: UInt16, _ code: UInt16, _ value: Int32) {
            withUnsafeBytes(of: type.littleEndian) { d.append(contentsOf: $0) }
            withUnsafeBytes(of: code.littleEndian) { d.append(contentsOf: $0) }
            withUnsafeBytes(of: value.littleEndian) { d.append(contentsOf: $0) }
        }
        func button(_ code: UInt16, _ b: GCControllerButtonInput?) { event(evKey, code, b?.isPressed == true ? 1 : 0) }
        func stick(_ v: Float) -> Int32 { Int32(max(-32768, min(32767, v * 32767))) }
        button(btnA, pad.buttonA)
        button(btnB, pad.buttonB)
        button(btnX, pad.buttonX)
        button(btnY, pad.buttonY)
        button(btnTL, pad.leftShoulder)
        button(btnTR, pad.rightShoulder)
        button(btnSelect, pad.buttonOptions)
        button(btnStart, pad.buttonMenu)
        button(btnMode, pad.buttonHome)
        button(btnThumbL, pad.leftThumbstickButton)
        button(btnThumbR, pad.rightThumbstickButton)
        // Linux's Y axes point down.
        event(evAbs, absX, stick(pad.leftThumbstick.xAxis.value))
        event(evAbs, absY, stick(-pad.leftThumbstick.yAxis.value))
        event(evAbs, absRX, stick(pad.rightThumbstick.xAxis.value))
        event(evAbs, absRY, stick(-pad.rightThumbstick.yAxis.value))
        event(evAbs, absZ, Int32(pad.leftTrigger.value * 255))
        event(evAbs, absRZ, Int32(pad.rightTrigger.value * 255))
        let dx = pad.dpad.right.isPressed ? 1 : pad.dpad.left.isPressed ? -1 : 0
        let dy = pad.dpad.down.isPressed ? 1 : pad.dpad.up.isPressed ? -1 : 0
        event(evAbs, absHat0X, Int32(dx))
        event(evAbs, absHat0Y, Int32(dy))
        event(evSyn, 0, 0)
        return d
    }
}
