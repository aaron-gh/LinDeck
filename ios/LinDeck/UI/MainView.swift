import SwiftUI

struct MainView: View {
    @EnvironmentObject private var session: SessionController
    @State private var importingExport = false

    var body: some View {
        NavigationStack {
            Form {
                if session.state == .running {
                    Section {
                        KeyCaptureView(bridge: session.keys) { session.setKeyboardToLinux($0) }
                            .frame(minHeight: 120)
                            .accessibilityLabel("Linux keyboard")
                            .accessibilityHint("Command+Grave switches the keyboard between Linux and iOS.")
                        Text(session.keyboardToLinux ? "Keyboard: Linux" : "Keyboard: iOS")
                        NavigationLink("Desktop View") { DesktopViewScreen() }
                        NavigationLink("Type Text") { TypeTextView() }
                        Button("Open Gesture Pad") { session.showGesturePad = true }
                        Button("Stop Session", role: .destructive) { session.stopSession() }
                    }
                } else {
                    Section {
                        Picker("Installation", selection: $session.installation) {
                            ForEach(Installation.all) { inst in
                                Text(inst.installed ? inst.label : "\(inst.label), not installed").tag(inst)
                            }
                        }
                        .disabled(session.busy)
                        Picker("Session", selection: $session.console) {
                            Text("Desktop").tag(false)
                            Text("Console with Fenrir").tag(true)
                        }
                        .disabled(session.busy)
                        if !session.console && !session.installation.image {
                            Picker("Desktop", selection: $session.desktop) {
                                ForEach(Desktop.all) { Text($0.name).tag($0.id) }
                            }
                            .disabled(session.busy)
                        }
                        Picker("Screen reader", selection: $session.screenReader) {
                            Text("LINDA").tag("linda")
                            Text("Orca").tag("orca")
                        }
                        .disabled(session.busy)
                    }
                    Section {
                        if session.installation.installed {
                            Button("Start Session") { session.startSession() }
                                .disabled(session.busy)
                        }
                        if session.vmRunning {
                            Button("Stop Linux", role: .destructive) { session.stopSession() }
                        }
                        Button(session.installation.installed ? "Install Again" : "Install \(session.installation.label)") {
                            session.install()
                        }
                        .disabled(session.busy)
                        if session.installation.installed {
                            Button("Export Installation") { session.exportInstallation() }
                                .disabled(session.busy)
                        }
                        Button("Import Installation") { importingExport = true }
                            .disabled(session.busy)
                    }
                }
                if case .working(let text, let fraction) = session.state {
                    Section {
                        if let fraction {
                            ProgressView(text, value: fraction)
                                .accessibilityValue("\(Int(fraction * 100)) percent")
                        } else {
                            ProgressView(text)
                        }
                    }
                }
                Section {
                    if let engine = session.engine {
                        Text(engine == .jit ? "Engine: JIT" : "Engine: interpreter")
                    }
                    if session.engine == .interpreter && !session.busy && session.state != .running {
                        // QEMU's other build loads in a new process only.
                        Button("Quit LinDeck") { exit(0) }
                            .accessibilityHint("Open LinDeck again to start with JIT.")
                    }
                    if session.installation.installed {
                        NavigationLink("Terminal") { TerminalView(terminal: session.terminal) }
                        NavigationLink("Software") { SoftwareView() }
                        NavigationLink("Linux Tools") { LinuxToolsView() }
                    }
                    NavigationLink("Keyboard Profiles") { ProfilesView() }
                    Toggle("Audio input", isOn: Binding(get: { AudioInput.enabled }, set: { AudioInput.enabled = $0 }))
                    NavigationLink("JIT Settings") { JITSettingsView() }
                    NavigationLink("Log") { LogView() }
                }
            }
            .navigationTitle("LinDeck")
            .sheet(isPresented: $session.showTypeText) { NavigationStack { TypeTextView() } }
            .fullScreenCover(isPresented: $session.showGesturePad) { GesturePadView() }
            .fileImporter(isPresented: $importingExport, allowedContentTypes: [.data]) { result in
                if case .success(let url) = result { session.install(fromExport: url) }
            }
        }
    }
}

struct LogView: View {
    @EnvironmentObject private var session: SessionController

    var body: some View {
        List(Array(session.log.enumerated()), id: \.offset) { _, line in
            Text(line).font(.system(.footnote, design: .monospaced))
        }
        .navigationTitle("Log")
        .toolbar {
            ShareLink(item: session.log.joined(separator: "\n"))
        }
    }
}

/// JIT: the pairing file LinDeck's JIT helper uses, and the choice of the interpreter.
struct JITSettingsView: View {
    @EnvironmentObject private var session: SessionController
    @EnvironmentObject private var jit: JITController
    @State private var importing = false
    @StateObject private var pairing = PairingHost()
    @State private var message = ""

    var body: some View {
        Form {
            Section {
                Toggle("Use JIT", isOn: Binding(get: { !jit.interpreterOnly }, set: { jit.interpreterOnly = !$0 }))
                Text(jit.pairingFileInstalled ? "Pairing file: imported" : "Pairing file: none")
                Button("Import Pairing File") { importing = true }
            } footer: {
                Text("JIT needs a pairing file and LocalDevVPN. Without JIT, LinDeck runs Linux with QEMU's interpreter, which is slower.")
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
                Text("iOS 27 and later.")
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
