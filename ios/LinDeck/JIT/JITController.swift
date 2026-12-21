import ExtensionFoundation
import Foundation
import UIKit

#if canImport(ExtensionFoundation)
@available(iOS 26.0, *)
extension AppExtensionPoint {
    /// The point LinDeck's JIT helper (LinDeckJIT) binds to.
    @Definition
    static var lindeckJIT: AppExtensionPoint {
        Name("LinDeckJIT")
    }
}
#endif

/// Decides how the VM runs each time it starts: QEMU with TCG's JIT when JIT can be enabled, otherwise
/// QEMU with TCG's interpreter, which always works but runs slower.
///
/// JIT comes from, in order: a debugger already attached (StikDebug, Xcode); LinDeck's own JIT helper
/// (LinDeckJIT), which runs StikJIT with the pairing file over LocalDevVPN's tunnel, where the
/// installation has it (LinDeck-JITHelper.ipa); StikDebug, opened with its URL. AltStore and SideStore
/// don't install apps with an Extensions folder yet, so LinDeck.ipa has no helper and uses StikDebug.
@MainActor
final class JITController: ObservableObject {
    enum Engine { case jit, interpreter }

    /// Where the pairing file is: Documents/StikJIT/pairingFile.plist, where idevice_pair and the Files
    /// app can put it too.
    static var pairingFile: URL {
        FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("StikJIT/pairingFile.plist")
    }

    @Published private(set) var pairingFileInstalled = FileManager.default.fileExists(atPath: JITController.pairingFile.path)
    /// Interpreter only: the user turned JIT off.
    @Published var interpreterOnly = UserDefaults.standard.bool(forKey: "interpreterOnly") {
        didSet { UserDefaults.standard.set(interpreterOnly, forKey: "interpreterOnly") }
    }

    private var helper: HelperConnection?

    func refresh() {
        pairingFileInstalled = FileManager.default.fileExists(atPath: Self.pairingFile.path)
    }

    func importPairingFile(from url: URL) throws {
        let scoped = url.startAccessingSecurityScopedResource()
        defer { if scoped { url.stopAccessingSecurityScopedResource() } }
        let data = try Data(contentsOf: url)
        guard (try? PropertyListSerialization.propertyList(from: data, format: nil)) is [String: Any] else {
            throw JITError("This file is not a pairing file.")
        }
        try FileManager.default.createDirectory(at: Self.pairingFile.deletingLastPathComponent(), withIntermediateDirectories: true)
        try data.write(to: Self.pairingFile, options: [.atomic, .completeFileProtection])
        refresh()
    }

