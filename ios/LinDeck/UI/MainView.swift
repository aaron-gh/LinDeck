import SwiftUI
import UIKit

/// The main screen, as MainActivity on Android: the status line, then the tabs Session, Settings,
/// Input, Linux, Distributions, App and Log.
struct MainView: View {
    @EnvironmentObject private var session: SessionController
    @AppStorage("tab") private var tab = Tab.session
    @AppStorage("welcomeShown") private var welcomeShown = false
    @State private var showWelcome = false

    enum Tab: Int, CaseIterable, Identifiable {
        case session, settings, input, linux, distributions, app, log
        var id: Int { rawValue }
        var title: String {
            switch self {
            case .session: return "Session"
            case .settings: return "Settings"
            case .input: return "Input"
            case .linux: return "Linux"
            case .distributions: return "Distributions"
            case .app: return "App"
            case .log: return "Log"
            }
        }
    }

    var body: some View {
        NavigationStack {
            VStack(spacing: 0) {
                StatusLine()
                TabRow(selection: $tab)
                Divider()
                page
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
            }
            .navigationTitle("LinDeck")
            .navigationBarTitleDisplayMode(.inline)
            .sheet(isPresented: $session.showTypeText) { NavigationStack { TypeTextView() } }
            .fullScreenCover(isPresented: $session.showGesturePad) { GesturePadView() }
            .fullScreenCover(isPresented: $showWelcome) {
                WelcomeView { welcomeShown = true; showWelcome = false }
            }
            .onAppear { if !welcomeShown { showWelcome = true } }
            .environment(\.openWelcome, { showWelcome = true })
        }
    }

    @ViewBuilder private var page: some View {
        switch tab {
        case .session: SessionPage()
        case .settings: SettingsPage()
        case .input: InputPage()
        case .linux: LinuxPage()
        case .distributions: DistributionsPage()
        case .app: AppPage()
        case .log: LogPage()
        }
    }
}

private struct OpenWelcomeKey: EnvironmentKey {
    static let defaultValue: @MainActor @Sendable () -> Void = {}
}

extension EnvironmentValues {
    var openWelcome: @MainActor @Sendable () -> Void {
        get { self[OpenWelcomeKey.self] }
        set { self[OpenWelcomeKey.self] = newValue }
    }
}

/// The status line: the session's state, or the task in progress with its progress bar.
struct StatusLine: View {
    @EnvironmentObject private var session: SessionController

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            Text(session.statusText)
                .font(.headline)
                .frame(maxWidth: .infinity, alignment: .leading)
            if case .working(_, let fraction) = session.state {
                if let fraction { ProgressView(value: fraction).accessibilityHidden(true) } else { ProgressView().accessibilityHidden(true) }
            } else if let task = session.task {
                Text(task).font(.subheadline)
                ProgressView().accessibilityHidden(true)
            }
        }
        .padding(.horizontal)
        .padding(.vertical, 8)
        .accessibilityElement(children: .combine)
        .accessibilityAddTraits(.updatesFrequently)
    }
}

/// The tabs, in a row that scrolls, as Android's TabLayout: VoiceOver reads them as tabs.
struct TabRow: View {
    @Binding var selection: MainView.Tab

    var body: some View {
        ScrollViewReader { proxy in
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 0) {
                    ForEach(MainView.Tab.allCases) { t in
                        Button {
                            selection = t
                        } label: {
                            Text(t.title)
                                .font(.subheadline.weight(selection == t ? .semibold : .regular))
                                .padding(.horizontal, 14)
                                .padding(.vertical, 10)
                                .overlay(alignment: .bottom) {
                                    Rectangle().frame(height: 2).opacity(selection == t ? 1 : 0)
                                }
                        }
                        .buttonStyle(.plain)
                        .accessibilityAddTraits(selection == t ? .isSelected : [])
                        .id(t)
                    }
                }
            }
            .onChange(of: selection) { withAnimation { proxy.scrollTo(selection, anchor: .center) } }
        }
        .accessibilityElement(children: .contain)
        .accessibilityAddTraits(.isTabBar)
    }
}

/// A help text under a control, as Android's hint paragraphs.
struct Hint: View {
    let text: String
    init(_ text: String) { self.text = text }
    var body: some View { Text(text).font(.footnote).foregroundStyle(.secondary) }
}

// MARK: - Session

struct SessionPage: View {
    @EnvironmentObject private var session: SessionController
    @ObservedObject private var keys = KeyInput.shared

