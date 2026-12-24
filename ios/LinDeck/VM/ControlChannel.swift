import Foundation

/// The app's side of lindeck-agent's control port (ios/guest/agent/frame.go): streams in frames of
/// u32 LE stream ID, u8 type, u32 LE length, payload. The app's streams have odd IDs.
final class ControlChannel: @unchecked Sendable {
    enum Kind: UInt8 { case open = 1, data = 2, eof = 3, close = 4 }

    /// One stream: a command, a connection to a socket in the guest, or a listening socket.
    final class Stream: @unchecked Sendable {
        let id: UInt32
        fileprivate weak var channel: ControlChannel?
        var onData: ((Data) -> Void)?
        var onClose: ((Int32) -> Void)?
        /// For a listen stream: a connection to its socket, which the agent opened.
        var onAccept: ((Stream) -> Void)?

        fileprivate init(id: UInt32, channel: ControlChannel) {
            self.id = id
            self.channel = channel
        }

        func send(_ data: Data) { channel?.send(id, .data, data) }
        func sendEOF() { channel?.send(id, .eof) }
        func close() {
            channel?.send(id, .close, Data(count: 4))
            channel?.remove(id)
        }
    }

    private let socket: UnixSocket
    private let lock = NSLock()
    private var streams: [UInt32: Stream] = [:]
    private var nextID: UInt32 = 1
    /// The agent ended (power off) or QEMU's socket closed.
    var onDisconnect: (() -> Void)?

    init(socket: UnixSocket) {
        self.socket = socket
        let t = Thread { [weak self] in self?.readLoop() }
        t.name = "control"
        t.qualityOfService = .userInitiated
        t.start()
    }

    fileprivate func send(_ id: UInt32, _ kind: Kind, _ payload: Data = Data()) {
        var header = Data(count: 9)
        header.withUnsafeMutableBytes { raw in
            raw.storeBytes(of: id.littleEndian, toByteOffset: 0, as: UInt32.self)
            raw.storeBytes(of: kind.rawValue, toByteOffset: 4, as: UInt8.self)
            raw.storeBytes(of: UInt32(payload.count).littleEndian, toByteOffset: 5, as: UInt32.self)
        }
        socket.write(header + payload)
    }

    fileprivate func remove(_ id: UInt32) {
        lock.lock()
        streams[id] = nil
        lock.unlock()
    }

    /// Opens a stream with a request (the agent's request struct, control.go).
    func open(_ request: [String: Any], configure: (Stream) -> Void = { _ in }) -> Stream {
        lock.lock()
        let id = nextID
        nextID += 2
        let stream = Stream(id: id, channel: self)
        streams[id] = stream
        lock.unlock()
        configure(stream)
        let payload = (try? JSONSerialization.data(withJSONObject: request)) ?? Data()
        send(id, .open, payload)
        return stream
    }

    private func readLoop() {
        while let header = socket.readExactly(9) {
            let id = header.withUnsafeBytes { UInt32(littleEndian: $0.loadUnaligned(fromByteOffset: 0, as: UInt32.self)) }
            let kind = header[header.startIndex + 4]
            let length = header.withUnsafeBytes { Int(UInt32(littleEndian: $0.loadUnaligned(fromByteOffset: 5, as: UInt32.self))) }
            guard let payload = length == 0 ? Data() : socket.readExactly(length) else { break }
            lock.lock()
            let stream = streams[id]
            lock.unlock()
            switch Kind(rawValue: kind) {
            case .data:
                stream?.onData?(payload)
            case .close:
                remove(id)
                let status = payload.count == 4
                    ? payload.withUnsafeBytes { Int32(bitPattern: UInt32(littleEndian: $0.loadUnaligned(as: UInt32.self))) }
                    : 0
                stream?.onClose?(status)
            case .open:
                // The agent's stream: a connection to a socket the app listens on.
                guard let request = try? JSONSerialization.jsonObject(with: payload) as? [String: Any],
                      let listenID = request["listen"] as? NSNumber else { continue }
                lock.lock()
                let listener = streams[listenID.uint32Value]
                let accepted = Stream(id: id, channel: self)
                streams[id] = accepted
                lock.unlock()
                if let onAccept = listener?.onAccept {
                    onAccept(accepted)
                } else {
                    accepted.close()
                }
            case .eof, .none:
                break
            }
        }
        lock.lock()
        let all = Array(streams.values)
        streams.removeAll()
        lock.unlock()
        for s in all { s.onClose?(-1) }
        onDisconnect?()
    }

