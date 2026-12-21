import CryptoKit
import Foundation
import Security

/// An RSA key a distribution signs its archives with.
struct PGPKey: Sendable {
    let fingerprint: String
    let modulusHex: String
}

/// A detached OpenPGP v4 RSA signature of binary data (RFC 4880), checked against one known key, as
/// PgpSignature.java on Android. Feed the signed data to update as it is read, then call verify.
final class PGPSignature: @unchecked Sendable {
    enum Failure: Error { case format(String) }

    private enum Hasher {
        case sha256(SHA256), sha384(SHA384), sha512(SHA512)
    }

    private var hasher: Hasher
    private let algorithm: SecKeyAlgorithm
    private let hashedPart: Data
    private let value: Data
    private let key: SecKey
    private let modulusBytes: Int

    /// packet: the signature (binary, or ASCII armored).
    init(_ packetOrArmor: Data, key pgpKey: PGPKey) throws {
        let packet = try Self.dearmor(packetOrArmor)
        let p = [UInt8](packet)
        var i = 0
        func byte() throws -> Int {
            guard i < p.count else { throw Failure.format("Truncated signature") }
            defer { i += 1 }
            return Int(p[i])
        }
        func int(_ n: Int, _ b: [UInt8], _ off: Int) throws -> Int {
            guard off + n <= b.count else { throw Failure.format("Truncated signature") }
            return b[off..<off + n].reduce(0) { $0 << 8 | Int($1) }
        }
        let header = try byte()
        guard header & 0x80 != 0 else { throw Failure.format("Not an OpenPGP packet") }
        var tag: Int
        var length: Int
        if header & 0x40 != 0 {
            tag = header & 0x3f
            let first = try byte()
            if first < 192 {
                length = first
            } else if first < 224 {
                length = ((first - 192) << 8) + (try byte()) + 192
            } else if first == 255 {
                length = try int(4, p, i)
                i += 4
            } else {
                throw Failure.format("Partial packet lengths are not supported")
            }
        } else {
            tag = (header >> 2) & 0x0f
            let lengthType = header & 3
            guard lengthType != 3 else { throw Failure.format("Indeterminate packet length") }
            let n = 1 << lengthType
            length = try int(n, p, i)
            i += n
        }
        guard tag == 2, i + length <= p.count else { throw Failure.format("Not a signature packet") }
        let b = Array(p[i..<i + length])
        guard b.count >= 6, b[0] == 4 else { throw Failure.format("Not a version 4 signature") }
        guard b[1] == 0 else { throw Failure.format("Not a signature of binary data") }
        guard b[2] == 1 || b[2] == 3 else { throw Failure.format("Not an RSA signature") }
        switch b[3] {
        case 8: hasher = .sha256(SHA256()); algorithm = .rsaSignatureDigestPKCS1v15SHA256
        case 9: hasher = .sha384(SHA384()); algorithm = .rsaSignatureDigestPKCS1v15SHA384
        case 10: hasher = .sha512(SHA512()); algorithm = .rsaSignatureDigestPKCS1v15SHA512
        default: throw Failure.format("Unsupported hash algorithm \(b[3])")
        }
        let hashedLength = try int(2, b, 4)
        guard 6 + hashedLength <= b.count else { throw Failure.format("Truncated signature") }
        hashedPart = Data(b[0..<6 + hashedLength])
        guard try Self.issuerFingerprint(Array(hashedPart), 6).caseInsensitiveCompare(pgpKey.fingerprint) == .orderedSame else {
            throw Failure.format("Signed by another key")
        }
        var o = 6 + hashedLength
        o += 2 + (try int(2, b, o)) // unhashed subpackets
        o += 2 // the hash's first two bytes
        let bits = try int(2, b, o)
        guard o + 2 + (bits + 7) / 8 <= b.count else { throw Failure.format("Truncated signature") }
        value = Data(b[o + 2..<o + 2 + (bits + 7) / 8])
        let modulus = Self.hexBytes(pgpKey.modulusHex)
        modulusBytes = modulus.count
        var error: Unmanaged<CFError>?
        guard let k = SecKeyCreateWithData(Self.rsaPublicKeyDER(modulus: modulus, exponent: [1, 0, 1]) as CFData,
                                           [kSecAttrKeyType: kSecAttrKeyTypeRSA, kSecAttrKeyClass: kSecAttrKeyClassPublic] as CFDictionary,
                                           &error) else {
            throw Failure.format("Bad key")
        }
        key = k
    }

