import AVFoundation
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

    @Published private(set) var state: State = .idle {
        didSet {
            // Installs and VM starts go on while LinDeck is in the background (Clash Mi, the screen off).
            if case .working = state { keepAlive.start() } else { keepAlive.stop() }
        }
    }
    private let keepAlive = KeepAlive()
    @Published private(set) var log: [String] = []
    /// The installation sessions, the Terminal and the Linux tab use (the Session tab's choice).
    @Published var installation: Installation {
        didSet {
            UserDefaults.standard.set(installation.id, forKey: "installation")
            loadInstallationSettings()
        }
    }
    // Each installation's session settings, as Settings.perDistribution on Android.
    @Published var screenReader: String = "linda" {
        didSet { save("screen_reader", screenReader) }
    }
    @Published var desktop: String = "mate" {
        didSet { save("desktop", desktop) }
    }
    /// Console mode: a shell with the Fenrir screen reader (console.sh) instead of the desktop.
    @Published var console: Bool = false {
        didSet { save("session_type", console ? "console" : "desktop") }
    }
    // App settings, as on Android's Settings and Input tabs.
    @Published var clipboardSync: Bool = UserDefaults.standard.object(forKey: "clipboard_sync") as? Bool ?? true {
        didSet { UserDefaults.standard.set(clipboardSync, forKey: "clipboard_sync") }
    }
    @Published var gamepadsEnabled: Bool = UserDefaults.standard.object(forKey: "gamepads") as? Bool ?? true {
        didSet { UserDefaults.standard.set(gamepadsEnabled, forKey: "gamepads") }
    }
    /// Keyboard layout (XKB); empty: from the Linux locale.
    @Published var xkbLayout: String = UserDefaults.standard.string(forKey: "xkb_layout") ?? "" {
        didSet { UserDefaults.standard.set(xkbLayout, forKey: "xkb_layout") }
    }
    @Published var geometry: String = UserDefaults.standard.string(forKey: "geometry") ?? "1920x1080" {
        didSet { UserDefaults.standard.set(geometry, forKey: "geometry") }
    }
    /// Desktop View's touch: DIRECT (direct pointing), TOUCHPAD, VIEW (view only).
    @Published var viewMode: String = UserDefaults.standard.string(forKey: "view_mode") ?? "DIRECT" {
        didSet { UserDefaults.standard.set(viewMode, forKey: "view_mode") }
    }
    private var loading = false

    private func save(_ key: String, _ value: String) {
        guard !loading else { return }
        UserDefaults.standard.set(value, forKey: "\(key).\(installation.id)")
    }

    private func loadInstallationSettings() {
        loading = true
        defer { loading = false }
        let d = UserDefaults.standard
        let id = installation.id
        screenReader = d.string(forKey: "screen_reader.\(id)") ?? "linda"
        desktop = d.string(forKey: "desktop.\(id)") ?? (installation.image ? "lindeck" : "mate")
        console = d.string(forKey: "session_type.\(id)") == "console"
    }

    /// The installations with a disk, LinDeck's image first.
    var installedInstallations: [Installation] { Installation.all.filter(\.installed) }

    /// The status line above the tabs, as MainActivity's on Android.
    var statusText: String {
        switch state {
        case .running: return "Session running"
        case .working(let text, let fraction):
            return fraction.map { "\(text), \(Int($0 * 100))%" } ?? text
        case .idle:
            if installedInstallations.isEmpty { return "Session stopped. No distribution installed." }
            if !installation.installed { return "Session stopped. \(installation.label) not installed." }
            return "Session stopped. \(installation.label)."
        }
    }
    @Published private(set) var keyboardToLinux = true
    /// A key binding asked for Type Text.
    @Published var showTypeText = false
    /// The Gesture Pad is shown.
    @Published var showGesturePad = false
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
        loadInstallationSettings()
        Self.logFile.append("LinDeck started")
    }

    var busy: Bool { state != .idle }

    func line(_ text: String) {
        log.append(text)
        if log.count > 2000 { log.removeFirst(log.count - 2000) }
        Self.logFile.append(text)
    }

    /// The log, also in Library/Logs/lindeck.log, which outlasts a crash and which the Mac reads
    /// (devicectl device copy from --domain-type appDataContainer).
    static let logFile = LogFile()

    private nonisolated func output(_ text: String) {
        Task { @MainActor in self.line(text) }
    }

    func setKeyboardToLinux(_ on: Bool) {
        keyboardToLinux = on
    }

    // MARK: - Install

    /// Installs inst (the chosen installation by default) from its source, or from an export (Import
    /// Installation); it becomes the chosen installation.
    func install(_ chosen: Installation? = nil, fromExport archive: URL? = nil) {
        guard !busy else { return }
        if let chosen, chosen != installation { installation = chosen }
        let inst = installation
        if let reason = relaunchReason(inst, install: true) {
            line(reason)
            return
        }
        job = Task {
            do {
                if vmRunning { await shutDown() }
                // A finished download (install.list is written last) is used again: only the disk is new.
                let downloaded = archive == nil
                    && FileManager.default.fileExists(atPath: inst.downloads.appendingPathComponent("install.list").path)
                if downloaded {
                    line("\(inst.label): using the earlier download")
                    // Downloads of the image before it was listed as an export.
                    if inst.image {
                        try "export image.tar.zst\n".write(to: inst.downloads.appendingPathComponent("install.list"), atomically: true, encoding: .utf8)
                    }
                } else {
                    state = .working("Downloading \(inst.label)", 0)
                    // This launch's VM keeps the disk and the downloads folder open: then their contents
                    // are replaced, not the files.
                    if vm == nil { try? FileManager.default.removeItem(at: inst.folder) }
                }
                try? FileManager.default.removeItem(at: inst.installedMarker)
                try FileManager.default.createDirectory(at: inst.folder, withIntermediateDirectories: true)
                if downloaded {
                } else if let archive {
                    // An export (vm/export.sh): the initramfs extracts its rootfs/.
                    state = .working("Copying the export", nil)
                    try FileManager.default.createDirectory(at: inst.downloads, withIntermediateDirectories: true)
                    FileManager.default.removeContents(of: inst.downloads)
                    let scoped = archive.startAccessingSecurityScopedResource()
                    defer { if scoped { archive.stopAccessingSecurityScopedResource() } }
                    try FileManager.default.copyItem(at: archive, to: inst.downloads.appendingPathComponent("export.tar.zst"))
                    try "export export.tar.zst\n".write(to: inst.downloads.appendingPathComponent("install.list"), atomically: true, encoding: .utf8)
                } else {
                    try await RootfsSource(installation: inst) { fraction, text in
                        Task { @MainActor in self.state = .working(text, fraction) }
                    }.download()
                }
                // The disk: a sparse file of zeros; the initramfs formats it.
                if !FileManager.default.fileExists(atPath: inst.disk.path) {
                    FileManager.default.createFile(atPath: inst.disk.path, contents: nil)
                }
                let handle = try FileHandle(forWritingTo: inst.disk)
                try handle.truncate(atOffset: 0)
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
                FileManager.default.removeContents(of: inst.downloads)
                line("\(inst.label) installed")
                // Linux runs on: the session or the Terminal starts in it.
                vmInstallation = inst
                vmRunning = true
                startAudio()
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
                env["LINDECK_GEOMETRY"] = geometry
                env["LINDECK_XKB_LAYOUT"] = xkbLayout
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
                if clipboardSync && !console && !waylandDesktop { clipboard.start(control: control) }
                if clipboardSync && !console && !waylandDesktop { _ = control.start(["/bin/sh", "-c", "for i in $(seq 100); do [ -S /tmp/.X11-unix/X1 ] && break; sleep 0.2; done; "
                                   + "exec python3 /run/lindeck/distro/clipboard.py"],
                                  user: .user, env: ["DISPLAY": ":1", "XAUTHORITY": "/home/user/.Xauthority"],
                                  output: { [weak self] in self?.output("clipboard: " + $0) }, exited: { _ in }) }
                if gamepadsEnabled { gamepads.start(control: control) }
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

    /// Restart Session: the session stops and starts again.
    func restartSession() {
        Task {
            await shutDown()
            startSession()
        }
    }

    /// Removes an installation: its disk and downloads. The files can't be recovered.
    func remove(_ inst: Installation) {
        guard !busy else { return }
        Task {
            if vm?.configuration.disk == inst.disk { await shutDown() }
            do {
                try FileManager.default.removeItem(at: inst.folder)
                line("\(inst.label) removed")
                if vm?.configuration.disk == inst.disk {
                    line("Its storage is freed when LinDeck is closed in the App Switcher.")
                }
            } catch {
                line("\(inst.label): \(error.localizedDescription)")
            }
            objectWillChange.send()
        }
    }

    /// Run as Root: the command in the chosen installation; the output goes to the Log.
    func runAsRoot(_ command: String) {
        let text = command.trimmingCharacters(in: .whitespaces)
        guard !text.isEmpty else { return }
        runRoot(text, ["/bin/sh", "-c", text])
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
        startAudio()
        return control
    }

    /// Sound and audio input of the running VM.
    private func startAudio() {
        guard let socket = vm?.audio else { return }
        try? audio.start(socket: socket)
        if AudioInput.enabled {
            Task {
                if await !audioInput.start(socket: socket) { line("Audio input: no microphone permission") }
            }
        }
    }

    /// QEMU starts once per process (its state can't be set up a second time): after the first VM,
    /// only that VM (the same disk, and an install only when it started as one) powers on again.
    func relaunchReason(_ inst: Installation, install: Bool) -> String? {
        guard QEMURunner.loadedInterpreter() != nil else { return nil }
        if let vm, vm.configuration.disk == inst.disk, !install || vm.configuration.install != nil { return nil }
        return "LinDeck starts one VM per launch. To start \(inst.label), close LinDeck in the App Switcher and open it again."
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
        if let reason = relaunchReason(inst, install: install) { throw RootfsSource.Failure.message(reason) }
        if let vm {
            try await vm.restart()
            guard let control = vm.control else { throw VirtualMachine.Failure.agent }
            return control
        }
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
                if status != 0, let text = try? String(contentsOfFile: QEMURunner.logPath(), encoding: .utf8) {
                    // QEMU's own message: the lines after its arguments.
                    for l in text.split(separator: "\n").filter({ !$0.hasPrefix("  ") }).suffix(8) {
                        self?.line("QEMU: \(l)")
                    }
                }
                self?.vm = nil
                self?.vmRunning = false
                self?.vmInstallation = nil
                if self?.state == .running { self?.state = .idle }
            }
        }
        machine.onPowerOff = { [weak self] in
            Task { @MainActor in
                guard let self, self.vmRunning else { return }
                self.line("Linux powered off")
                await self.shutDown()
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
        if let vm {
            state = .working("Stopping", nil)
            await vm.powerOff()
        }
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

/// Appends lines with their time to Library/Logs/lindeck.log; the file restarts above 2 MB.
final class LogFile: @unchecked Sendable {
    private let url: URL
    private let queue = DispatchQueue(label: "lindeck.log")
    private let formatter = ISO8601DateFormatter()

    init() {
        let dir = FileManager.default.urls(for: .libraryDirectory, in: .userDomainMask)[0].appendingPathComponent("Logs")
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        url = dir.appendingPathComponent("lindeck.log")
        formatter.formatOptions = [.withTime, .withColonSeparatorInTime, .withFractionalSeconds]
    }

    func append(_ text: String) {
        let line = "\(formatter.string(from: Date())) \(text)\n"
        queue.async { [url] in
            if let size = (try? FileManager.default.attributesOfItem(atPath: url.path))?[.size] as? Int, size > 2_000_000 {
                try? FileManager.default.removeItem(at: url)
            }
            if let handle = try? FileHandle(forWritingTo: url) {
                handle.seekToEndOfFile()
                handle.write(Data(line.utf8))
                try? handle.close()
            } else {
                try? Data(line.utf8).write(to: url)
            }
        }
    }
}

/// Keeps LinDeck running in the background while it installs or starts the VM: silent audio through the
/// audio session (background mode audio), as the session's sound does. iOS suspends an app in the
/// background otherwise, and ends it soon after.
final class KeepAlive {
    private var engine: AVAudioEngine?

    func start() {
        guard engine == nil else { return }
        let session = AVAudioSession.sharedInstance()
        try? session.setCategory(.playback, options: [.mixWithOthers])
        try? session.setActive(true)
        let e = AVAudioEngine()
        e.mainMixerNode.outputVolume = 0
        _ = e.outputNode
        do {
            try e.start()
            engine = e
        } catch {
            engine = nil
        }
    }

    func stop() {
        engine?.stop()
        engine = nil
    }
}
