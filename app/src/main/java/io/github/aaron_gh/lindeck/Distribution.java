package io.github.aaron_gh.lindeck;

/**
 * The Linux distributions LinDeck installs. Each has its own folder in app storage, so several can be
 * installed; sessions, setup and the Software screen use the one chosen in Settings.
 */
enum Distribution {
    DEBIAN("debian", "Debian 13", "rootfs", "library/debian", "trixie", "deb",
            new String[]{"application/vnd.debian.binary-package", "application/x-debian-package"},
            new String[]{"firefox-esr", "chromium", "thunderbird", "libreoffice", "libreoffice-gtk3", "vlc",
                    "audacity", "gimp", "pidgin", "hexchat", "transmission-gtk", "geany", "gedit", "evince",
                    "calibre", "claws-mail", "mousepad"}),
    // Ubuntu's chromium and thunderbird packages install Snaps, which don't run under proot.
    UBUNTU("ubuntu", "Ubuntu 26.04 LTS", "rootfs-ubuntu", "library/ubuntu", "resolute", "deb",
            new String[]{"application/vnd.debian.binary-package", "application/x-debian-package"},
            new String[]{"firefox", "libreoffice", "libreoffice-gtk3", "vlc", "audacity", "gimp", "pidgin",
                    "hexchat", "transmission-gtk", "geany", "gedit", "evince", "calibre", "claws-mail", "mousepad"}),
    FEDORA("fedora", "Fedora 45", "rootfs-fedora", "library/fedora", "45", "rpm",
            new String[]{"application/x-rpm", "application/x-redhat-package-manager"},
            new String[]{"firefox", "chromium", "thunderbird", "libreoffice", "vlc", "audacity", "gimp", "pidgin",
                    "hexchat", "transmission-gtk", "geany", "gedit", "evince", "calibre", "claws-mail", "mousepad"}),
    /**
     * No official arm64 container image: Arch Linux ARM's root file system archive. A base system;
     * Install LinDeck's Desktop adds the desktop.
     */
    ARCH("arch", "Arch Linux ARM", "rootfs-arch", null, null, "pkg.tar.zst",
            new String[]{"application/zstd", "application/x-zstd-compressed-tar"},
            new String[]{"firefox", "chromium", "thunderbird", "libreoffice-fresh", "vlc", "audacity", "gimp",
                    "pidgin", "hexchat", "transmission-gtk", "geany", "gedit", "evince", "calibre", "claws-mail",
                    "mousepad"}),
    /**
     * Gentoo's stage 3 (arm64, systemd): LinDeck installs the base system and a user, and the rest is
     * up to the user, with emerge in Terminal. No desktop setup or Software screen.
     */
    GENTOO("gentoo", "Gentoo stage 3", "rootfs-gentoo", null, null, "gpkg.tar",
            new String[]{"application/x-tar"}, new String[0]),
    /**
     * NixOS's container image (linuxcontainers.org), in gVisor mode only: NixOS's init and systemd run
     * the system. A base system; Install LinDeck's Desktop adds LinDeck's NixOS module
     * (nixos-setup.sh) and rebuilds the system.
     */
    NIXOS("nixos", "NixOS 26.11", "rootfs-nixos", null, null, "nix",
            new String[0], new String[0]);

    /** ID in settings and in distro.sh (DISTRO). */
    final String id;
    final String label;
    /** Folder in app storage. */
    final String dir;
    /** Docker Hub image and tag; null for {@link #ARCH}. */
    final String image;
    final String tag;
    /** Extension of the distribution's package files, for Install Package File. */
    final String packageExtension;
    final String[] packageMimeTypes;
    /** Shown on the Software screen while the search field is empty; packages a repository lacks are left out. */
    final String[] suggested;

    Distribution(String id, String label, String dir, String image, String tag, String packageExtension,
                 String[] packageMimeTypes, String[] suggested) {
        this.id = id;
        this.label = label;
        this.dir = dir;
        this.image = image;
        this.tag = tag;
        this.packageExtension = packageExtension;
        this.packageMimeTypes = packageMimeTypes;
        this.suggested = suggested;
    }

    static Distribution of(String id) {
        for (Distribution d : values()) if (d.id.equals(id)) return d;
        return DEBIAN;
    }

    /**
     * KDE Plasma 6.8, in Fedora 45 and Arch Linux, has no X11 session; GNOME Shell runs on X11 up to
     * GNOME 48 (Debian 13), and later GNOME has neither an X11 session nor a nested mode.
     */
    boolean hasDesktop(String desktop) {
        if ("gnome-shell".equals(desktop)) return this == DEBIAN;
        // lindeck-wm: Python with python-xlib and GTK 3, from these distributions' packages.
        if ("lindeck".equals(desktop)) return this == DEBIAN || this == UBUNTU || this == FEDORA || this == ARCH;
        return !"kde".equals(desktop) || this == DEBIAN || this == UBUNTU;
    }

    /** box64 is packaged for Debian, Ubuntu and Fedora. */
    boolean hasX86Support() {
        return this == DEBIAN || this == UBUNTU || this == FEDORA;
    }

    /**
     * NixOS runs in gVisor only: its programs are in /nix/store and its /etc is made at each start by
     * its init, which proot can't run.
     */
    boolean supports(SandboxMode mode) {
        return this != NIXOS || mode == SandboxMode.GVISOR;
    }

    /** The first mode this distribution runs in, for a mode it doesn't. */
    SandboxMode defaultMode() {
        return this == NIXOS ? SandboxMode.GVISOR : SandboxMode.PROOT;
    }

    /**
     * LinDeck installs the desktop with the distribution. Arch Linux ARM, Gentoo and NixOS, built by
     * their users, get the base system, a user and a root shell in Terminal.
     */
    boolean managed() {
        return this == DEBIAN || this == UBUNTU || this == FEDORA;
    }

    /** Install LinDeck's Desktop (setup.sh) is offered for a distribution LinDeck doesn't manage. */
    boolean desktopSetupAvailable() {
        return this != GENTOO;
    }

    /**
     * Install LINDA downloads a build for this distribution (tools/linda-build): not for Arch Linux
     * ARM, whose libraries change too often, or Gentoo.
     */
    boolean prebuiltLinda() {
        return this == DEBIAN || this == UBUNTU || this == FEDORA;
    }

    /** Build LINDA: build-linda.sh, or on NixOS LINDA's flake (nixos-linda.sh). */
    boolean lindaBuildSupported() {
        return this != GENTOO;
    }

    /** The Software screen (software.py) knows the package manager. */
    boolean softwareSupported() {
        return this != GENTOO && this != NIXOS;
    }
}
