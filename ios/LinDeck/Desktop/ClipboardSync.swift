import Foundation
import UIKit

/// Text between the iOS clipboard and the Linux clipboard (the X CLIPBOARD selection), through
/// clipboard.py in the session, which connects to /run/lindeck/clipboard.sock, as with LinDeck's X
/// server on Android (ClipboardSync.java). Messages both ways: a 4-byte big-endian length, then UTF-8
/// text. iOS text goes to Linux when LinDeck comes to the front with a clipboard that changed.
@MainActor
final class ClipboardSync {
    static let path = "/run/lindeck/clipboard.sock"

    private var listener: ControlChannel.Stream?
    private var client: ControlChannel.Stream?
    private var buffer = Data()
    private var lastChangeCount = UIPasteboard.general.changeCount
    private var lastFromLinux: String?
    private var observer: NSObjectProtocol?

    func start(control: ControlChannel) {
        listener = control.listen(path: Self.path, user: .user, mode: 0o600) { [weak self] stream in
            Task { @MainActor in self?.accept(stream) }
        }
        observer = NotificationCenter.default.addObserver(forName: UIApplication.didBecomeActiveNotification,
                                                          object: nil, queue: .main) { [weak self] _ in
            Task { @MainActor in self?.sendIfChanged() }
        }
    }

    func stop() {
        listener?.close()
        listener = nil
        client = nil
        if let observer { NotificationCenter.default.removeObserver(observer) }
        observer = nil
    }

    private func accept(_ stream: ControlChannel.Stream) {
        client?.close()
        client = stream
        buffer.removeAll()
        stream.onData = { [weak self] data in
            Task { @MainActor in self?.receive(data) }
        }
        stream.onClose = { [weak self, weak stream] _ in
            Task { @MainActor in if self?.client === stream { self?.client = nil } }
        }
        sendIfChanged()
    }

    /// Linux copied text: it goes to the iOS clipboard.
    private func receive(_ data: Data) {
        buffer.append(data)
        while buffer.count >= 4 {
            let n = buffer.prefix(4).reduce(0) { $0 << 8 | Int($1) }
            guard buffer.count >= 4 + n else { break }
            let text = String(decoding: buffer.dropFirst(4).prefix(n), as: UTF8.self)
            buffer.removeFirst(4 + n)
            lastFromLinux = text
            UIPasteboard.general.string = text
            lastChangeCount = UIPasteboard.general.changeCount
        }
    }

    /// iOS text to Linux, when the clipboard changed since LinDeck last saw it.
    private func sendIfChanged() {
        let pasteboard = UIPasteboard.general
        guard let client, pasteboard.changeCount != lastChangeCount, pasteboard.hasStrings else { return }
        lastChangeCount = pasteboard.changeCount
        guard let text = pasteboard.string, text != lastFromLinux else { return }
        let bytes = Data(text.utf8)
        var message = withUnsafeBytes(of: UInt32(bytes.count).bigEndian) { Data($0) }
        message.append(bytes)
        client.send(message)
    }
}
