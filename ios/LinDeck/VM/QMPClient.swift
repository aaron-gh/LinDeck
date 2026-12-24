import Foundation

/// QEMU's monitor (QMP) on a Unix socket: commands with their answers, and events. QEMU can start once
/// per process, so the app powers the guest off and on again (system_reset, cont) through it.
final class QMPClient: @unchecked Sendable {
    private let socket: UnixSocket
    private let lock = NSLock()
    private var waiting: [(([String: Any]?) -> Void)] = []
    private var closed = false
    /// An event's name and data, on the QMP thread.
    var onEvent: ((String, [String: Any]) -> Void)?

    /// Connects, reads QEMU's greeting and enters command mode.
    init(path: String) throws {
        socket = try UnixSocket.connect(path: path)
        var buffer = Data()
        func nextObject() throws -> [String: Any] {
            while true {
                if let nl = buffer.firstIndex(of: 0x0A) {
                    let line = buffer[buffer.startIndex..<nl]
                    buffer.removeSubrange(buffer.startIndex...nl)
                    if let object = try? JSONSerialization.jsonObject(with: line) as? [String: Any] { return object }
                    continue
                }
                let chunk = socket.read(max: 4096)
                if chunk.isEmpty { throw POSIXError(.ECONNRESET) }
                buffer.append(chunk)
            }
        }
        guard try nextObject()["QMP"] != nil else { throw POSIXError(.EPROTO) }
        socket.write(Data(#"{"execute":"qmp_capabilities"}"#.utf8) + Data([0x0A]))
        while true {
            let answer = try nextObject()
            if answer["return"] != nil { break }
            if answer["error"] != nil { throw POSIXError(.EPROTO) }
        }
        let rest = buffer
        let t = Thread { [weak self] in self?.readLoop(rest) }
        t.name = "qmp"
        t.start()
    }

    /// Runs a command; nil when QEMU answered with an error or the socket closed.
    @discardableResult
    func execute(_ command: String, _ arguments: [String: Any]? = nil) async -> [String: Any]? {
        var request: [String: Any] = ["execute": command]
        if let arguments { request["arguments"] = arguments }
        let data = (try? JSONSerialization.data(withJSONObject: request)) ?? Data()
        let reply: Reply = await withCheckedContinuation { cont in
            lock.lock()
            if closed {
                lock.unlock()
                cont.resume(returning: Reply(object: nil))
                return
            }
            waiting.append { cont.resume(returning: Reply(object: $0)) }
            socket.write(data + Data([0x0A]))
            lock.unlock()
        }
        return reply.object
    }

    private struct Reply: @unchecked Sendable {
        let object: [String: Any]?
    }

    /// The VM's run state (query-status): "running", "paused", "shutdown"…
    func status() async -> String? {
        (await execute("query-status"))?["return"].flatMap { ($0 as? [String: Any])?["status"] as? String }
    }

    private func readLoop(_ initial: Data) {
        var buffer = initial
        while true {
            while let nl = buffer.firstIndex(of: 0x0A) {
                let line = buffer[buffer.startIndex..<nl]
                buffer.removeSubrange(buffer.startIndex...nl)
                guard let object = try? JSONSerialization.jsonObject(with: line) as? [String: Any] else { continue }
                if let event = object["event"] as? String {
                    onEvent?(event, object["data"] as? [String: Any] ?? [:])
                } else if object["return"] != nil || object["error"] != nil {
                    lock.lock()
                    let reply = waiting.isEmpty ? nil : waiting.removeFirst()
                    lock.unlock()
                    reply?(object["error"] == nil ? object : nil)
                }
            }
            let chunk = socket.read(max: 4096)
            if chunk.isEmpty { break }
            buffer.append(chunk)
        }
        lock.lock()
        closed = true
        let pending = waiting
        waiting.removeAll()
        lock.unlock()
        for reply in pending { reply(nil) }
    }
}
