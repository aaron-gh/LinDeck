import Foundation

/// Bytes to and from an RFB server: Xvnc's vnc.sock through lindeck-agent, or QEMU's own VNC socket
/// (the virtio-gpu display of Wayland desktops).
protocol ByteTransport: AnyObject, Sendable {
    /// Blocks for at least one byte; empty at the end.
    func receive() -> Data
    func send(_ data: Data)
    func close()
}

/// An agent stream as a blocking byte source.
final class StreamTransport: ByteTransport, @unchecked Sendable {
    private let condition = NSCondition()
    private var buffer = Data()
    private var ended = false
    private(set) var stream: ControlChannel.Stream?

    /// Connects to path in the guest, waiting for it up to waitMs.
    init(control: ControlChannel, path: String, waitMs: Int) {
        stream = control.connect(path: path, waitMs: waitMs) { s in
            s.onData = { [weak self] data in self?.append(data) }
            s.onClose = { [weak self] _ in self?.end() }
        }
    }

    private func append(_ data: Data) {
        condition.lock()
        buffer.append(data)
        condition.signal()
        condition.unlock()
    }

    private func end() {
        condition.lock()
        ended = true
        condition.broadcast()
        condition.unlock()
    }

    func receive() -> Data {
        condition.lock()
        defer { condition.unlock() }
        while buffer.isEmpty && !ended { condition.wait() }
        let out = buffer
        buffer.removeAll()
        return out
    }

    func send(_ data: Data) { stream?.send(data) }

    func close() {
        stream?.close()
        end()
    }
}

/// A Unix socket (QEMU's VNC server) as a byte transport.
final class SocketTransport: ByteTransport, @unchecked Sendable {
    let socket: UnixSocket
    init(socket: UnixSocket) { self.socket = socket }
    func receive() -> Data { socket.read(max: 65536) }
    func send(_ data: Data) { socket.write(data) }
    func close() { socket.close() }
}

/// Minimal RFB 3.8 client, as RfbClient.java: no authentication (the sockets are private), 32-bit
/// pixels, Raw, CopyRect and DesktopSize encodings, pointer events. Keys go through keys.sock.
final class RFBClient: @unchecked Sendable {
    enum Failure: Error { case closed, protocolError(String) }

    private let transport: ByteTransport
    private var input = Data()
    private let lock = NSLock()
    /// BGRA pixels (0x00RRGGBB little endian), width × height.
    private(set) var pixels: [UInt32] = []
    private(set) var width = 0
    private(set) var height = 0
    var onUpdate: (() -> Void)?
    var onResize: ((Int, Int) -> Void)?
    var onClosed: ((String) -> Void)?
    private var running = true

    init(transport: ByteTransport) {
        self.transport = transport
    }

    func start() {
        let t = Thread { [weak self] in self?.run() }
        t.name = "rfb"
        t.qualityOfService = .userInitiated
        t.start()
    }

    func stop() {
        running = false
        transport.close()
    }

    /// Copies the framebuffer under the lock.
    func withPixels<T>(_ body: (UnsafeBufferPointer<UInt32>, Int, Int) -> T) -> T {
        lock.lock()
        defer { lock.unlock() }
        return pixels.withUnsafeBufferPointer { body($0, width, height) }
    }

    /// RFB button mask: 1 left, 2 middle, 4 right, 8 wheel up, 16 wheel down.
    func pointer(mask: UInt8, x: Int, y: Int) {
        var m = Data([5, mask])
        m.append(be16(max(0, min(width - 1, x))))
        m.append(be16(max(0, min(height - 1, y))))
        transport.send(m)
    }

    // MARK: - Reading

    private func read(_ n: Int) throws -> Data {
        while input.count < n {
            let chunk = transport.receive()
            if chunk.isEmpty { throw Failure.closed }
            input.append(chunk)
        }
        let out = input.prefix(n)
        input.removeFirst(n)
        return Data(out)
    }

