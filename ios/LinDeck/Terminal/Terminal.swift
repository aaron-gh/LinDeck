import Foundation
import UIKit

/// The Terminal screen's shell, as Terminal.java on Android: an interactive root bash in the
/// installation on a pseudo-terminal (terminal-pty.py), or reading a pipe without Python
/// (terminal-rc.sh). Output is kept as lines, without escape sequences; the last line can be open (a
/// prompt or a question). Lines that start with RS (\u{1E}) are terminal-rc.sh's markers.
@MainActor
final class Terminal: ObservableObject {
    @Published private(set) var lines: [String] = []
    @Published private(set) var openLine = ""
    @Published private(set) var running = false
    /// bash waits for a command (terminal-rc.sh's prompt marker): exit status and folder.
    @Published private(set) var prompt: (status: Int, directory: String)?

    private var stream: ControlChannel.Stream?
    private var escape = 0
    private var pendingCR = false
    private var marker: String?
    private var decoder = UTF8Decoder()
    private var announced = 0

    static let maxLines = 5000

    func start(control: ControlChannel, sessionRunning: Bool) async {
        guard stream == nil else { return }
        var env: [String: String] = [:]
        if sessionRunning {
            env["DISPLAY"] = ":1"
            env["XAUTHORITY"] = "/home/user/.Xauthority"
        }
        let hasPython = await control.run(["/bin/sh", "-c", "command -v python3"]) { _ in } == 0
        var argv = ["/bin/bash", "--noediting", "--rcfile", "/run/lindeck/distro/terminal-rc.sh", "-i"]
        if hasPython { argv = ["python3", "/run/lindeck/distro/terminal-pty.py"] + argv }
        running = true
        stream = control.open(["op": "exec", "argv": argv, "user": "root", "env": env]) { s in
            s.onData = { [weak self] data in
                Task { @MainActor in self?.receive(data) }
            }
            s.onClose = { [weak self] status in
                Task { @MainActor in
                    guard let self else { return }
                    self.completeOpen()
                    self.lines.append("The shell exited (\(status)).")
                    self.running = false
                    self.stream = nil
                    self.prompt = nil
                }
            }
        }
    }

    /// A command line, or an answer to a question; the shell has echo off, so the line is shown here.
    func send(_ text: String) {
        guard let stream else { return }
        completeOpen(with: text)
        prompt = nil
        stream.send(Data((text + "\n").utf8))
    }

    /// Ctrl+C (\u{03}) or Ctrl+D (\u{04}), as on a terminal.
    func sendControl(_ byte: UInt8) {
        stream?.send(Data([byte]))
    }

    func stop() {
        stream?.close()
        stream = nil
        running = false
    }

    func clear() {
        lines.removeAll()
        announced = 0
    }

    private func receive(_ data: Data) {
        for c in decoder.decode(data) {
            if marker != nil {
                if c == "\r" { continue }
                if c == "\n" {
                    onMarker(marker!)
                    marker = nil
                } else {
                    marker!.append(c)
                }
                continue
            }
            if escape != 0 {
                skipEscape(c)
                continue
            }
            if pendingCR {
                pendingCR = false
                // A carriage return without a line end: the line is written again (progress).
                if c != "\n" { openLine = "" }
            }
            switch c {
            case "\u{1E}":
                if !openLine.isEmpty { completeOpen() }
                marker = ""
            case "\n": completeOpen()
            case "\r": pendingCR = true
            case "\u{1B}": escape = 1
            case "\u{08}": if !openLine.isEmpty { openLine.removeLast() }
            case "\t": openLine.append(c)
            default:
                if let scalar = c.unicodeScalars.first, scalar.value >= 0x20, scalar.value != 0x7F {
                    openLine.append(c)
                }
            }
        }
        announceNew()
    }

    /// Leaves out escape sequences: CSI, OSC and two- or three-character sequences.
    private func skipEscape(_ c: Character) {
        switch escape {
        case 1:
            escape = c == "[" ? 2 : c == "]" ? 3 : "()*+#%".contains(c) ? 4 : 0
        case 2:
            if let v = c.asciiValue, v >= 0x40 && v <= 0x7E { escape = 0 }
        case 3:
            if c == "\u{07}" { escape = 0 } else if c == "\u{1B}" { escape = 4 }
        default:
            escape = 0
        }
    }

    private func onMarker(_ m: String) {
        if m.hasPrefix("prompt ") {
            let parts = m.split(separator: " ", maxSplits: 2).map(String.init)
            if parts.count >= 2 {
                prompt = (Int(parts[1]) ?? 0, parts.count > 2 ? parts[2] : "")
            }
        }
    }

    private func completeOpen(with typed: String? = nil) {
        if let typed {
            lines.append(openLine + typed)
        } else if !openLine.isEmpty {
            lines.append(openLine)
        } else {
            return
        }
        openLine = ""
        if lines.count > Self.maxLines {
            let extra = lines.count - Self.maxLines
            lines.removeFirst(extra)
            announced = max(0, announced - extra)
        }
    }

    /// New output to VoiceOver, as the Android screen reader reads the Terminal screen's new lines.
    private func announceNew() {
        guard UIAccessibility.isVoiceOverRunning else {
            announced = lines.count
            return
        }
        var text = lines[min(announced, lines.count)...].joined(separator: "\n")
        if !openLine.isEmpty { text += (text.isEmpty ? "" : "\n") + openLine }
        announced = lines.count
        if !text.isEmpty {
            UIAccessibility.post(notification: .announcement, argument: text)
        }
    }
}

/// UTF-8 bytes to characters across chunk boundaries.
struct UTF8Decoder {
    private var pending = Data()

    mutating func decode(_ data: Data) -> String {
        pending.append(data)
        // Keep an incomplete sequence at the end for the next chunk.
        var end = pending.count
        var back = 0
        while back < 4 && end - back - 1 >= 0 {
            let b = pending[pending.startIndex + end - back - 1]
            if b & 0xC0 == 0x80 { back += 1; continue }
            let need = b >= 0xF0 ? 4 : b >= 0xE0 ? 3 : b >= 0xC0 ? 2 : 1
            if need > back + 1 { end -= back + 1 }
            break
        }
        let text = String(decoding: pending.prefix(end), as: UTF8.self)
        pending = Data(pending.suffix(from: pending.startIndex + end))
        return text
    }
}