    private var idle: Bool { session.state == .idle }
    private var running: Bool { session.state == .running }

    var body: some View {
        Form {
            Section {
                Button(idle ? "Start Session" : running ? "Stop Session" : "Cancel") {
                    if idle { session.startSession() } else { session.stopSession() }
                }
                .disabled(idle && !session.installation.installed)
                if running {
                    Button("Restart Session") { session.restartSession() }
                }
            }
            if session.installedInstallations.count > 1 {
                Section("Distribution") {
                    Picker("Distribution", selection: $session.installation) {
                        ForEach(session.installedInstallations) { Text($0.label).tag($0) }
                    }
                    .pickerStyle(.inline)
                    .labelsHidden()
                    .disabled(!idle)
                }
            }
            if running {
                Section {
                    KeyCaptureView(bridge: session.keys) { session.setKeyboardToLinux($0) }
                        .frame(minHeight: 88)
                        .accessibilityLabel("Linux keyboard")
                        .accessibilityHint("Keys typed here go to Linux.")
                }
            }
            Section {
                NavigationLink("Desktop View") { DesktopViewScreen() }
                    .disabled(!running)
                Button("Desktop View Touch: \(touchLabel)") { nextViewMode() }
                Button("Type Text") { session.showTypeText = true }
                    .disabled(!running)
                Button("Open Gesture Pad") { session.showGesturePad = true }
            }
            Section {
                Toggle("Keyboard Capture", isOn: Binding(get: { keys.capturing }, set: { KeyInput.shared.setCapture($0) }))
            } footer: {
                Hint("To switch the keyboard between Linux and iOS during a session, press Meta+Grave (Command+`). iOS keeps Command+Tab, Command+Space and the Globe key; VoiceOver keeps its own commands.")
            }
            if let engine = session.engine {
                Section {
                    Text(engine == .jit ? "Engine: JIT" : "Engine: interpreter")
                    if engine == .interpreter && idle {
                        // QEMU's other build loads in a new process only.
                        Button("Quit LinDeck") { exit(0) }
                            .accessibilityHint("Open LinDeck again to start with JIT.")
                    }
                }
            }
        }
    }

    private var touchLabel: String {
        switch session.viewMode {
        case "TOUCHPAD": return "touchpad"
        case "VIEW": return "view only (screen reader)"
        default: return "direct pointing"
        }
    }

    private func nextViewMode() {
        session.viewMode = ["DIRECT": "TOUCHPAD", "TOUCHPAD": "VIEW"][session.viewMode] ?? "DIRECT"
    }
}

// MARK: - Settings

struct SettingsPage: View {
    @EnvironmentObject private var session: SessionController

    var body: some View {
        Form {
            Section {
                Toggle("Clipboard Sync", isOn: $session.clipboardSync)
            } footer: {
                Hint("Desktop sessions. Text copied in Linux goes to the iOS clipboard. Text copied in iOS goes to the Linux clipboard when LinDeck comes to the front.")
            }
            Section("Keyboard layout (XKB); empty: from Linux locale") {
                TextField("Keyboard layout", text: $session.xkbLayout)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
            }
            Section("Screen size") {
                TextField("Screen size", text: $session.geometry)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                    .keyboardType(.asciiCapable)
            }
        }
    }
}

// MARK: - Input

struct InputPage: View {
    @EnvironmentObject private var session: SessionController

    var body: some View {
        Form {
            Section {
                Toggle("Game Controllers to Linux", isOn: $session.gamepadsEnabled)
            } footer: {
                Hint("During a session, game controllers are Xbox 360 controllers in Linux, for SDL games and Wine.")
            }
            Section {
                NavigationLink("Keyboard and Gesture Profiles") { ProfilesView() }
                NavigationLink("Audio Input") { AudioInputView() }
            }
        }
    }
}

/// Audio Input, as AudioInputActivity on Android: whether Linux programs record from iOS audio input.
struct AudioInputView: View {
    @State private var enabled = AudioInput.enabled

    var body: some View {
        Form {
            Section {
                Toggle("Audio Input", isOn: Binding(get: { enabled }, set: { enabled = $0; AudioInput.enabled = $0 }))
            } footer: {
                Hint("Linux programs record from the iPhone's audio input: \"iOS Audio Input\" in Linux. It starts with the next session. The device is the one iOS uses: the microphone, or a connected headset.")
            }
        }
        .navigationTitle("Audio Input")
    }
}

// MARK: - Linux

struct LinuxPage: View {
    @EnvironmentObject private var session: SessionController
    @State private var command = ""

