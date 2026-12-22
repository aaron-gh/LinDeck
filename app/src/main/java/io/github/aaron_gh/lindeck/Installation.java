package io.github.aaron_gh.lindeck;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * An installed (or installable) distribution in one mode. The same distribution can be installed
 * in every mode at once: each installation has its own folder, settings and session.
 *
 * <p>proot installations keep the distribution's own ID and folder ("debian", "rootfs"), which
 * earlier versions used.
 *
 * <p>LinDeck's Arch Linux ARM image ({@link #IMAGE}) is an installation of its own, beside Arch Linux
 * ARM in proot mode.
 */
final class Installation {
    final Distribution distribution;
    final SandboxMode mode;
    /** ID in settings, intents and Linux file document IDs. */
    final String id;
    /** Folder in app storage; the image's and Arch Linux ARM's depend on {@link #setImageInArchFolder}. */
    volatile String dir;
    final String label;
    // The distribution's facts, here so that code written for Distribution reads the same.
    final String image;
    final String tag;
    final String packageExtension;
    final String[] packageMimeTypes;
    final String[] suggested;

    private static final List<Installation> ALL;

    static {
        List<Installation> all = new ArrayList<>();
        for (Distribution d : Distribution.values()) {
            for (SandboxMode m : SandboxMode.values()) if (d.supports(m)) all.add(new Installation(d, m));
        }
        all.add(new Installation());
        ALL = Collections.unmodifiableList(all);
    }

    /** The first choice: Debian with proot. */
    static final Installation DEFAULT = of(Distribution.DEBIAN, SandboxMode.PROOT);

    /** LinDeck's Arch Linux ARM image (ArchImage). */
    static final Installation IMAGE = of("arch-image");
    private static final Installation ARCH = of(Distribution.ARCH, SandboxMode.PROOT);

    private Installation(Distribution d, SandboxMode m) {
        this(d, m, d.id + m.suffix, d.dir + m.suffix, d.label + " (" + m.label + ")");
    }

    /** The image. */
    private Installation() {
        this(Distribution.ARCH, SandboxMode.PROOT, "arch-image", "rootfs-arch-image", "Arch Linux ARM Image");
    }

    private Installation(Distribution d, SandboxMode m, String id, String dir, String label) {
        distribution = d;
        mode = m;
        this.id = id;
        this.dir = dir;
        this.label = label;
        image = d.image;
        tag = d.tag;
        packageExtension = d.packageExtension;
        packageMimeTypes = d.packageMimeTypes;
        suggested = d.suggested;
    }

    /**
     * Up to LinDeck 0.3.2 the image was installed in Arch Linux ARM's folder. Such an image stays
     * there, since proot's hard links in it are symlinks with the folder's path, and Arch Linux ARM
     * gets another folder.
     */
    static void setImageInArchFolder(boolean on) {
        IMAGE.dir = on ? "rootfs-arch" : "rootfs-arch-image";
        ARCH.dir = on ? "rootfs-arch-base" : "rootfs-arch";
    }

    boolean isImage() {
        return this == IMAGE;
    }

    /** Every installation, by distribution, then mode (only the modes each distribution runs in); the image is last. */
    static List<Installation> values() {
        return ALL;
    }

    /** The installation of d in m, or in d's default mode where d doesn't run in m. */
    static Installation of(Distribution d, SandboxMode m) {
        for (Installation i : ALL) if (i.distribution == d && i.mode == m) return i;
        for (Installation i : ALL) if (i.distribution == d && i.mode == d.defaultMode()) return i;
        throw new IllegalArgumentException(d + " " + m);
    }

    /** The installation with this ID; {@link #DEFAULT} when there is none. */
    static Installation of(String id) {
        for (Installation i : ALL) if (i.id.equals(id)) return i;
        return DEFAULT;
    }

    boolean hasDesktop(String desktop) {
        // GNOME Shell runs on LinDeck's seat (VirtualSeat) in every mode.
        if ("gnome-shell".equals(desktop) && (distribution == Distribution.UBUNTU || distribution == Distribution.FEDORA
                || distribution == Distribution.ARCH)) {
            return true;
        }
        return distribution.hasDesktop(desktop);
    }

    /** x86_64 programs run through box64 by proot (PROOT_X86_64_RUNNER); gVisor has no such hook. */
    boolean hasX86Support() {
        return distribution.hasX86Support() && mode != SandboxMode.GVISOR;
    }

    /** Hangover's Wine (windows-setup.sh): Debian and Ubuntu, with programs under proot. */
    boolean hasWindowsSupport() {
        return (distribution == Distribution.DEBIAN || distribution == Distribution.UBUNTU) && mode != SandboxMode.GVISOR;
    }

    /** Turnip (gpu-setup.sh): an Adreno GPU, in every mode (gVisor: through its KGSL proxy). */
    boolean hasGpuSupport() {
        return new java.io.File("/dev/kgsl-3d0").exists()
                && (distribution == Distribution.DEBIAN || distribution == Distribution.UBUNTU
                || distribution == Distribution.FEDORA || distribution == Distribution.ARCH);
    }

    /** Valve's arm64 Steam client (steam-setup.sh): the distributions LinDeck installs packages for. */
    boolean hasSteamSupport() {
        return distribution == Distribution.DEBIAN || distribution == Distribution.UBUNTU
                || distribution == Distribution.FEDORA || distribution == Distribution.ARCH;
    }

    /** systemd and other services run in a gVisor sandbox. */
    boolean sandboxed() {
        return mode != SandboxMode.PROOT;
    }

    /** "Install ... and Desktop", or "Install ..." where LinDeck doesn't install a desktop. */
    String installLabel(android.content.Context c) {
        if (isImage()) return c.getString(R.string.install_image);
        return c.getString(distribution.managed() ? R.string.install : R.string.install_base, label);
    }

    @Override
    public String toString() {
        return id;
    }
}
