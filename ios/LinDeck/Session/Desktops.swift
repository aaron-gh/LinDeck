import Foundation

/// The desktops of desktops.sh, as Settings.DESKTOPS on Android, with the program that shows each is
/// installed. Wayland desktops run as display servers on the VM's seat (vm/seat.sh): virtio-gpu, the
/// virtio tablet and LinDeck Keyboard (uinput).
struct Desktop: Identifiable, Hashable {
    let id: String
    let name: String
    let binary: String
    let wayland: Bool

    static let all: [Desktop] = [
        Desktop(id: "lindeck", name: "LinDeck Classic (Windows XP and 7 layout and keys)", binary: "lindeck-wm", wayland: false),
        Desktop(id: "mate", name: "MATE", binary: "mate-session", wayland: false),
        Desktop(id: "xfce", name: "Xfce", binary: "startxfce4", wayland: false),
        Desktop(id: "lxqt", name: "LXQt", binary: "startlxqt", wayland: false),
        Desktop(id: "i3", name: "i3 (tiling window manager)", binary: "i3", wayland: false),
        Desktop(id: "gnome", name: "GNOME Flashback (GNOME panels with Metacity)", binary: "gnome-session", wayland: false),
        Desktop(id: "kde", name: "KDE Plasma (X11 session, large)", binary: "startplasma-x11", wayland: false),
        Desktop(id: "sway", name: "Sway (Wayland, tiling)", binary: "sway", wayland: true),
        Desktop(id: "plasma", name: "KDE Plasma (Wayland session, large)", binary: "startplasma-wayland", wayland: true),
        Desktop(id: "gnome-shell", name: "GNOME Shell (Wayland, large)", binary: "gnome-shell", wayland: true),
    ]

    static func of(_ id: String) -> Desktop {
        all.first { $0.id == id } ?? all[1]
    }
}
