package io.github.aaron_gh.lindeck;

import java.io.IOException;
import java.math.BigInteger;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.RSAPublicKeySpec;
import java.util.Arrays;
import java.util.Locale;

/**
 * A detached OpenPGP v4 RSA signature of binary data (RFC 4880), checked against one known key. Feed
 * the signed data to {@link #update} as it is read, then call {@link #verify}.
 */
final class PgpSignature {
    private final byte[] hashedPart;
    private final byte[] value;
    private final Signature verifier;
    private final int modulusBytes;

    /**
     * @param packet the .sig file: one signature packet.
     * @param fingerprint the key's v4 fingerprint, in hex; the signature must name it as its issuer.
     */
    PgpSignature(byte[] packet, String fingerprint, BigInteger modulus, BigInteger exponent) throws IOException {
        int i = 0;
        int header = packet[i++] & 0xff;
        if ((header & 0x80) == 0) throw new IOException("Not an OpenPGP packet");
        int tag;
        int length;
        if ((header & 0x40) != 0) {
            tag = header & 0x3f;
            int first = packet[i++] & 0xff;
            if (first < 192) {
                length = first;
            } else if (first < 224) {
                length = ((first - 192) << 8) + (packet[i++] & 0xff) + 192;
            } else if (first == 255) {
                length = readInt(packet, i, 4);
                i += 4;
            } else {
                throw new IOException("Partial packet lengths are not supported");
            }
        } else {
            tag = (header >> 2) & 0x0f;
            int lengthType = header & 3;
            if (lengthType == 3) throw new IOException("Indeterminate packet length");
            int n = 1 << lengthType;
            length = readInt(packet, i, n);
            i += n;
        }
        if (tag != 2) throw new IOException("Not a signature packet");
        byte[] b = Arrays.copyOfRange(packet, i, i + length);
        if (b.length < 6 || b[0] != 4) throw new IOException("Not a version 4 signature");
        if (b[1] != 0) throw new IOException("Not a signature of binary data");
        if (b[2] != 1 && b[2] != 3) throw new IOException("Not an RSA signature");
        String hash;
        switch (b[3]) {
            case 8: hash = "SHA256withRSA"; break;
            case 9: hash = "SHA384withRSA"; break;
            case 10: hash = "SHA512withRSA"; break;
            default: throw new IOException("Unsupported hash algorithm " + b[3]);
        }
        int hashedLength = readInt(b, 4, 2);
        hashedPart = Arrays.copyOfRange(b, 0, 6 + hashedLength);
        if (!issuerFingerprint(hashedPart, 6).equalsIgnoreCase(fingerprint)) {
            throw new IOException("Signed by another key");
        }
        int o = 6 + hashedLength;
        o += 2 + readInt(b, o, 2); // unhashed subpackets
        o += 2; // the hash's first two bytes
        int bits = readInt(b, o, 2);
        value = Arrays.copyOfRange(b, o + 2, o + 2 + (bits + 7) / 8);
        modulusBytes = (modulus.bitLength() + 7) / 8;
        try {
            PublicKey key = KeyFactory.getInstance("RSA").generatePublic(new RSAPublicKeySpec(modulus, exponent));
            verifier = Signature.getInstance(hash);
            verifier.initVerify(key);
        } catch (GeneralSecurityException e) {
            throw new IOException(e);
        }
    }

    void update(byte[] data, int off, int len) {
        try {
            verifier.update(data, off, len);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    boolean verify() {
        try {
            verifier.update(hashedPart);
            // Trailer: version, 0xff, length of the hashed part.
            verifier.update(new byte[]{4, (byte) 0xff, (byte) (hashedPart.length >>> 24),
                    (byte) (hashedPart.length >>> 16), (byte) (hashedPart.length >>> 8), (byte) hashedPart.length});
            // MPIs drop leading zero bytes; the RSA signature is as long as the modulus.
            byte[] padded = new byte[Math.max(modulusBytes, value.length)];
            System.arraycopy(value, 0, padded, padded.length - value.length, value.length);
            return verifier.verify(padded);
        } catch (GeneralSecurityException e) {
            return false;
        }
    }

    /** The issuer fingerprint subpacket (type 33) of the hashed subpackets, in hex; empty if none. */
    private static String issuerFingerprint(byte[] b, int start) throws IOException {
        int o = start;
        while (o < b.length) {
            int len = b[o++] & 0xff;
            if (len >= 192 && len < 255) {
                len = ((len - 192) << 8) + (b[o++] & 0xff) + 192;
            } else if (len == 255) {
                len = readInt(b, o, 4);
                o += 4;
            }
            if (len == 0 || o + len > b.length) throw new IOException("Bad signature subpacket");
            int type = b[o] & 0x7f;
            if (type == 33 && len == 22 && b[o + 1] == 4) {
                StringBuilder sb = new StringBuilder();
                for (int k = o + 2; k < o + len; k++) sb.append(String.format(Locale.ROOT, "%02X", b[k] & 0xff));
                return sb.toString();
            }
            o += len;
        }
        return "";
    }

    private static int readInt(byte[] b, int off, int n) throws IOException {
        if (off + n > b.length) throw new IOException("Truncated signature");
        int v = 0;
        for (int k = 0; k < n; k++) v = (v << 8) | (b[off + k] & 0xff);
        return v;
    }
}
