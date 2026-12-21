import Foundation

/// The Linux distributions LinDeck installs, as Distribution.java on Android. Each installation is a
/// disk of its own, so several can be installed.
enum Distribution: String, CaseIterable, Identifiable, Sendable {
    case debian, ubuntu, fedora, arch, gentoo, nixos

    var id: String { rawValue }

    var label: String {
        switch self {
        case .debian: return "Debian 13"
        case .ubuntu: return "Ubuntu 26.04 LTS"
        case .fedora: return "Fedora 45"
        case .arch: return "Arch Linux ARM"
        case .gentoo: return "Gentoo stage 3"
        case .nixos: return "NixOS 26.11"
        }
    }

    /// Docker Hub image and tag (Debian, Ubuntu, Fedora).
    var dockerImage: (repository: String, tag: String)? {
        switch self {
        case .debian: return ("library/debian", "trixie")
        case .ubuntu: return ("library/ubuntu", "resolute")
        case .fedora: return ("library/fedora", "45")
        default: return nil
        }
    }

    /// LinDeck installs the desktop with the distribution (setup.sh); Arch Linux ARM, Gentoo and NixOS
    /// get the base system (base-setup.sh), and Install LinDeck's Desktop is a choice of its own.
    var managed: Bool { self == .debian || self == .ubuntu || self == .fedora }

    /// Install LinDeck's Desktop (setup.sh) is offered: not for Gentoo.
    var desktopSetupAvailable: Bool { self != .gentoo }

    /// NixOS runs its own init and systemd only.
    var systemdOnly: Bool { self == .nixos }
}

/// How an installation's VM starts: as proot mode on Android (lindeck-agent is init; the fastest
/// desktop and screen reader), or with the distribution's systemd (system services, Docker, Flatpak,
/// Snap, as gVisor mode on Android).
enum InitMode: String, CaseIterable, Sendable {
    case agent, systemd

    var label: String {
        switch self {
        case .agent: return "Standard"
        case .systemd: return "systemd"
        }
    }
}

/// One installation: a distribution in an init mode, with its own disk. LinDeck's Arch Linux ARM
/// image (LinDeck OS) is an installation of Arch Linux ARM from LinDeck's image.
struct Installation: Hashable, Identifiable, Sendable {
    let distribution: Distribution
    let mode: InitMode
    /// From LinDeck's Arch Linux ARM image instead of Arch Linux ARM's archive.
    let image: Bool

    var id: String {
        (image ? "arch-image" : distribution.rawValue) + (mode == .systemd && !distribution.systemdOnly ? "-systemd" : "")
    }

    var label: String {
        let name = image ? "LinDeck OS (Arch Linux ARM)" : distribution.label
        return mode == .systemd && !distribution.systemdOnly ? "\(name), systemd" : name
    }

    static var all: [Installation] {
        var list: [Installation] = [Installation(distribution: .arch, mode: .agent, image: true)]
        for d in Distribution.allCases {
            if d.systemdOnly {
                list.append(Installation(distribution: d, mode: .systemd, image: false))
            } else {
                list.append(Installation(distribution: d, mode: .agent, image: false))
                list.append(Installation(distribution: d, mode: .systemd, image: false))
            }
        }
        return list
    }

    /// The installation's folder: its disk, and its downloads while it installs.
    var folder: URL { Storage.installations.appendingPathComponent(id) }
    var disk: URL { folder.appendingPathComponent("disk.img") }
    var downloads: URL { folder.appendingPathComponent("install") }
    /// Written when the installation's setup ended without error.
    var installedMarker: URL { folder.appendingPathComponent("installed") }

    var installed: Bool { FileManager.default.fileExists(atPath: installedMarker.path) }
    var diskExists: Bool { FileManager.default.fileExists(atPath: disk.path) }
}

enum Storage {
    static var support: URL {
        let url = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("LinDeck")
        try? FileManager.default.createDirectory(at: url, withIntermediateDirectories: true)
        return url
    }

    static var installations: URL {
        let url = support.appendingPathComponent("installations")
        try? FileManager.default.createDirectory(at: url, withIntermediateDirectories: true)
        return url
    }
}
