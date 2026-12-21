import SwiftUI

/// The Software screen, as SoftwareActivity on Android: the distribution's packages through
/// software.py (search, install, remove), and LinDeck's support installers.
struct SoftwareView: View {
    @EnvironmentObject private var session: SessionController
    @State private var query = ""
    @State private var results: [Package] = []
    @State private var searching = false
    @State private var working: String?
    @State private var message = ""

    struct Package: Identifiable {
        let name: String
        var installed: Bool
        let description: String
        var id: String { name }
    }

    private static let script = "/run/lindeck/distro/software.py"

    /// software.py's support installers, as on Android's Software screen.
    private static let installers: [(String, String)] = [
        ("Install x86_64 Support", "x86-support"),
        ("Install Windows Support", "windows-support"),
        ("Install Audiogame Manager", "audiogame-manager"),
        ("Install GPU Support", "gpu-support"),
        ("Install Steam", "steam-support"),
    ]

    var body: some View {
        List {
            Section {
                TextField("Search packages", text: $query)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                    .submitLabel(.search)
                    .onSubmit { search() }
                if searching { ProgressView("Searching") }
                if let working { ProgressView(working) }
                if !message.isEmpty { Text(message) }
            }
            if !results.isEmpty {
                Section("Packages") {
                    ForEach(results) { p in
                        VStack(alignment: .leading) {
                            Text(p.installed ? "\(p.name), installed" : p.name)
                            Text(p.description).font(.footnote).foregroundStyle(.secondary)
                        }
                        .accessibilityElement(children: .combine)
                        .accessibilityAction(named: p.installed ? "Remove" : "Install") {
                            run(p.installed ? "remove" : "install", p.name)
                        }
                        .swipeActions {
                            Button(p.installed ? "Remove" : "Install") {
                                run(p.installed ? "remove" : "install", p.name)
                            }
                        }
                    }
                }
            }
            Section("Support") {
                ForEach(Self.installers, id: \.1) { label, op in
                    Button(label) { run(op) }
                        .disabled(working != nil)
                }
                Button("Upgrade All Packages") { run("upgrade") }
                    .disabled(working != nil)
            }
        }
        .navigationTitle("Software")
    }

    private func search() {
        let q = query.trimmingCharacters(in: .whitespaces)
        guard !q.isEmpty else { return }
        searching = true
        message = ""
        Task {
            defer { searching = false }
            do {
                let control = try await session.linux()
                let rows = LinesBox()
                let status = await control.run(["python3", Self.script, "search", q]) { rows.add($0) }
                results = rows.lines.compactMap { line in
                    let parts = line.split(separator: "\t", maxSplits: 2, omittingEmptySubsequences: false).map(String.init)
                    guard parts.count == 3 else { return nil }
                    return Package(name: parts[0], installed: parts[1] == "1", description: parts[2])
                }
                if status != 0 { message = "Search failed (\(status))" }
                else if results.isEmpty { message = "No packages found" }
            } catch {
                message = error.localizedDescription
            }
        }
    }

    private func run(_ op: String, _ args: String...) {
        guard working == nil else { return }
        working = ([op] + args).joined(separator: " ")
        message = ""
        Task {
            defer { working = nil }
            do {
                let control = try await session.linux()
                let status = await control.run(["python3", Self.script, op] + args) { line in
                    Task { @MainActor in session.line(line) }
                }
                message = status == 0 ? "Done: \(([op] + args).joined(separator: " "))" : "Failed (\(status)); see the Log"
                if status == 0, op == "install" || op == "remove", let i = results.firstIndex(where: { $0.name == args.first }) {
                    results[i].installed = op == "install"
                }
            } catch {
                message = error.localizedDescription
            }
        }
    }
}

/// Lines collected from another thread.
final class LinesBox: @unchecked Sendable {
    private let lock = NSLock()
    private var items: [String] = []
    func add(_ line: String) { lock.lock(); items.append(line); lock.unlock() }
    var lines: [String] { lock.lock(); defer { lock.unlock() }; return items }
}
