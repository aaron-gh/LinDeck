import SwiftUI

/// LINDA and desktops, as the App and Distribution screens on Android: Install LINDA (a build for
/// Debian, Ubuntu and Fedora), Build LINDA (on the phone), Remove LINDA Build Files, Remove a Desktop.
struct LinuxToolsView: View {
    @EnvironmentObject private var session: SessionController
    @State private var desktops: [Desktop] = []
    @State private var removing: Desktop?

    private var managed: Bool { session.installation.distribution.managed }

    var body: some View {
        Form {
            Section("LINDA") {
                if managed {
                    Button("Install LINDA") { session.runRoot("Install LINDA", ["/bin/bash", "/run/lindeck/distro/install-linda.sh"]) }
                }
                Button("Build LINDA") { session.runRoot("Build LINDA", ["/bin/bash", "/run/lindeck/distro/build-linda.sh"]) }
                Button("Remove LINDA Build Files") {
                    session.runRoot("Remove LINDA build files", ["/bin/bash", "/run/lindeck/distro/clean-linda-build.sh"])
                }
            }
            Section("Desktops") {
                Button("Find Installed Desktops") { Task { desktops = await session.installedDesktops() } }
                ForEach(desktops) { d in
                    Button("Remove \(d.name)") { removing = d }
                }
                if session.installation.distribution.desktopSetupAvailable && !managed {
                    Button("Install LinDeck's Desktop") { session.runRoot("Install LinDeck's Desktop", ["/bin/bash", "/run/lindeck/distro/setup.sh"]) }
                }
            }
            if let task = session.task {
                Section { ProgressView(task) }
            }
        }
        .disabled(session.task != nil)
        .navigationTitle("Linux Tools")
        .confirmationDialog("Remove \(removing?.name ?? "")?", isPresented: Binding(get: { removing != nil }, set: { if !$0 { removing = nil } }),
                            titleVisibility: .visible) {
            Button("Remove", role: .destructive) {
                if let d = removing {
                    session.runRoot("Remove \(d.name)", ["/bin/bash", "/run/lindeck/distro/desktops.sh", "remove", d.id])
                    desktops.removeAll { $0 == d }
                }
                removing = nil
            }
        } message: {
            Text("The packages installed only for it are removed.")
        }
    }
}
