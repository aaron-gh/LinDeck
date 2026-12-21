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
    /// Console lines: the kernel's and the initramfs's messages.
    var onConsole: (@Sendable (String) -> Void)?
    /// Install progress: step, steps, percent.
    var onProgress: (@Sendable (Int, Int, Int) -> Void)?
    /// QEMU ended: 0 when the guest powered off.
    var onExit: (@Sendable (Int32) -> Void)?
    private var installFailure: String?

    init(configuration: VMConfiguration) {
        self.configuration = configuration
    }

    /// Starts QEMU and waits for lindeck-agent; with an install folder, the initramfs extracts the
    /// installation first, which takes minutes.
    func start() async throws {
        do {
            try QEMURunner.start(withArguments: configuration.arguments, environment: [:],
                                 interpreter: configuration.interpreter) { [weak self] status in
                self?.onExit?(status)
            }
        } catch {
            throw Failure.qemu(error.localizedDescription)
        }
        let run = configuration.run
        let console = try UnixSocket.connect(path: run.console.path)
        startConsole(console)
        audio = try UnixSocket.connect(path: run.audio.path)
        let control = ControlChannel(socket: try UnixSocket.connect(path: run.control.path))
        self.control = control
        let timeout: TimeInterval = configuration.install != nil ? 3 * 3600 : 600
        let deadline = Date().addingTimeInterval(timeout)
        while Date() < deadline && QEMURunner.running() {
            if let installFailure { throw Failure.install(installFailure) }
            if await control.ping(timeout: 3) { return }
        }
        if let installFailure { throw Failure.install(installFailure) }
        throw Failure.agent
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

    /// Ends every program and powers the guest off; QEMU exits.
    func powerOff() {
        control?.powerOff()
    }
}
