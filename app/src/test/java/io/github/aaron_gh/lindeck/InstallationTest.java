package io.github.aaron_gh.lindeck;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.HashSet;
import java.util.Set;

public class InstallationTest {
    @Test
    public void prootInstallationsKeepTheDistributionsIdAndFolder() {
        for (Distribution d : Distribution.values()) {
            if (!d.supports(SandboxMode.PROOT)) continue;
            Installation i = Installation.of(d, SandboxMode.PROOT);
            assertEquals(d.id, i.id);
            assertEquals(d.dir, i.dir);
            assertFalse(i.sandboxed());
        }
    }

    @Test
    public void everyInstallationHasItsOwnIdAndFolder() {
        Set<String> ids = new HashSet<>();
        Set<String> dirs = new HashSet<>();
        for (Installation i : Installation.values()) {
            assertTrue(ids.add(i.id));
            assertTrue(dirs.add(i.dir));
        }
        // NixOS runs in gVisor only.
        // LinDeck's Arch Linux ARM image is one more.
        assertEquals((Distribution.values().length - 1) * SandboxMode.values().length + 2, ids.size());
    }

    @Test
    public void theImageIsBesideArchLinuxArm() {
        Installation arch = Installation.of(Distribution.ARCH, SandboxMode.PROOT);
        assertEquals("arch", arch.id);
        assertFalse(arch.isImage());
        assertTrue(Installation.of("arch-image").isImage());
        try {
            // An image that LinDeck up to 0.3.2 installed keeps its folder.
            Installation.setImageInArchFolder(true);
            assertEquals("rootfs-arch", Installation.IMAGE.dir);
            everyInstallationHasItsOwnIdAndFolder();
        } finally {
            Installation.setImageInArchFolder(false);
        }
        assertEquals("rootfs-arch", arch.dir);
        assertEquals("rootfs-arch-image", Installation.IMAGE.dir);
    }

    @Test
    public void nixosRunsInGVisorOnly() {
        Installation nixos = Installation.of(Distribution.NIXOS, SandboxMode.GVISOR);
        assertEquals("nixos-gvisor", nixos.id);
        assertSame(nixos, Installation.of(Distribution.NIXOS, SandboxMode.PROOT));
        assertSame(nixos, Installation.of(Distribution.NIXOS, SandboxMode.HYBRID));
        assertFalse(nixos.hasX86Support());
    }

    @Test
    public void idsLookUpTheSameInstallation() {
        for (Installation i : Installation.values()) assertSame(i, Installation.of(i.id));
        assertSame(Installation.DEFAULT, Installation.of("no-such-installation"));
        assertEquals("debian-gvisor", Installation.of(Distribution.DEBIAN, SandboxMode.GVISOR).id);
        assertEquals("rootfs-hybrid", Installation.of(Distribution.DEBIAN, SandboxMode.HYBRID).dir);
    }

    @Test
    public void x86SupportNeedsProot() {
        assertTrue(Installation.of(Distribution.DEBIAN, SandboxMode.HYBRID).hasX86Support());
        assertFalse(Installation.of(Distribution.DEBIAN, SandboxMode.GVISOR).hasX86Support());
        assertFalse(Installation.of(Distribution.ARCH, SandboxMode.PROOT).hasX86Support());
    }
}
