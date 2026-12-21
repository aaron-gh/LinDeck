import Foundation
import SwiftUI

/// Installs distributions and runs the session, as SessionService.java on Android: the VM in place of
/// proot, the same scripts (/run/lindeck/distro) in the same order.
@MainActor
final class SessionController: ObservableObject {
    enum State: Equatable {
        case idle
        case working(String, Double?)
        case running
    }

    @Published private(set) var state: State = .idle
    @Published private(set) var log: [String] = []
    @Published var installation: Installation {
        didSet { UserDefaults.standard.set(installation.id, forKey: "installation") }
    }
    @Published var screenReader: String {
        didSet { UserDefaults.standard.set(screenReader, forKey: "screenReader") }
    }
    @Published var desktop: String {
        didSet { UserDefaults.standard.set(desktop, forKey: "desktop") }
    }
    @Published private(set) var keyboardToLinux = true
    /// A key binding asked for Type Text.
    @Published var showTypeText = false
    /// The Gesture Pad is shown.
    @Published var showGesturePad = false
    /// Console mode: a shell with the Fenrir screen reader (console.sh) instead of the desktop.
    @Published var console: Bool {
        didSet { UserDefaults.standard.set(console, forKey: "console") }
    }
    /// The VM runs (for the session, the Terminal, or both).
    @Published private(set) var vmRunning = false
    private var vmInstallation: Installation?
    let terminal = Terminal()
    private let clipboard = ClipboardSync()
    private let gamepads = GameControllers()
    /// The session's desktop is a Wayland display server on virtio-gpu (QEMU's VNC server shows it).
    private var waylandDesktop = false

    let keys = KeyBridge()
    let jit = JITController()
    /// The engine of the running VM, for the main screen.
    @Published private(set) var engine: JITController.Engine?
    private let audio = AudioOutput()
    private let audioInput = AudioInput()
    private var vm: VirtualMachine?
    private var job: Task<Void, Never>?
    private var sessionStream: ControlChannel.Stream?

    static let diskSize: UInt64 = 64 << 30

    init() {
        let id = UserDefaults.standard.string(forKey: "installation")
        installation = Installation.all.first { $0.id == id } ?? Installation.all[0]
        screenReader = UserDefaults.standard.string(forKey: "screenReader") ?? "linda"
        desktop = UserDefaults.standard.string(forKey: "desktop") ?? "mate"
        console = UserDefaults.standard.bool(forKey: "console")
    }

    var busy: Bool { state != .idle }

    func line(_ text: String) {
        log.append(text)
        if log.count > 2000 { log.removeFirst(log.count - 2000) }
    }

    private nonisolated func output(_ text: String) {
        Task { @MainActor in self.line(text) }
    }

    func setKeyboardToLinux(_ on: Bool) {
        keyboardToLinux = on
    }

    // MARK: - Install

    /// Installs the chosen installation from its source, or from an export (Import Installation).
    func install(fromExport archive: URL? = nil) {
        guard !busy else { return }
        let inst = installation
        job = Task {
            do {
                if vmRunning { await shutDown() }
                state = .working("Downloading \(inst.label)", 0)
                try? FileManager.default.removeItem(at: inst.folder)
                try FileManager.default.createDirectory(at: inst.folder, withIntermediateDirectories: true)
                if let archive {
                    // An export (vm/export.sh): the initramfs extracts its rootfs/.
                    state = .working("Copying the export", nil)
                    try FileManager.default.createDirectory(at: inst.downloads, withIntermediateDirectories: true)
                    let scoped = archive.startAccessingSecurityScopedResource()
                    defer { if scoped { archive.stopAccessingSecurityScopedResource() } }
                    try FileManager.default.copyItem(at: archive, to: inst.downloads.appendingPathComponent("export.tar.zst"))
                    try "export export.tar.zst\n".write(to: inst.downloads.appendingPathComponent("install.list"), atomically: true, encoding: .utf8)
                } else {
                    try await RootfsSource(installation: inst) { fraction, text in
                        Task { @MainActor in self.state = .working(text, fraction) }
                    }.download()
                }
                // The disk: a sparse file; the initramfs formats it.
                FileManager.default.createFile(atPath: inst.disk.path, contents: nil)
                let handle = try FileHandle(forWritingTo: inst.disk)
                try handle.truncate(atOffset: Self.diskSize)
                try handle.close()
                state = .working("Extracting \(inst.label)", 0)
                let control = try await boot(inst, install: true)
                let script: String? = inst.image || archive != nil ? nil
                    : inst.distribution.managed ? "/run/lindeck/distro/setup.sh" : "/run/lindeck/distro/base-setup.sh"
                if let script {
                    state = .working("Setting up \(inst.label)", nil)
                    let status = await control.run(["/bin/bash", script], env: modeEnvironment(inst, desktop: desktop)) { [weak self] line in
                        // setup.sh's steps: "@lindeck-step N STEPS TEXT", as SessionService reads them.
                        if line.hasPrefix("@lindeck-step ") {
                            let parts = line.split(separator: " ", maxSplits: 3).map(String.init)
                            if parts.count == 4, let n = Double(parts[1]), let steps = Double(parts[2]), steps > 0 {
                                Task { @MainActor in self?.state = .working(parts[3], (n - 1) / steps) }
                            }
                            return
                        }
                        self?.output(line)
                    }
                    guard status == 0 else { throw RootfsSource.Failure.message("\(script): exit status \(status)") }
                }
                try "".write(to: inst.installedMarker, atomically: true, encoding: .utf8)
                try? FileManager.default.removeItem(at: inst.downloads)
                line("\(inst.label) installed")
                await shutDown()
            } catch {
                line("Install failed: \(error.localizedDescription)")
                await shutDown()
            }
            state = .idle
        }
    }

