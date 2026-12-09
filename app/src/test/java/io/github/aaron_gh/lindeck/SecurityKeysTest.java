package io.github.aaron_gh.lindeck;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class SecurityKeysTest {
    private static byte[] bytes(int... values) {
        byte[] b = new byte[values.length];
        for (int i = 0; i < values.length; i++) b[i] = (byte) values[i];
        return b;
    }

    /** A YubiKey's FIDO interface: usage page 0xF1D0, 64-byte input and output reports. */
    private static final byte[] FIDO = bytes(
            0x06, 0xD0, 0xF1, 0x09, 0x01, 0xA1, 0x01,
            0x09, 0x20, 0x15, 0x00, 0x26, 0xFF, 0x00, 0x75, 0x08, 0x95, 0x40, 0x81, 0x02,
            0x09, 0x21, 0x15, 0x00, 0x26, 0xFF, 0x00, 0x75, 0x08, 0x95, 0x40, 0x91, 0x02,
            0xC0);

    /** A boot keyboard with a numbered consumer control report. */
    private static final byte[] KEYBOARD = bytes(
            0x05, 0x01, 0x09, 0x06, 0xA1, 0x01, 0x85, 0x01, 0x05, 0x07, 0x19, 0xE0, 0x29, 0xE7,
            0x15, 0x00, 0x25, 0x01, 0x75, 0x01, 0x95, 0x08, 0x81, 0x02, 0xC0,
            0x05, 0x0C, 0x09, 0x01, 0xA1, 0x01, 0x85, 0x02, 0x19, 0x00, 0x2A, 0x3C, 0x02, 0xC0);

    @Test
    public void findsTheFidoUsagePage() {
        assertTrue(SecurityKeys.isFido(FIDO));
        assertFalse(SecurityKeys.isFido(KEYBOARD));
    }

    @Test
    public void findsReportIds() {
        assertFalse(SecurityKeys.numbered(FIDO));
        assertTrue(SecurityKeys.numbered(KEYBOARD));
    }

    @Test
    public void usagePageDataIsNotAnItem() {
        // A vendor usage page whose data bytes are D0 F1 is not the FIDO usage page.
        assertFalse(SecurityKeys.isFido(bytes(0x07, 0x00, 0xD0, 0xF1, 0x00, 0x09, 0x01)));
        // A long item holding 06 D0 F1 is skipped.
        assertFalse(SecurityKeys.isFido(bytes(0xFE, 0x03, 0x10, 0x06, 0xD0, 0xF1, 0x09, 0x01)));
    }

    @Test
    public void truncatedDescriptorsEnd() {
        assertFalse(SecurityKeys.isFido(bytes(0x06, 0xD0)));
        assertFalse(SecurityKeys.isFido(bytes(0xFE)));
        assertFalse(SecurityKeys.isFido(new byte[0]));
    }
}