    private var installed: Bool { session.installation.installed }
    private var working: Bool { session.task != nil || (session.state != .idle && session.state != .running) }

    var body: some View {
        Form {
            Section {
                NavigationLink("Software") { SoftwareView() }
                    .disabled(!installed)
            }
            Section {
                Button("Open Linux Files") { openShared() }
            } header: {
                Text("Files")
            } footer: {
                Hint("LinDeck's folder in the Files app, Shared, is /sdcard in Linux, and a bookmark in Linux file managers.")
            }
            Section("LINDA") {
                if session.installation.distribution.managed {
                    Button("Install LINDA") { session.runRoot("Install LINDA", ["/bin/bash", "/run/lindeck/distro/install-linda.sh"]) }
                        .disabled(!installed || working)
                }
                Button("Build LINDA") { session.runRoot("Build LINDA", ["/bin/bash", "/run/lindeck/distro/build-linda.sh"]) }
                    .disabled(!installed || working)
                Button("Remove LINDA Build Files") {
                    session.runRoot("Remove LINDA build files", ["/bin/bash", "/run/lindeck/distro/clean-linda-build.sh"])
                }
                .disabled(!installed || working)
            }
            Section {
                NavigationLink("Terminal") { TerminalView(terminal: session.terminal) }
                    .disabled(!installed)
                TextField("Root command", text: $command)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                    .font(.system(.body, design: .monospaced))
                Button("Run as Root") { session.runAsRoot(command) }
                    .disabled(!installed || working || command.isEmpty)
            } header: {
                Text("Commands")
            } footer: {
                Hint("Runs the command as root in the chosen distribution. The output is in the Log tab.")
            }
        }
    }

    /// The Files app at LinDeck's shared folder.
    private func openShared() {
        let path = VMConfiguration.sharedFolder.path
        if let url = URL(string: "shareddocuments://" + path) {
            UIApplication.shared.open(url)
        }
    }
}

// MARK: - Distributions

struct DistributionsPage: View {
    @EnvironmentObject private var session: SessionController
    @State private var importing = false

    private var idle: Bool { session.state == .idle }
    private var image: Installation { Installation.all.first { $0.image }! }

    var body: some View {
        Form {
            Section {
                Hint("Each installation has its own desktop, apps and home folder. A distribution can be installed in more than one mode. Choose an installation to set its session type, desktop and screen reader.")
                Hint("Standard: the fastest desktop and screen reader. No systemd, Docker, Flatpak or Snap apps.\nsystemd: the distribution's systemd runs, with system services, Docker, Flatpak and Snap apps and Linux namespaces.")
            }
            if !image.installed {
                Section("Arch Linux ARM Image") {
                    Hint("Arch Linux ARM, ready to use: LinDeck Classic, a desktop that works as Windows XP and 7 do, with LINDA and Orca, Firefox, Thunderbird, LibreOffice, VLC, Audacity, media codecs and the AUR helper yay. One download of 1.1 GB, about 6 GB of storage, no setup steps.")
                    Button("Install the Arch Linux ARM Image") { session.install(image) }
                        .disabled(!idle)
                }
            }
            Section {
                Button("Import Installation") { importing = true }
                    .disabled(!idle)
            }
            if !session.installedInstallations.isEmpty {
                Section("Installed") {
                    ForEach(session.installedInstallations) { inst in
                        NavigationLink(session.installedInstallations.count > 1 && inst == session.installation
                                       ? "\(inst.label), used for sessions" : inst.label) {
                            DistributionView(installation: inst)
                        }
                    }
                }
            }
            Section("Not installed") {
                ForEach(Installation.all.filter { !$0.installed && !$0.image }) { inst in
                    if inst.diskExists {
                        NavigationLink("\(inst.label), partly installed") { DistributionView(installation: inst) }
                    } else {
                        Button(inst.distribution.managed ? "Install \(inst.label)" : "Install \(inst.label) (base system)") {
                            session.install(inst)
                        }
                        .disabled(!idle)
                    }
                }
            }
        }
        .fileImporter(isPresented: $importing, allowedContentTypes: [.data]) { result in
            if case .success(let url) = result { session.install(fromExport: url) }
        }
    }
}

/// One installation, as DistributionActivity on Android: its session settings and maintenance.
struct DistributionView: View {
    @EnvironmentObject private var session: SessionController
    let installation: Installation
    @State private var desktops: [Desktop] = []
    @State private var removingDesktop: Desktop?
    @State private var removing = false
    @Environment(\.dismiss) private var dismiss

