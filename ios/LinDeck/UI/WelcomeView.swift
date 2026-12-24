import SwiftUI
import UIKit

/// The Welcome Guide, as WelcomeActivity on Android: pages that set LinDeck up, each with Back, Skip,
/// Next or Finish. Every setting in it is also in the tabs of the main screen. Shown at the first
/// start, and from the App tab.
struct WelcomeView: View {
    @EnvironmentObject private var session: SessionController
    @EnvironmentObject private var jit: JITController
    let finish: () -> Void
    @State private var page = 0
    @State private var directMode = KeyInput.shared.config.direct
    @State private var otherDistribution = Distribution.debian
    @State private var otherMode = InitMode.agent

    private let pages = 8

    var body: some View {
        NavigationStack {
            VStack(spacing: 0) {
                Form { content }
                HStack {
                    Button("Back") { page -= 1 }
                        .disabled(page == 0)
                    Spacer()
                    Text("Page \(page + 1) of \(pages)").font(.footnote)
                    Spacer()
                    if page < pages - 1 {
                        Button("Skip") { finish() }
                        Button("Next") { page += 1 }.bold()
                    } else {
                        Button("Finish") { finish() }.bold()
                    }
                }
                .padding()
            }
            .navigationTitle(title)
            .navigationBarTitleDisplayMode(.inline)
            .onChange(of: page) {
                UIAccessibility.post(notification: .screenChanged, argument: title)
            }
        }
    }

    private var title: String {
        ["Welcome to LinDeck", "What LinDeck needs", "JIT", "Keyboard Capture Shortcut", "Session",
         "Keyboard mode", "Install", "Start Linux"][page]
    }