    func update(_ data: Data) {
        switch hasher {
        case .sha256(var h): h.update(data: data); hasher = .sha256(h)
        case .sha384(var h): h.update(data: data); hasher = .sha384(h)
        case .sha512(var h): h.update(data: data); hasher = .sha512(h)
        }
    }

    func verify() -> Bool {
        update(hashedPart)
        // Trailer: version, 0xff, length of the hashed part.
        let n = UInt32(hashedPart.count)
        update(Data([4, 0xff, UInt8(n >> 24), UInt8(n >> 16 & 0xff), UInt8(n >> 8 & 0xff), UInt8(n & 0xff)]))
        let digest: Data
        switch hasher {
        case .sha256(let h): digest = Data(h.finalize())
        case .sha384(let h): digest = Data(h.finalize())
        case .sha512(let h): digest = Data(h.finalize())
        }
        // MPIs drop leading zero bytes; the RSA signature is as long as the modulus.
        let padded = Data(count: max(0, modulusBytes - value.count)) + value
        return SecKeyVerifySignature(key, algorithm, digest as CFData, padded as CFData, nil)
    }

    /// The issuer fingerprint subpacket (type 33) of the hashed subpackets, in hex.
    private static func issuerFingerprint(_ b: [UInt8], _ start: Int) throws -> String {
        var o = start
        while o < b.count {
            var len = Int(b[o]); o += 1
            if len >= 192 && len < 255 {
                guard o < b.count else { break }
                len = ((len - 192) << 8) + Int(b[o]) + 192; o += 1
            } else if len == 255 {
                guard o + 4 <= b.count else { break }
                len = b[o..<o + 4].reduce(0) { $0 << 8 | Int($1) }; o += 4
            }
            guard len > 0, o + len <= b.count else { throw Failure.format("Bad signature subpacket") }
            if b[o] & 0x7f == 33 && len == 22 && b[o + 1] == 4 {
                return b[o + 2..<o + len].map { String(format: "%02X", $0) }.joined()
            }
            o += len
        }
        return ""
    }

    /// ASCII armor's base64 body; binary data as it is.
    static func dearmor(_ data: Data) throws -> Data {
        guard let text = String(data: data, encoding: .utf8), text.contains("-----BEGIN PGP SIGNATURE-----") else {
            return data
        }
        var body = ""
        var inBody = false
        for line in text.components(separatedBy: .newlines) {
            let l = line.trimmingCharacters(in: .whitespaces)
            if l.hasPrefix("-----BEGIN") { inBody = false; continue }
            if l.hasPrefix("-----END") || l.hasPrefix("=") { if inBody { break } else { continue } }
            if !inBody {
                if l.isEmpty { inBody = true }
                continue
            }
            body += l
        }
        guard let decoded = Data(base64Encoded: body) else { throw Failure.format("Bad armor") }
        return decoded
    }

    private static func hexBytes(_ hex: String) -> [UInt8] {
        var out: [UInt8] = []
        var it = hex.makeIterator()
        while let a = it.next(), let b = it.next() {
            out.append(UInt8(String([a, b]), radix: 16)!)
        }
        return out
    }

    /// PKCS #1 RSAPublicKey: SEQUENCE { INTEGER n, INTEGER e }.
    private static func rsaPublicKeyDER(modulus: [UInt8], exponent: [UInt8]) -> Data {
        func length(_ n: Int) -> [UInt8] {
            if n < 0x80 { return [UInt8(n)] }
            var bytes: [UInt8] = []
            var v = n
            while v > 0 { bytes.insert(UInt8(v & 0xff), at: 0); v >>= 8 }
            return [0x80 | UInt8(bytes.count)] + bytes
        }
        func integer(_ v: [UInt8]) -> [UInt8] {
            let body = (v.first ?? 0) & 0x80 != 0 ? [0] + v : v
            return [0x02] + length(body.count) + body
        }
        let seq = integer(modulus) + integer(exponent)
        return Data([0x30] + length(seq.count) + seq)
    }
}
