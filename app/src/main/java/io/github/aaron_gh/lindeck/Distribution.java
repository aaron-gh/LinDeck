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
    /** No official arm64 container image: Arch Linux ARM's root file system archive. */
    ARCH("arch", "Arch Linux ARM", "rootfs-arch", null, null, "pkg.tar.zst",
            new String[]{"application/zstd", "application/x-zstd-compressed-tar"},
            new String[]{"firefox", "chromium", "thunderbird", "libreoffice-fresh", "vlc", "audacity", "gimp",
                    "pidgin", "hexchat", "transmission-gtk", "geany", "gedit", "evince", "calibre", "claws-mail",
                    "mousepad"});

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

    /** KDE Plasma 6.8, in Fedora 45 and Arch Linux, has no X11 session. */
    boolean hasDesktop(String desktop) {
        return !"kde".equals(desktop) || this == DEBIAN || this == UBUNTU;
    }

    /** box64 is packaged for Debian, Ubuntu and Fedora. */
    boolean hasX86Support() {
        return this != ARCH;
    }
}
