import SwiftUI

/// Keyboard Profiles: selects direct mode or the active keyboard profile, and lists each profile's
/// bindings and the global bindings.
struct ProfilesView: View {
    @ObservedObject private var config = KeyInput.shared.config

    var body: some View {
        Form {
            Section {
                Picker("Keyboard mode", selection: selection) {
                    Text("Direct keyboard").tag("")
                    ForEach(config.profiles(.keyboard)) { p in
                        Text(p.name).tag(p.id)
                    }
                }
                .pickerStyle(.inline)
                .labelsHidden()
            } header: {
                Text("Keyboard mode")
            } footer: {
                Text("Direct keyboard: keys go to Linux unchanged.")
            }
            Section("Profiles") {
                ForEach(config.profiles(.keyboard)) { p in
                    NavigationLink(p.name) { ProfileBindingsView(profile: p, config: config) }
                }
                NavigationLink("Global bindings") { ProfileBindingsView(profile: config.global, config: config) }
            }
        }
        .navigationTitle("Keyboard Profiles")
    }

    private var selection: Binding<String> {
        Binding(
            get: { config.direct ? "" : (config.active(.keyboard)?.id ?? "") },
            set: { id in KeyInput.shared.select(id.isEmpty ? nil : config.profile(id)) }
        )
    }
}

/// A profile's settings and bindings, read-only.
struct ProfileBindingsView: View {
    let profile: KeyProfile
    let config: InputConfig

    var body: some View {
        List {
            if profile.id != InputConfig.globalID {
                Section("Settings") {
                    LabeledContent("Alt layer", value: profile.altLayer ? "On" : "Off")
                    LabeledContent("Hold letter", value: holdLetter)
                }
            }
            Section("Bindings") {
                if profile.bindings.isEmpty {
                    Text("No bindings")
                }
                ForEach(Array(profile.bindings.enumerated()), id: \.offset) { _, b in
                    LabeledContent(b.describeTrigger(),
                                   value: b.action.describe { config.profile($0)?.name })
                        .accessibilityElement(children: .combine)
                }
            }
        }
        .navigationTitle(profile.id == InputConfig.globalID ? "Global bindings" : profile.name)
    }

    private var holdLetter: String {
        switch profile.holdLetter {
        case .none: return "Nothing"
        case .capital: return "Capital letter"
        case .altLayer: return "Alt symbol"
        }
    }
}