    // MARK: - Requests

    enum User: String { case root, user }

    /// Runs argv in the installation, as proot.run does on Android: output (standard output and error)
    /// line by line to output; the exit status, or -1 when the VM ended.
    func run(_ argv: [String], user: User = .root, env: [String: String] = [:], cwd: String? = nil,
             output: @escaping @Sendable (String) -> Void) async -> Int32 {
        await withCheckedContinuation { (cont: CheckedContinuation<Int32, Never>) in
            var request: [String: Any] = ["op": "exec", "argv": argv, "user": user.rawValue, "env": env]
            if let cwd { request["cwd"] = cwd }
            let lines = LineSplitter(output)
            let stream = open(request) { s in
                s.onData = { lines.append($0) }
                s.onClose = { status in
                    lines.flush()
                    cont.resume(returning: status)
                }
            }
            stream.sendEOF()
        }
    }

    /// Starts argv and returns its stream at once, for programs that run as long as the session.
    func start(_ argv: [String], user: User = .root, env: [String: String] = [:],
               output: @escaping @Sendable (String) -> Void, exited: @escaping @Sendable (Int32) -> Void) -> Stream {
        let lines = LineSplitter(output)
        let stream = open(["op": "exec", "argv": argv, "user": user.rawValue, "env": env]) { s in
            s.onData = { lines.append($0) }
            s.onClose = { status in
                lines.flush()
                exited(status)
            }
        }
        stream.sendEOF()
        return stream
    }

    /// Sends a signal to a started program's process group.
    func signal(_ stream: Stream, _ signal: Int32) {
        _ = open(["op": "signal", "stream": stream.id, "signal": signal])
    }

    /// A connection to a socket in the guest (Xvnc's vnc.sock), waiting up to waitMs for it.
    func connect(path: String, waitMs: Int = 0, configure: (Stream) -> Void) -> Stream {
        open(["op": "connect", "path": path, "waitMs": waitMs], configure: configure)
    }

    /// A socket in the guest whose connections come to the app (keys.sock, as KeyBridge.java's server).
    func listen(path: String, user: User = .user, mode: Int = 0o600, onAccept: @escaping (Stream) -> Void) -> Stream {
        open(["op": "listen", "path": path, "user": user.rawValue, "mode": mode]) { $0.onAccept = onAccept }
    }

    /// True when the agent answers within timeout.
    func ping(timeout: TimeInterval) async -> Bool {
        await withCheckedContinuation { (cont: CheckedContinuation<Bool, Never>) in
            let once = Once()
            _ = open(["op": "ping"]) { s in
                s.onClose = { status in once.run { cont.resume(returning: status == 0) } }
            }
            DispatchQueue.global().asyncAfter(deadline: .now() + timeout) {
                once.run { cont.resume(returning: false) }
            }
        }
    }

    func powerOff() {
        _ = open(["op": "poweroff"])
    }

    /// Closes the connection: every stream ends.
    func close() {
        socket.close()
    }
}

/// Bytes to lines of text, for command output.
final class LineSplitter: @unchecked Sendable {
    private var buffer = Data()
    private let lock = NSLock()
    private let output: @Sendable (String) -> Void

    init(_ output: @escaping @Sendable (String) -> Void) {
        self.output = output
    }

    func append(_ data: Data) {
        lock.lock()
        buffer.append(data)
        var lines: [String] = []
        while let nl = buffer.firstIndex(of: 0x0A) {
            var line = buffer[buffer.startIndex..<nl]
            if line.last == 0x0D { line = line.dropLast() }
            lines.append(String(decoding: line, as: UTF8.self))
            buffer.removeSubrange(buffer.startIndex...nl)
        }
        lock.unlock()
        lines.forEach(output)
    }

    func flush() {
        lock.lock()
        let rest = buffer
        buffer.removeAll()
        lock.unlock()
        if !rest.isEmpty { output(String(decoding: rest, as: UTF8.self)) }
    }
}

/// Runs a closure the first time only.
final class Once: @unchecked Sendable {
    private var done = false
    private let lock = NSLock()

    func run(_ body: () -> Void) {
        lock.lock()
        let first = !done
        done = true
        lock.unlock()
        if first { body() }
    }
}
