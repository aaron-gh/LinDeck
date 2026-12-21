import Darwin
import Foundation

/// A connected Unix stream socket (QEMU's chardev sockets), with blocking reads and writes.
final class UnixSocket: @unchecked Sendable {
    let fd: Int32
    private let writeLock = NSLock()

    private init(fd: Int32) {
        self.fd = fd
        var on: Int32 = 1
        setsockopt(fd, SOL_SOCKET, SO_NOSIGPIPE, &on, socklen_t(MemoryLayout<Int32>.size))
    }

    /// Connects to path, trying again until timeout while QEMU hasn't made the socket yet.
    static func connect(path: String, timeout: TimeInterval = 10) throws -> UnixSocket {
        let deadline = Date().addingTimeInterval(timeout)
        while true {
            let fd = socket(AF_UNIX, SOCK_STREAM, 0)
            if fd < 0 { throw POSIXError(.init(rawValue: errno) ?? .EIO) }
            var addr = sockaddr_un()
            addr.sun_family = sa_family_t(AF_UNIX)
            let bytes = Array(path.utf8)
            guard bytes.count < MemoryLayout.size(ofValue: addr.sun_path) else {
                Darwin.close(fd)
                throw POSIXError(.ENAMETOOLONG)
            }
            withUnsafeMutableBytes(of: &addr.sun_path) { raw in
                raw.copyBytes(from: bytes)
                raw[bytes.count] = 0
            }
            let ok = withUnsafePointer(to: &addr) {
                $0.withMemoryRebound(to: sockaddr.self, capacity: 1) {
                    Darwin.connect(fd, $0, socklen_t(MemoryLayout<sockaddr_un>.size))
                }
            }
            if ok == 0 { return UnixSocket(fd: fd) }
            let err = errno
            Darwin.close(fd)
            if Date() > deadline { throw POSIXError(.init(rawValue: err) ?? .ECONNREFUSED) }
            Thread.sleep(forTimeInterval: 0.1)
        }
    }

    /// Reads up to count bytes; empty at the end of the stream.
    func read(max count: Int) -> Data {
        var buf = [UInt8](repeating: 0, count: count)
        while true {
            let n = Darwin.read(fd, &buf, count)
            if n > 0 { return Data(buf[0..<n]) }
            if n < 0 && errno == EINTR { continue }
            return Data()
        }
    }

    /// Reads exactly count bytes, or nil at the end of the stream.
    func readExactly(_ count: Int) -> Data? {
        var out = Data(capacity: count)
        while out.count < count {
            let chunk = read(max: count - out.count)
            if chunk.isEmpty { return nil }
            out.append(chunk)
        }
        return out
    }

    @discardableResult
    func write(_ data: Data) -> Bool {
        writeLock.lock()
        defer { writeLock.unlock() }
        return data.withUnsafeBytes { raw -> Bool in
            var offset = 0
            while offset < raw.count {
                let n = Darwin.write(fd, raw.baseAddress! + offset, raw.count - offset)
                if n < 0 {
                    if errno == EINTR { continue }
                    return false
                }
                offset += n
            }
            return true
        }
    }

    func close() {
        shutdown(fd, SHUT_RDWR)
        Darwin.close(fd)
    }
}
