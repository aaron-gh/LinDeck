import Foundation
import UIKit

/// The key socket of the session, /run/lindeck/keys.sock, as KeyBridge.java on Android: keyinject.py
/// connects and receives 4-byte records, u8 action (1 press, 0 release), u8 0, u16 LE evdev code,
/// and text records (u8 2, u8 0, u16 LE length, UTF-8). One client at a time.
final class KeyBridge: @unchecked Sendable {
    static let path = "/run/lindeck/keys.sock"

    private let lock = NSLock()
    private var client: ControlChannel.Stream?
    private var listener: ControlChannel.Stream?

    func start(control: ControlChannel) {
        listener = control.listen(path: Self.path, user: .user, mode: 0o600) { [weak self] stream in
            guard let self else { return }
            self.lock.lock()
            let old = self.client
            self.client = stream
            self.lock.unlock()
            old?.close()
            stream.onClose = { [weak self, weak stream] _ in
                guard let self else { return }
                self.lock.lock()
                if self.client === stream { self.client = nil }
                self.lock.unlock()
            }
        }
    }

    /// True while keyinject.py is connected; keys are captured only then.
    var connected: Bool {
        lock.lock()
        defer { lock.unlock() }
        return client != nil
    }

    func key(_ code: UInt16, down: Bool) {
        var record = Data([down ? 1 : 0, 0, 0, 0])
        record[2] = UInt8(code & 0xFF)
        record[3] = UInt8(code >> 8)
        send(record)
    }

    func text(_ text: String) {
        let bytes = Data(text.utf8)
        guard !bytes.isEmpty, bytes.count <= 0xFFFF else { return }
        var record = Data([2, 0, UInt8(bytes.count & 0xFF), UInt8(bytes.count >> 8)])
        record.append(bytes)
        send(record)
    }

    private func send(_ data: Data) {
        lock.lock()
        let c = client
        lock.unlock()
        c?.send(data)
    }

    /// Wayland desktops: keys and text go to LinDeck Keyboard, the agent's uinput device (lindeck-agent's
    /// "uinput" request: the same records as keys.sock; text is typed with a US layout's keys, as
    /// VirtualSeat.type on Android), instead of keyinject.py.
    func startSeat(control: ControlChannel) {
        let stream = control.open(["op": "uinput"]) { s in
            s.onClose = { [weak self, weak s] _ in
                guard let self else { return }
                self.lock.lock()
                if self.client === s { self.client = nil }
                self.lock.unlock()
            }
        }
        lock.lock()
        let old = client
        client = stream
        lock.unlock()
        old?.close()
    }

    func stop() {
        listener?.close()
        lock.lock()
        client = nil
        lock.unlock()
    }
}

/// USB HID keyboard usages (UIKey.keyCode) to Linux evdev key codes: Linux's hid_keyboard table
/// (drivers/hid/hid-input.c).
enum HIDKeys {
    private static let table: [UInt16] = [
        0, 0, 0, 0, 30, 48, 46, 32, 18, 33, 34, 35, 23, 36, 37, 38,
        50, 49, 24, 25, 16, 19, 31, 20, 22, 47, 17, 45, 21, 44, 2, 3,
        4, 5, 6, 7, 8, 9, 10, 11, 28, 1, 14, 15, 57, 12, 13, 26,
        27, 43, 43, 39, 40, 41, 51, 52, 53, 58, 59, 60, 61, 62, 63, 64,
        65, 66, 67, 68, 87, 88, 99, 70, 119, 110, 102, 104, 111, 107, 109, 106,
        105, 108, 103, 69, 98, 55, 74, 78, 96, 79, 80, 81, 75, 76, 77, 71,
        72, 73, 82, 83, 86, 127, 116, 117, 183, 184, 185, 186, 187, 188, 189, 190,
        191, 192, 193, 194, 134, 138, 130, 132, 128, 129, 131, 137, 133, 135, 136, 113,
        115, 114, 0, 0, 0, 121, 0, 89, 93, 124, 92, 94, 95, 0, 0, 0,
        122, 123, 90, 91, 85, 0, 0, 0, 0, 0, 0, 0, 111, 0, 0, 0,
        0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
        0, 0, 0, 0, 0, 0, 179, 180, 0, 0, 0, 0, 0, 0, 0, 0,
        0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
        0, 0, 0, 0, 0, 0, 0, 0, 111, 0, 0, 0, 0, 0, 0, 0,
        29, 42, 56, 125, 97, 54, 100, 126, 164, 166, 165, 163, 161, 115, 114, 113,
        150, 158, 159, 128, 136, 177, 178, 176, 142, 152, 173, 140, 0, 0, 0, 0,
    ]

    static func evdev(_ usage: UIKeyboardHIDUsage) -> UInt16? {
        let i = usage.rawValue
        guard i >= 0, i < table.count, table[i] != 0 else { return nil }
        return table[i]
    }

    static let grave: UInt16 = 41
    static let leftMeta: UInt16 = 125
    static let rightMeta: UInt16 = 126
}
