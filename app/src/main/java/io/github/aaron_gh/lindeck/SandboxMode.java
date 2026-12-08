package io.github.aaron_gh.lindeck;

/** How an installation runs its Linux programs. */
enum SandboxMode {
    /** Everything under proot: the fastest desktop and screen reader; no systemd or Docker. */
    PROOT("", "proot"),
    /**
     * The desktop and screen reader under proot; systemd, Docker and system services in a gVisor
     * sandbox, with bridges between them (desktop-exec.py, the system bus).
     */
    HYBRID("-hybrid", "hybrid"),
    /** Everything in a gVisor sandbox with systemd: namespaces, Docker; slower screen reader response. */
    GVISOR("-gvisor", "gVisor");

    /** Added to the distribution's ID and folder name. */
    final String suffix;
    final String label;

    SandboxMode(String suffix, String label) {
        this.suffix = suffix;
        this.label = label;
    }
}
