import Foundation

/// The JIT helper extension's service (LinDeckJIT), which LinDeck calls over XPC. The helper runs
/// StikJIT in a process of its own: a process can't be the debugger of itself.
@objc(LinDeckJITService)
protocol JITService {
    /// Whether the device has TXM: 1 yes, 0 no, -1 unknown.
    func txmState(reply: @escaping (Int) -> Void)

    /// Attaches the debugger to targetPID over the device's RSD tunnel (the loopback VPN: Clash Mi) with the
    /// pairing file, and enables JIT: with TXM, StikJIT's legacy script prepares the executable region
    /// QEMU asks for (brk #0x69) and detaches; without TXM, attaching and detaching is enough. Replies
    /// when the debugger has detached, or failed.
    func enableJIT(targetPID: Int32, pairingFile: Data, reply: @escaping (Bool, String) -> Void)

    /// Removes the cached Developer Disk Image, which the next enableJIT downloads again.
    func resetDiskImage(reply: @escaping (Bool, String) -> Void)
}

/// LinDeck's side, which the helper calls: progress lines.
@objc(LinDeckJITClient)
protocol JITClient {
    func log(_ line: String)
}

enum JITExtension {
    /// The extension point LinDeck defines and the helper binds to.
    static let pointName = "LinDeckJIT"
}