    private var chosen: Bool { session.installation == installation }
    private var idle: Bool { session.state == .idle }

    var body: some View {
        Form {
            Section {
                Text(installation.installed ? "Installed." : installation.diskExists ? "Partly installed." : "Not installed.")
                if chosen { Text("Used for sessions.") } else if installation.installed {
                    Button("Use for Sessions") { session.installation = installation }
                        .disabled(!idle)
                }
            }
            if chosen && installation.installed {
                Section("Session type") {
                    Picker("Session type", selection: $session.console) {
                        Text("Desktop: a graphical desktop with LINDA or Orca").tag(false)
                        Text("Console: a shell with the Fenrir screen reader").tag(true)
                    }
                    .pickerStyle(.inline)
                    .labelsHidden()
                }
                if !session.console {
                    if !installation.image {
                        Section("Desktop") {
                            Picker("Desktop", selection: $session.desktop) {
                                ForEach(Desktop.all) { Text($0.name).tag($0.id) }
                            }
                            .pickerStyle(.inline)
                            .labelsHidden()
                        }
                    }
                    Section("Screen reader in session") {
                        Picker("Screen reader in session", selection: $session.screenReader) {
                            Text("LINDA (Orca until LINDA is built)").tag("linda")
                            Text("Orca").tag("orca")
                            Text("Cthulhu").tag("cthulhu")
                            Text("None").tag("none")
                        }
                        .pickerStyle(.inline)
                        .labelsHidden()
                    }
                }
            }
            Section("Maintenance") {
                if chosen && installation.installed {
                    if installation.distribution.managed {
                        Button("Run Desktop Setup Again") {
                            session.runRoot("Desktop setup", ["/bin/bash", "/run/lindeck/distro/setup.sh"])
                        }
                    } else if installation.distribution.desktopSetupAvailable && !installation.image {
                        Button("Install LinDeck's Desktop") {
                            session.runRoot("Install LinDeck's desktop", ["/bin/bash", "/run/lindeck/distro/setup.sh"])
                        }
                    }
                    Button("Remove a Desktop") { Task { desktops = await session.installedDesktops() } }
                    ForEach(desktops) { d in
                        Button("Remove \(d.name)") { removingDesktop = d }
                    }
                    Button("Export \(installation.label)") { session.exportInstallation() }
                        .disabled(!idle && session.state != .running)
                }
                if !installation.installed && installation.diskExists {
                    Button("Continue Install") { session.install(installation) }
                        .disabled(!idle)
                }
                Button("Remove \(installation.label)", role: .destructive) { removing = true }
                    .disabled(!idle)
            }
        }
        .navigationTitle(installation.label)
        .confirmationDialog("Remove \(removingDesktop?.name ?? "")?", isPresented: Binding(get: { removingDesktop != nil }, set: { if !$0 { removingDesktop = nil } }),
                            titleVisibility: .visible) {
            Button("Remove", role: .destructive) {
                if let d = removingDesktop {
                    session.runRoot("Remove \(d.name)", ["/bin/bash", "/run/lindeck/distro/desktops.sh", "remove", d.id])
                    desktops.removeAll { $0 == d }
                }
            }
        } message: {
            Text("Remove \(removingDesktop?.name ?? "") and the packages installed only for it?")
        }
        .confirmationDialog("Remove \(installation.label)?", isPresented: $removing, titleVisibility: .visible) {
            Button("Remove", role: .destructive) {
                session.remove(installation)
                dismiss()
            }
        } message: {
            Text("Remove \(installation.label), with its desktop, apps, LINDA and home folder? The files can't be recovered.")
        }
    }
}

// MARK: - App

struct AppPage: View {
    @Environment(\.openWelcome) private var openWelcome

    private var version: String {
        let info = Bundle.main.infoDictionary
        return "LinDeck \(info?["CFBundleShortVersionString"] as? String ?? "") (\(info?["CFBundleVersion"] as? String ?? ""))"
    }

    var body: some View {
        Form {
            Section {
                NavigationLink("User Guide") { UserGuideView() }
                Button("Welcome Guide") { openWelcome() }
            }
            Section {
                NavigationLink("JIT Settings") { JITSettingsView() }
            } header: {
                Text("JIT")
            } footer: {
                Hint("JIT runs Linux fast. LinDeck turns it on with its JIT helper (a pairing file and the Clash Mi loopback VPN), or with StikDebug; without JIT, QEMU's interpreter runs Linux, 7 to 10 times slower.")
            }
            Section {
                Text(version)
            } header: {
                Text("Updates")
            } footer: {
                Hint("The app that installed LinDeck updates it: AltStore or SideStore from LinDeck's source, or the Mac that signed it.")
            }
        }
    }
}