    /// The engine for the next VM start. With JIT the debugger is ready when this returns: on TXM devices
    /// StikJIT's script is attached and waits for QEMU's breakpoint, so QEMU must start right away.
    func engine(log: @escaping (String) -> Void) async -> Engine {
        if let loaded = QEMURunner.loadedInterpreter() {
            return loaded.boolValue ? .interpreter : .jit
        }
        if interpreterOnly {
            log("JIT is off in Settings: QEMU's interpreter")
            return .interpreter
        }
        if QEMURunner.traced() {
            log("JIT: a debugger is attached")
            return .jit
        }
        #if targetEnvironment(simulator)
        return .interpreter
        #else
        guard QEMURunner.hasGetTaskAllow() else {
            return fallback("LinDeck is signed without get-task-allow", log)
        }
        refresh()
        // LinDeck's own helper, where the installation has it (signers that keep Extensions/).
        var openedHelper: HelperConnection?
        if #available(iOS 26.0, *), pairingFileInstalled {
            do { openedHelper = try await HelperConnection.open(log: log) } catch { log("JIT helper: \(error.localizedDescription)") }
        }
        if #available(iOS 26.0, *), let pairing = try? Data(contentsOf: Self.pairingFile), let helper = openedHelper {
            self.helper = helper
            let txm = await helper.txmState()
            if txm < 0 {
                log("JIT: the device's TXM state is unknown")
            } else if txm == 0 && QEMURunner.jitAvailable() {
                return .jit
            } else {
                for attempt in 0..<2 {
                    guard let problem = await enable(helper, pairing: pairing, txm: txm == 1, log: log) else { return .jit }
                    log("JIT: \(problem)")
                    // The tunnel may be down: LocalDevVPN connects it, then returns to LinDeck.
                    if attempt == 0, await startLocalDevVPN(log: log) { continue }
                    break
                }
            }
        }
        // StikDebug, installed beside LinDeck: it attaches with its legacy script and returns.
        if await enableWithStikDebug(log: log) { return .jit }
        return fallback(QEMURunner.jitAvailable() ? "JIT could not be enabled" : "No way to enable JIT", log)
        #endif
    }

    /// Asks StikDebug to enable JIT for LinDeck (stikdebug://enable-jit with LinDeck's process ID and
    /// legacy.js, which answers QEMU's brk #0x69). True once the debugger is attached.
    private func enableWithStikDebug(log: (String) -> Void) async -> Bool {
        var components = URLComponents()
        components.scheme = "stikdebug"
        components.host = "enable-jit"
        components.queryItems = [
            URLQueryItem(name: "bundle-id", value: Bundle.main.bundleIdentifier ?? "net.aaronhewitt.lindeck"),
            URLQueryItem(name: "pid", value: String(getpid())),
            URLQueryItem(name: "script-name", value: "legacy.js"),
        ]
        guard let url = components.url, UIApplication.shared.canOpenURL(url) else {
            log("StikDebug is not installed")
            return false
        }
        log("Enabling JIT with StikDebug")
        guard await UIApplication.shared.open(url) else { return false }
        // StikDebug attaches and returns to LinDeck; its script then waits for QEMU's breakpoint.
        for _ in 0..<1200 {
            if QEMURunner.traced() { return true }
            try? await Task.sleep(nanoseconds: 100_000_000)
        }
        log("StikDebug did not attach")
        return false
    }

    private func fallback(_ reason: String, _ log: (String) -> Void) -> Engine {
        log("\(reason): QEMU's interpreter, slower")
        return .interpreter
    }

    /// Asks the helper to enable JIT; nil when JIT is ready, otherwise why not.
    @available(iOS 26.0, *)
    private func enable(_ helper: HelperConnection, pairing: Data, txm: Bool, log: @escaping (String) -> Void) async -> String? {
        log("Enabling JIT")
        let reply = helper.enableJIT(pid: getpid(), pairing: pairing)
        // With TXM the script stays attached until QEMU's breakpoint: ready once the debugger is attached.
        // Without TXM the debugger attaches and detaches: ready when the helper replies.
        let deadline = Date().addingTimeInterval(300)
        while Date() < deadline {
            if txm && QEMURunner.traced() { return nil }
            if let (ok, message) = reply.result {
                if ok && QEMURunner.jitAvailable() && !QEMURunner.traced() { return nil }
                return ok ? "the debugger detached without enabling JIT" : message
            }
            try? await Task.sleep(nanoseconds: 50_000_000)
        }
        return "no answer from the JIT helper"
    }

    /// Opens LocalDevVPN to connect its tunnel; true when it was opened and LinDeck is in front again.
    private func startLocalDevVPN(log: (String) -> Void) async -> Bool {
        guard let url = URL(string: "localdevvpn://enable?scheme=lindeck"),
              UIApplication.shared.canOpenURL(url) else {
            log("LocalDevVPN is not installed")
            return false
        }
        log("Connecting LocalDevVPN")
        guard await UIApplication.shared.open(url) else { return false }
        // LinDeck goes to the background while LocalDevVPN connects, and returns.
        for _ in 0..<20 where UIApplication.shared.applicationState == .active {
            try? await Task.sleep(nanoseconds: 100_000_000)
        }
        for _ in 0..<300 where UIApplication.shared.applicationState != .active {
            try? await Task.sleep(nanoseconds: 100_000_000)
        }
        try? await Task.sleep(nanoseconds: 1_000_000_000)
        return true
    }

    func resetDiskImage(log: @escaping (String) -> Void) async {
        guard #available(iOS 26.0, *) else { return }
        do {
            let helper = try await HelperConnection.open(log: log)
            let reply = helper.resetDiskImage()
            while reply.result == nil { try? await Task.sleep(nanoseconds: 50_000_000) }
            log(reply.result!.1)
        } catch {
            log(error.localizedDescription)
        }
    }
}

