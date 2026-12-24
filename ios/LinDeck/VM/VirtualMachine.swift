import Foundation

/// An installation's VM: QEMU in this process (QEMURunner), its console (the kernel's and the
/// initramfs's messages, install progress), and lindeck-agent's control and audio ports.
final class VirtualMachine: @unchecked Sendable {
    enum Failure: LocalizedError {
        case qemu(String), agent, install(String)

        var errorDescription: String? {
            switch self {
            case .qemu(let message): return "QEMU: \(message)"
            case .agent: return "The VM did not start (no answer from lindeck-agent)."
            case .install(let message): return "Installation failed: \(message)"
            }
        }
    }

    let configuration: VMConfiguration
    private(set) var control: ControlChannel?
    private(set) var audio: UnixSocket?
    private var monitor: QMPClient?
    /// Console lines: the kernel's and the initramfs's messages.
    var onConsole: (@Sendable (String) -> Void)?
    /// Install progress: step, steps, percent.
    var onProgress: (@Sendable (Int, Int, Int) -> Void)?
    /// QEMU ended (an error; the guest's power off pauses it): QEMU can't start again in this process.
    var onExit: (@Sendable (Int32) -> Void)?
    /// The guest powered off or rebooted by itself (from Linux): the agent's connections are closed.
    var onPowerOff: (@Sendable () -> Void)?
    private var installFailure: String?
    private let lock = NSLock()
    private var on = false

    init(configuration: VMConfiguration) {
        self.configuration = configuration
    }

    /// Starts QEMU and waits for lindeck-agent; with an install folder, the initramfs extracts the
    /// installation first, which takes minutes.
    func start() async throws {
        onConsole?("QEMU: \(configuration.interpreter ? "interpreter" : "JIT"), CS_DEBUGGED \(QEMURunner.jitAvailable()), P_TRACED \(QEMURunner.traced())")
        do {
            try QEMURunner.start(withArguments: configuration.arguments, environment: [:],
                                 interpreter: configuration.interpreter) { [weak self] status in
                self?.onExit?(status)
            }
        } catch {
            throw Failure.qemu(error.localizedDescription)
        }
        let run = configuration.run
        startConsole(try UnixSocket.connect(path: run.console.path))
        let monitor = try QMPClient(path: run.monitor.path)
        monitor.onEvent = { [weak self] event, data in
            // A power off or reboot from Linux; the app's own power off is already marked.
            guard let self, event == "SHUTDOWN" || (event == "RESET" && data["guest"] as? Bool == true) else { return }
            if self.markOff() { self.onPowerOff?() }
        }
        self.monitor = monitor
        try await attach()
    }

    /// Powers the guest on again after a power off: a reset of the same VM (the same disk and kernel
    /// command line).
    func restart() async throws {
        guard let monitor, QEMURunner.running() else { throw Failure.qemu("QEMU is not running.") }
        installFailure = nil
        await monitor.execute("system_reset")
        await monitor.execute("cont")
        try await attach()
    }

    /// Connects to lindeck-agent's ports and waits until it answers.
    private func attach() async throws {
        let run = configuration.run
        audio = try UnixSocket.connect(path: run.audio.path)
        let control = ControlChannel(socket: try UnixSocket.connect(path: run.control.path))
        self.control = control
        setOn(true)
        let timeout: TimeInterval = configuration.install != nil ? 3 * 3600 : 600
        let deadline = Date().addingTimeInterval(timeout)
        // Until the agent answers, or the guest powers off (the initramfs after a failure).
        while Date() < deadline && QEMURunner.running() && isOn {
            if let installFailure { throw Failure.install(installFailure) }
            if await control.ping(timeout: 3) { return }
        }
        if let installFailure { throw Failure.install(installFailure) }
        throw Failure.agent
    }

    private func setOn(_ value: Bool) {
        _ = markOn(value)
    }

    private var isOn: Bool {
        lock.lock()
        defer { lock.unlock() }
        return on
    }

    /// Sets on; returns the earlier value.
    private func markOn(_ value: Bool) -> Bool {
        lock.lock()
        defer { lock.unlock() }
        let was = on
        on = value
        return was
    }

    /// Marks the guest off and closes the agent's ports; false when it was off already.
    private func markOff() -> Bool {
        lock.lock()
        let was = on
        on = false
        let control = self.control, audio = self.audio
        self.control = nil
        self.audio = nil
        lock.unlock()
        audio?.close()
        control?.close()
        return was
    }

    private func startConsole(_ socket: UnixSocket) {
        let lines = LineSplitter { [weak self] line in
            guard let self else { return }
            if line.hasPrefix("lindeck: progress ") {
                let parts = line.split(separator: " ").compactMap { Int($0) }
                if parts.count == 3 { self.onProgress?(parts[0], parts[1], parts[2]) }
                return
            }
            if line.hasPrefix("lindeck: failed ") {
                self.installFailure = String(line.dropFirst("lindeck: failed ".count))
            }
            self.onConsole?(line)
        }
        let t = Thread {
            while true {
                let data = socket.read(max: 4096)
                if data.isEmpty { break }
                lines.append(data)
            }
            lines.flush()
        }
        t.name = "console"
        t.start()
    }

    /// Ends every program and powers the guest off. QEMU stays, paused, for restart().
    func powerOff() async {
        guard let monitor, QEMURunner.running() else { return }
        // The SHUTDOWN event that follows is the app's own.
        let wasOn = markOn(false)
        guard wasOn else { return }
        control?.powerOff()
        for _ in 0..<100 {
            if await monitor.status() == "shutdown" { break }
            try? await Task.sleep(nanoseconds: 100_000_000)
        }
        await monitor.execute("stop")
        _ = markOff()
    }
}