/// The user guide: install and setup for the iPhone (docs/ios-guide), online.
struct UserGuideView: View {
    var body: some View {
        Form {
            Section {
                Link("Install LinDeck on an iPhone", destination: URL(string: "https://github.com/aaron-gh/LinDeck/blob/master/docs/ios-guide/install.md")!)
                Link("LinDeck User Guide", destination: URL(string: "https://github.com/aaron-gh/LinDeck/blob/master/docs/user-guide/user-guide.md")!)
            } footer: {
                Hint("The LinDeck User Guide describes the Android app; the Linux side, the desktops, LINDA and the keyboard profiles work the same way here.")
            }
        }
        .navigationTitle("User Guide")
    }
}

// MARK: - Log

struct LogPage: View {
    @EnvironmentObject private var session: SessionController
    @State private var copied = false

    var body: some View {
        VStack(spacing: 0) {
            Button(copied ? "Log copied." : "Copy Log") {
                UIPasteboard.general.string = session.log.joined(separator: "\n")
                copied = true
                UIAccessibility.post(notification: .announcement, argument: "Log copied.")
            }
            .padding()
            List(Array(session.log.enumerated()), id: \.offset) { _, line in
                Text(line).font(.system(.footnote, design: .monospaced))
            }
            .listStyle(.plain)
        }
        .onDisappear { copied = false }
    }
}

// MARK: - JIT Settings

/// JIT: the pairing file LinDeck's JIT helper uses, and the choice of the interpreter.
struct JITSettingsView: View {
    @EnvironmentObject private var session: SessionController
    @EnvironmentObject private var jit: JITController
    @State private var importing = false
    @State private var message = ""
    @StateObject private var pairing = PairingHost()

    var body: some View {
        Form {
            Section {
                Toggle("Use JIT", isOn: Binding(get: { !jit.interpreterOnly }, set: { jit.interpreterOnly = !$0 }))
                Text(jit.pairingFileInstalled ? "Pairing file: imported" : "Pairing file: none")
                Button("Import Pairing File") { importing = true }
                Text(jit.clashMiInstalled ? "Loopback VPN: Clash Mi is installed" : "Loopback VPN: Clash Mi is not installed")
                Button("Set Up Loopback VPN") { jit.setUpLoopbackVPN() }
            } footer: {
                Hint("JIT needs a pairing file and a loopback VPN: Clash Mi, from the App Store, with the loopback.yaml profile. Set Up Loopback VPN installs Clash Mi, then imports the profile; in Clash Mi, choose loopback.yaml and turn the VPN on. Without JIT, LinDeck runs Linux with QEMU's interpreter, which is slower.")
            }
            Section {
                Button("Create Pairing File") { pairing.start() }
                    .disabled(pairing.state == .waiting || { if case .pin = pairing.state { return true }; return false }())
                switch pairing.state {
                case .idle: EmptyView()
                case .waiting:
                    Text("In Settings, open Privacy & Security > Developer Mode and choose LinDeck to pair.")
                    Button("Cancel") { pairing.cancel() }
                case .pin(let pin):
                    Text("PIN: \(pin)").font(.title).accessibilityLabel("PIN \(pin.map(String.init).joined(separator: " "))")
                    Button("Cancel") { pairing.cancel() }
                case .done: Text("Pairing file created")
                case .failed(let message): Text("Pairing failed: \(message)")
                }
            } footer: {
                Hint("iOS 27 and later.")
            }
            Section {
                Button("Reset Developer Disk Image") {
                    Task { await jit.resetDiskImage { message = $0 } }
                }
                if !message.isEmpty { Text(message) }
            }
        }
        .navigationTitle("JIT Settings")
        .onAppear { jit.refresh() }
        .onChange(of: pairing.state) { if pairing.state == .done { jit.refresh() } }
        .fileImporter(isPresented: $importing, allowedContentTypes: [.propertyList, .xml, .data]) { result in
            switch result {
            case .success(let url):
                do {
                    try jit.importPairingFile(from: url)
                    message = "Pairing file imported"
                } catch {
                    message = error.localizedDescription
                }
            case .failure(let error):
                message = error.localizedDescription
            }
        }
    }
}
