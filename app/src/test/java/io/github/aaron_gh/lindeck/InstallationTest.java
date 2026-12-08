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
        assertEquals(Distribution.values().length * SandboxMode.values().length, ids.size());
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