    private func u8() throws -> Int { Int(try read(1)[0]) }
    private func u16() throws -> Int { let d = try read(2); return Int(d[d.startIndex]) << 8 | Int(d[d.startIndex + 1]) }
    private func u32() throws -> UInt32 { try read(4).reduce(0) { $0 << 8 | UInt32($1) } }
    private func be16(_ v: Int) -> Data { Data([UInt8(v >> 8 & 0xFF), UInt8(v & 0xFF)]) }
    private func be32(_ v: Int32) -> Data { withUnsafeBytes(of: v.bigEndian) { Data($0) } }

    private func run() {
        var reason = "closed"
        do {
            try handshake()
            requestUpdate(incremental: false)
            while running { try readMessage() }
        } catch Failure.protocolError(let message) {
            reason = message
        } catch {
            reason = "closed"
        }
        running = false
        onClosed?(reason)
    }

    private func handshake() throws {
        _ = try read(12)
        transport.send(Data("RFB 003.008\n".utf8))
        let types = try u8()
        if types == 0 { throw Failure.protocolError(try reasonText()) }
        var none = false
        for _ in 0..<types where try u8() == 1 { none = true }
        guard none else { throw Failure.protocolError("the VNC server requires authentication") }
        transport.send(Data([1]))
        if try u32() != 0 { throw Failure.protocolError(try reasonText()) }
        transport.send(Data([1])) // shared
        let w = try u16(), h = try u16()
        _ = try read(16)
        _ = try read(Int(try u32()))
        resize(w, h)
        // 32 bpp, depth 24, little endian, true colour, 0x00RRGGBB.
        transport.send(Data([0, 0, 0, 0, 32, 24, 0, 1, 0, 255, 0, 255, 0, 255, 16, 8, 0, 0, 0, 0]))
        var enc = Data([2, 0])
        enc.append(be16(3))
        enc.append(be32(1))     // CopyRect
        enc.append(be32(0))     // Raw
        enc.append(be32(-223))  // DesktopSize
        transport.send(enc)
    }

    private func reasonText() throws -> String {
        String(decoding: try read(Int(try u32())), as: UTF8.self)
    }

    private func requestUpdate(incremental: Bool) {
        var m = Data([3, incremental ? 1 : 0])
        m.append(be16(0)); m.append(be16(0)); m.append(be16(width)); m.append(be16(height))
        transport.send(m)
    }

    private func readMessage() throws {
        switch try u8() {
        case 0:
            _ = try read(1)
            let rects = try u16()
            for _ in 0..<rects { try readRect() }
            onUpdate?()
            requestUpdate(incremental: true)
        case 1:
            _ = try read(3)
            _ = try read(try u16() * 6)
        case 2:
            break
        case 3:
            _ = try read(3)
            _ = try read(Int(Int32(bitPattern: try u32()).magnitude))
        case let t:
            throw Failure.protocolError("unknown VNC message \(t)")
        }
    }

    private func readRect() throws {
        let x = try u16(), y = try u16(), w = try u16(), h = try u16()
        let enc = Int32(bitPattern: try u32())
        switch enc {
        case 0:
            for r in 0..<h {
                let row = try read(w * 4)
                lock.lock()
                if y + r < height {
                    row.withUnsafeBytes { raw in
                        let src = raw.bindMemory(to: UInt32.self)
                        let base = (y + r) * width + x
                        for c in 0..<min(w, width - x) { pixels[base + c] = UInt32(littleEndian: src[c]) | 0xFF00_0000 }
                    }
                }
                lock.unlock()
            }
        case 1:
            let sx = try u16(), sy = try u16()
            lock.lock()
            var tmp = [UInt32](repeating: 0, count: w * h)
            for r in 0..<h { for c in 0..<w { tmp[r * w + c] = pixels[(sy + r) * width + sx + c] } }
            for r in 0..<h { for c in 0..<w { pixels[(y + r) * width + x + c] = tmp[r * w + c] } }
            lock.unlock()
        case -223:
            resize(w, h)
        default:
            throw Failure.protocolError("unexpected VNC encoding \(enc)")
        }
    }

    private func resize(_ w: Int, _ h: Int) {
        lock.lock()
        width = w
        height = h
        pixels = [UInt32](repeating: 0xFF00_0000, count: w * h)
        lock.unlock()
        onResize?(w, h)
    }
}