    /// Exports the chosen installation to LinDeck's Exports folder in the Files app (vm/export.sh: a
    /// tar archive compressed with zstd, in InstallationArchive.java's layout). The session stops first.
    func exportInstallation() {
        guard !busy || state == .running else { return }
        let inst = installation
        job = Task {
            do {
                if state == .running { await shutDown() }
                state = .working("Exporting \(inst.label)", nil)
                let control = try await linux()
                let folder = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0].appendingPathComponent("Exports")
                try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
                let stamp = ISO8601DateFormatter().string(from: Date()).replacingOccurrences(of: ":", with: "-")
                let file = folder.appendingPathComponent("lindeck-\(inst.id)-\(stamp).tar.zst")
                FileManager.default.createFile(atPath: file.path, contents: nil)
                let handle = try FileHandle(forWritingTo: file)
                let manifest: [String: Any] = ["format": 1, "app": "LinDeck for iOS", "installation": inst.id, "label": inst.label,
                                               "created": Int(Date().timeIntervalSince1970 * 1000),
                                               "settings": ["session_type": console ? "console" : "desktop", "desktop": desktop,
                                                            "screen_reader": screenReader]]
                let json = String(decoding: try JSONSerialization.data(withJSONObject: manifest), as: UTF8.self)
                let written = Counter()
                let status: Int32 = await withCheckedContinuation { cont in
                    let stream = control.open(["op": "exec", "argv": ["/bin/sh", "/run/lindeck/vm/export.sh"], "user": "root",
                                               "env": ["LINDECK_EXPORT_MANIFEST": json]]) { s in
                        s.onData = { data in
                            try? handle.write(contentsOf: data)
                            let total = written.add(data.count)
                            if total % (64 << 20) < data.count {
                                Task { @MainActor in self.state = .working("Exporting \(inst.label): \(total >> 20) MB", nil) }
                            }
                        }
                        s.onClose = { cont.resume(returning: $0) }
                    }
                    stream.sendEOF()
                }
                try handle.close()
                if status == 0 {
                    line("Exported \(inst.label) to Exports/\(file.lastPathComponent), \(written.value >> 20) MB")
                } else {
                    try? FileManager.default.removeItem(at: file)
                    line("Export failed (\(status))")
                }
            } catch {
                line("Export failed: \(error.localizedDescription)")
            }
            await shutDown()
        }
    }

    /// A root script in the installation, as SessionService's runRoot on Android (Install LINDA, Build
    /// LINDA, Remove a Desktop): the VM starts when it isn't running; a running session stays.
    @Published private(set) var task: String?

    func runRoot(_ label: String, _ argv: [String]) {
        guard self.task == nil, state == .idle || state == .running else { return }
        let inst = installation
        self.task = label
        Task {
            defer { self.task = nil }
            do {
                let control = try await linux()
                line(label)
                let status = await control.run(argv, env: modeEnvironment(inst, desktop: desktop)) { [weak self] text in
                    if text.hasPrefix("@lindeck-step ") {
                        let parts = text.split(separator: " ", maxSplits: 3).map(String.init)
                        if parts.count == 4 { Task { @MainActor in self?.task = "\(label): \(parts[3])" } }
                        return
                    }
                    self?.output(text)
                }
                line(status == 0 ? "\(label): done" : "\(label): exit status \(status)")
            } catch {
                line("\(label): \(error.localizedDescription)")
            }
        }
    }

    /// Desktops installed in the chosen installation, for Remove a Desktop.
    func installedDesktops() async -> [Desktop] {
        guard let control = try? await linux() else { return [] }
        var found: [Desktop] = []
        for d in Desktop.all where await control.run(["/bin/sh", "-c", "command -v \(d.binary)"]) { _ in } == 0 {
            found.append(d)
        }
        return found
    }

    /// LINDECK_MODE: unset as under proot (agent init), gvisor with systemd (the scripts' case for
    /// systemd and namespaces that work).
    private func modeEnvironment(_ inst: Installation, desktop: String) -> [String: String] {
        var env: [String: String] = [:]
        if inst.mode == .systemd { env["LINDECK_MODE"] = "gvisor" }
        return env
    }

    // MARK: - Session

    func startSession() {
        guard !busy else { return }
        let inst = installation
        job = Task {
            do {
                guard inst.installed else { throw RootfsSource.Failure.message("Install \(inst.label) first") }
                state = .working("Starting \(inst.label)", nil)
                let control = try await linux()
                // As SessionService.startSession: first start of LinDeck's image, compatibility settings.
                let firstBoot = await control.run(["/bin/sh", "-c", "test -e /var/lib/lindeck/image-firstboot"]) { _ in }
                if firstBoot == 0 {
                    state = .working("Preparing LinDeck OS", nil)
                    _ = await control.run(["/bin/bash", "/run/lindeck/distro/image-firstboot.sh"]) { [weak self] in self?.output($0) }
                }
                _ = await control.run(["/bin/bash", "-c",
                                       "grep -q MOZ_SHM_NO_SEALS /etc/profile.d/lindeck-apps.sh 2>/dev/null || bash /run/lindeck/distro/app-compat.sh; "
                                       + "[ ! -f /opt/linda/bin/linda ] || bash /run/lindeck/distro/wrap-linda.sh"],
                                      env: modeEnvironment(inst, desktop: desktop)) { [weak self] in self?.output($0) }
                keys.start(control: control)
                // The shared folder (/sdcard): the Linux user's, as device storage is on Android.
                _ = await control.run(["/bin/sh", "-c", "mountpoint -q /sdcard && chown -R user:user /sdcard"]) { _ in }
                _ = control.start(["/bin/sh", "/run/lindeck/vm/pulse.sh"], user: .user,
                                  output: { [weak self] in self?.output("pulseaudio: " + $0) }, exited: { _ in })
                var env = modeEnvironment(inst, desktop: desktop)
                env["LINDECK_SCREEN_READER"] = screenReader
                // As Settings.desktop: LinDeck Classic in LinDeck's image, the chosen desktop elsewhere.
                let chosen = Desktop.of(inst.image ? "lindeck" : desktop)
                env["LINDECK_DESKTOP"] = chosen.id
                // As SessionService.installDesktopIfMissing: Debian, Ubuntu and Fedora get the chosen
                // desktop when it isn't installed; on the others the user installs desktops.
                if !console, inst.distribution.managed,
                   await control.run(["/bin/sh", "-c", "command -v \(chosen.binary)"]) { _ in } != 0 {
                    state = .working("Installing the desktop \(chosen.name)", nil)
                    _ = await control.run(["/bin/bash", "/run/lindeck/distro/desktops.sh", "install", chosen.id],
                                          env: modeEnvironment(inst, desktop: desktop)) { [weak self] in self?.output($0) }
                }
                // Wayland desktops: the VM's seat (udev for libinput) and LinDeck Keyboard (uinput).
                waylandDesktop = !console && chosen.wayland
                if waylandDesktop {
                    _ = await control.run(["/bin/bash", "/run/lindeck/vm/seat.sh"]) { [weak self] in self?.output($0) }
                    env["LINDECK_SEAT"] = "1"
                    keys.startSeat(control: control)
                }
                env["LINDECK_GEOMETRY"] = "1280x800"
                env["LINDECK_XKB_LAYOUT"] = ""
                env["LINDECK_STORAGE"] = "/sdcard"
                state = .working("Starting the desktop", nil)
                sessionStream = control.start(["/bin/bash", console ? "/run/lindeck/distro/console.sh" : "/run/lindeck/distro/session.sh"],
                                              user: .user, env: env,
                                              output: { [weak self] in self?.output($0) },
                                              exited: { [weak self] status in
                                                  Task { @MainActor in
                                                      self?.line("Session exited with status \(status)")
                                                      await self?.shutDown()
                                                  }
                                              })
                if !console {
                    _ = control.start(["/bin/bash", "/run/lindeck/distro/screenreader.sh", screenReader], user: .user, env: env,
                                      output: { [weak self] in self?.output("screen reader: " + $0) }, exited: { _ in })
                }
                // Clipboard sync: clipboard.py on Xvnc's display, connected to the app.
                if !console && !waylandDesktop { clipboard.start(control: control) }
                if !console && !waylandDesktop { _ = control.start(["/bin/sh", "-c", "for i in $(seq 100); do [ -S /tmp/.X11-unix/X1 ] && break; sleep 0.2; done; "
                                   + "exec python3 /run/lindeck/distro/clipboard.py"],
                                  user: .user, env: ["DISPLAY": ":1", "XAUTHORITY": "/home/user/.Xauthority"],
                                  output: { [weak self] in self?.output("clipboard: " + $0) }, exited: { _ in }) }
                gamepads.start(control: control)
                state = .running
            } catch {
                line("Session failed: \(error.localizedDescription)")
                await shutDown()
            }
        }
    }

    func stopSession() {
        Task { await shutDown() }
    }

    /// The running VM of the chosen installation, started when it isn't running: for the session and
    /// the Terminal. Sound and audio input start with it.
    func linux() async throws -> ControlChannel {
        let inst = installation
        if vmRunning, vmInstallation == inst, let control = vm?.control { return control }
        if vmRunning { await shutDown() }
        guard inst.installed else { throw RootfsSource.Failure.message("Install \(inst.label) first") }
        let control = try await boot(inst, install: false)
        vmInstallation = inst
        vmRunning = true
        if let socket = vm?.audio {
            try? audio.start(socket: socket)
            if AudioInput.enabled, await !audioInput.start(socket: socket) {
                line("Audio input: no microphone permission")
            }
        }
        return control
    }

    /// A connection to the session's display for Desktop View: Xvnc's vnc.sock (X11 desktops), or
    /// QEMU's VNC server on virtio-gpu (Wayland desktops).
    func desktopClient() -> RFBClient? {
        guard state == .running, let vm, let control = vm.control else { return nil }
        if waylandDesktop, let socket = try? UnixSocket.connect(path: vm.configuration.run.display.path, timeout: 2) {
            return RFBClient(transport: SocketTransport(socket: socket))
        }
        return RFBClient(transport: StreamTransport(control: control, path: "/run/lindeck/vnc.sock", waitMs: 5000))
    }

    /// Opens the Terminal's shell, starting the VM when it isn't running.
    func openTerminal() {
        guard !terminal.running else { return }
        Task {
            do {
                let wasIdle = state == .idle
                if wasIdle { state = .working("Starting \(installation.label)", nil) }
                let control = try await linux()
                if wasIdle { state = .idle }
                await terminal.start(control: control, sessionRunning: state == .running)
            } catch {
                line("Terminal: \(error.localizedDescription)")
                state = .idle
            }
        }
    }

    /// Starts the VM and waits for lindeck-agent.
    private func boot(_ inst: Installation, install: Bool) async throws -> ControlChannel {
        let previous = state
        state = .working("Enabling JIT", nil)
        let engine = await jit.engine { [weak self] in self?.line($0) }
        self.engine = engine
        state = previous
        var config = VMConfiguration(disk: inst.disk, install: install ? inst.downloads : nil, run: RunDirectory(),
                                     cpus: VMConfiguration.defaultCPUs, memoryMiB: VMConfiguration.defaultMemoryMiB)
        config.initMode = inst.mode
        config.interpreter = engine == .interpreter
        let machine = VirtualMachine(configuration: config)
        machine.onConsole = { [weak self] in self?.output($0) }
        machine.onProgress = { [weak self] step, steps, pct in
            Task { @MainActor in
                self?.state = .working("Extracting \(inst.label)" + (steps > 1 ? " (\(step) of \(steps))" : ""), Double(pct) / 100)
            }
        }
        machine.onExit = { [weak self] status in
            Task { @MainActor in
                self?.line("The VM ended (\(status))")
                self?.vm = nil
                self?.vmRunning = false
                self?.vmInstallation = nil
                if self?.state == .running { self?.state = .idle }
            }
        }
        vm = machine
        try await machine.start()
        guard let control = machine.control else { throw VirtualMachine.Failure.agent }
        return control
    }

    private func shutDown() async {
        keys.stop()
        audio.stop()
        audioInput.stop()
        clipboard.stop()
        gamepads.stop()
        sessionStream = nil
        terminal.stop()
        if let vm, QEMURunner.running() {
            state = .working("Stopping", nil)
            vm.powerOff()
            for _ in 0..<100 where QEMURunner.running() {
                try? await Task.sleep(nanoseconds: 100_000_000)
            }
        }
        vm = nil
        vmRunning = false
        vmInstallation = nil
        state = .idle
    }
}

/// A byte count from another thread.
final class Counter: @unchecked Sendable {
    private let lock = NSLock()
    private var total = 0
    func add(_ n: Int) -> Int { lock.lock(); total += n; let t = total; lock.unlock(); return t }
    var value: Int { lock.lock(); defer { lock.unlock() }; return total }
}