struct JITError: LocalizedError {
    let message: String
    init(_ message: String) { self.message = message }
    var errorDescription: String? { message }
}

/// A reply that arrives on another thread.
final class Reply: @unchecked Sendable {
    private let lock = NSLock()
    private var value: (Bool, String)?

    var result: (Bool, String)? {
        lock.lock()
        defer { lock.unlock() }
        return value
    }

    func set(_ ok: Bool, _ message: String) {
        lock.lock()
        if value == nil { value = (ok, message) }
        lock.unlock()
    }
}

/// The JIT helper's process and its XPC connection, kept while JIT is being enabled.
@available(iOS 26.0, *)
final class HelperConnection: NSObject, JITClient, @unchecked Sendable {
    private let process: AppExtensionProcess
    private let connection: NSXPCConnection
    private let logLine: (String) -> Void

    private init(process: AppExtensionProcess, connection: NSXPCConnection, log: @escaping (String) -> Void) {
        self.process = process
        self.connection = connection
        self.logLine = log
    }

    @MainActor
    static func open(log: @escaping (String) -> Void) async throws -> HelperConnection {
        let monitor = try await AppExtensionPoint.Monitor(appExtensionPoint: .lindeckJIT)
        guard let identity = monitor.identities.first else {
            let state = monitor.state
            if state.unapprovedCount > 0 || state.disabledCount > 0 {
                throw JITError("iOS has LinDeck's JIT helper switched off (\(state.unapprovedCount) not approved, \(state.disabledCount) disabled)")
            }
            throw JITError("LinDeck's JIT helper is missing from this installation")
        }
        let process = try await AppExtensionProcess(configuration: .init(appExtensionIdentity: identity))
        let connection = try process.makeXPCConnection()
        let helper = HelperConnection(process: process, connection: connection, log: log)
        connection.remoteObjectInterface = NSXPCInterface(with: JITService.self)
        connection.exportedInterface = NSXPCInterface(with: JITClient.self)
        connection.exportedObject = helper
        connection.resume()
        return helper
    }

    func log(_ line: String) {
        let logLine = self.logLine
        DispatchQueue.main.async { logLine("JIT: " + line) }
    }

    private func service(_ reply: Reply) -> JITService? {
        connection.remoteObjectProxyWithErrorHandler { error in
            reply.set(false, error.localizedDescription)
        } as? JITService
    }

    func txmState() async -> Int {
        await withCheckedContinuation { cont in
            let once = Once()
            let proxy = connection.remoteObjectProxyWithErrorHandler { _ in once.run { cont.resume(returning: -1) } } as? JITService
            guard let proxy else { once.run { cont.resume(returning: -1) }; return }
            proxy.txmState { state in once.run { cont.resume(returning: state) } }
        }
    }

    func enableJIT(pid: Int32, pairing: Data) -> Reply {
        let reply = Reply()
        guard let proxy = service(reply) else {
            reply.set(false, "No connection to the JIT helper")
            return reply
        }
        proxy.enableJIT(targetPID: pid, pairingFile: pairing) { ok, message in reply.set(ok, message) }
        return reply
    }

    func resetDiskImage() -> Reply {
        let reply = Reply()
        guard let proxy = service(reply) else {
            reply.set(false, "No connection to the JIT helper")
            return reply
        }
        proxy.resetDiskImage { ok, message in reply.set(ok, message) }
        return reply
    }

    deinit {
        connection.invalidate()
        process.invalidate()
    }
}