    @ViewBuilder private var content: some View {
        switch page {
        case 0:
            Section {
                Text("LinDeck runs Linux on this iPhone (Debian, Ubuntu, Fedora, Arch Linux ARM, Gentoo or NixOS), in a virtual machine, with a desktop, a screen reader, sound and Linux apps.")
                Text("You use it with a keyboard. LinDeck sends the keys of a hardware keyboard to Linux, and a Linux screen reader such as LINDA reads the desktop, apps and web pages the way it does on a computer. VoiceOver keeps reading iOS.")
                Text("This guide sets up LinDeck. Every setting in it is also in the tabs of the main screen.")
            }
        case 1:
            Section {
                Text("• A hardware keyboard: a Bluetooth or USB keyboard.\n• About 3 GB of storage for Linux with the MATE desktop, LINDA and Firefox; the Arch Linux ARM image takes about 6 GB.\n• An internet connection. The first setup downloads about 1.5 GB.")
                Text("Free storage on this iPhone: \(freeStorage).")
            }
        case 2:
            Section {
                Text("Linux runs fast with JIT. LinDeck turns JIT on with its JIT helper, which needs a pairing file and a loopback VPN: Clash Mi, from the App Store, with the loopback.yaml profile. Without JIT, LinDeck runs Linux with QEMU's interpreter, 7 to 10 times slower.")
                Text(jit.pairingFileInstalled ? "Pairing file: imported." : "Pairing file: none.")
                Text(jit.clashMiInstalled ? "Loopback VPN: Clash Mi is installed." : "Loopback VPN: Clash Mi is not installed.")
                Button("Set Up Loopback VPN") { jit.setUpLoopbackVPN() }
                NavigationLink("JIT Settings") { JITSettingsView() }
            }
        case 3:
            Section {
                Text("The keyboard capture shortcut switches the keyboard between Linux and iOS. It is Meta+Grave: Command and the key left of 1.")
                Text("iOS keeps Command+Tab, Command+Space and the Globe key. VoiceOver keeps its own commands; with Quick Nav on, it also takes the arrow keys: Left Arrow and Right Arrow together turn Quick Nav off.")
            }
        case 4:
            Section {
                Text("A desktop session runs a graphical desktop with a screen reader. A console session runs a shell with the Fenrir console screen reader. LinDeck installs a desktop the first time you start it.")
            }
            Section("Session type") {
                Picker("Session type", selection: $session.console) {
                    Text("Desktop: a graphical desktop with LINDA or Orca").tag(false)
                    Text("Console: a shell with the Fenrir screen reader").tag(true)
                }
                .pickerStyle(.inline).labelsHidden()
            }
            if !session.console {
                Section("Desktop") {
                    Picker("Desktop", selection: $session.desktop) {
                        ForEach(Desktop.all) { Text($0.name).tag($0.id) }
                    }
                    .pickerStyle(.inline).labelsHidden()
                }
                Section("Screen reader in session") {
                    Picker("Screen reader in session", selection: $session.screenReader) {
                        Text("LINDA (Orca until LINDA is built)").tag("linda")
                        Text("Orca").tag("orca")
                        Text("Cthulhu").tag("cthulhu")
                        Text("None").tag("none")
                    }
                    .pickerStyle(.inline).labelsHidden()
                }
            }
        case 5:
            Section {
                Text("In direct mode, every key goes to Linux as you press it. Choose it for a full keyboard.")
                Text("In profile mode, the active keyboard profile adds commands to keys. You can change profiles at any time.")
            }
            Section("Keyboard mode") {
                Picker("Keyboard mode", selection: $directMode) {
                    Text("Direct: every key goes to the session").tag(true)
                    Text("Profile: the active keyboard profile applies").tag(false)
                }
                .pickerStyle(.inline).labelsHidden()
                .onChange(of: directMode) {
                    if directMode {
                        KeyInput.shared.select(nil)
                    } else {
                        let input = KeyInput.shared
                        let active = input.config.profile(input.config.activeKeyboard)
                            ?? input.config.profiles(.keyboard).first
                        input.select(active)
                    }
                }
                NavigationLink("Keyboard and Gesture Profiles") { ProfilesView() }
            }
        case 6:
            if session.state != .idle || session.task != nil || !session.log.isEmpty {
                InstallProgress()
            }
            Section {
                Text("Install the Arch Linux ARM Image for a desktop with LINDA that is ready to use, or choose a distribution and a mode. Debian is the one LinDeck is tested with most. Ubuntu and Fedora have newer packages. Arch Linux ARM, Gentoo and NixOS are installed as base systems, for people who set up their system themselves; NixOS runs with systemd only. Each installation is separate; you can install another later in the Distributions tab.")
            }
            Section("Arch Linux ARM Image") {
                Text("Arch Linux ARM, ready to use: LinDeck Classic, a desktop that works as Windows XP and 7 do, with LINDA and Orca, Firefox, Thunderbird, LibreOffice and more. One download of 1.1 GB, about 6 GB of storage.")
                let image = Installation.all.first { $0.image }!
                Button(installLabel(image, "Install the Arch Linux ARM Image")) {
                    session.install(image)
                }
                .disabled(image.installed || session.state != .idle)
            }
            Section("Other Installations") {
                Picker("Distribution", selection: $otherDistribution) {
                    ForEach(Distribution.allCases) { Text($0.label).tag($0) }
                }
                Picker("Mode:", selection: $otherMode) {
                    Text("Standard: the fastest desktop and screen reader; no systemd, Docker, Flatpak or Snap apps").tag(InitMode.agent)
                    Text("systemd: system services, Docker, Flatpak and Snap apps").tag(InitMode.systemd)
                }
                .pickerStyle(.inline)
                .disabled(otherDistribution.systemdOnly)
                let other = Installation(distribution: otherDistribution,
                                         mode: otherDistribution.systemdOnly ? .systemd : otherMode, image: false)
                Button(installLabel(other, "Install \(other.label)")) {
                    session.install(other)
                }
                .disabled(other.installed || session.state != .idle)
            }
        default:
            Section {
                Text("Choose Start Session in the Session tab. The desktop and the screen reader start in about 30 seconds with JIT.")
                Text("Press the keyboard capture shortcut, Meta+Grave, to switch the keyboard between Linux and iOS.")
                Text("The user guide describes every feature. To open it, choose User Guide in the App tab.")
            }
        }
    }

    /// The install button's label: installing now, installed, or the action.
    private func installLabel(_ inst: Installation, _ action: String) -> String {
        if session.state != .idle && session.state != .running && session.installation == inst {
            return "Installing \(inst.label)"
        }
        return inst.installed ? "\(inst.label) is installed." : action
    }

    private var freeStorage: String {
        let values = try? URL(fileURLWithPath: NSHomeDirectory()).resourceValues(forKeys: [.volumeAvailableCapacityForImportantUsageKey])
        let bytes = values?.volumeAvailableCapacityForImportantUsage ?? 0
        return ByteCountFormatter.string(fromByteCount: bytes, countStyle: .file)
    }
}

/// The install in progress, as the Welcome Guide's install page on Android: the step, its progress
/// bar, and the latest lines of the log.
struct InstallProgress: View {
    @EnvironmentObject private var session: SessionController

    var body: some View {
        Section("Progress") {
            if session.state == .idle && session.task == nil {
                Text(session.statusText)
            } else {
                StatusLine()
            }
            ForEach(Array(session.log.suffix(4).enumerated()), id: \.offset) { _, line in
                Text(line).font(.footnote).foregroundStyle(.secondary)
            }
        }
    }
}
