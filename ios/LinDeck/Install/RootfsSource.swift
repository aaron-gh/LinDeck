import CryptoKit
import Foundation

/// Downloads an installation's root file system to its downloads folder, with install.list for the
/// VM's initramfs (ios/guest/initramfs/init), as RootfsInstaller.java and ArchImage.java download it
/// on Android: Docker Hub's images (layers checked by digest), Arch Linux ARM's archive, Gentoo's
/// stage 3 and NixOS's container image (checked by signature), LinDeck's image (checked by SHA-256).
struct RootfsSource {
    enum Failure: LocalizedError {
        case message(String)
        var errorDescription: String? {
            switch self { case .message(let m): return m }
        }
    }

    let installation: Installation
    /// The share downloaded, 0 to 1, and what is downloading.
    let progress: @Sendable (Double, String) -> Void

    private static let registry = "https://registry-1.docker.io/v2/"
    private static let archMirrors = ["https://fl.us.mirror.archlinuxarm.org", "https://de3.mirror.archlinuxarm.org",
                                      "https://ca.us.mirror.archlinuxarm.org"]
    private static let archArchive = "/os/ArchLinuxARM-aarch64-latest.tar.gz"
    private static let gentooBase = "https://distfiles.gentoo.org/releases/arm64/autobuilds/"
    private static let nixosBase = "https://images.linuxcontainers.org/images/nixos/26.11/arm64/default/"
    private static let imageBase = "https://github.com/aaron-gh/LinDeck/releases/download/image-arch/"

    func download() async throws {
        let dir = installation.downloads
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        FileManager.default.removeContents(of: dir)
        let lines: [String]
        if installation.image {
            lines = try await image(dir)
        } else if let docker = installation.distribution.dockerImage {
            lines = try await dockerImage(docker.repository, docker.tag, dir)
        } else {
            switch installation.distribution {
            case .arch: lines = try await arch(dir)
            case .gentoo: lines = try await gentoo(dir)
            case .nixos: lines = try await nixos(dir)
            default: throw Failure.message("No source for \(installation.label)")
            }
        }
        try (lines.joined(separator: "\n") + "\n").write(to: dir.appendingPathComponent("install.list"),
                                                         atomically: true, encoding: .utf8)
    }

    // MARK: - Sources

    private func dockerImage(_ repository: String, _ tag: String, _ dir: URL) async throws -> [String] {
        let tokenURL = URL(string: "https://auth.docker.io/token?service=registry.docker.io&scope=repository:\(repository):pull")!
        let tokenJSON = try JSONSerialization.jsonObject(with: try await data(tokenURL)) as? [String: Any]
        guard let token = tokenJSON?["token"] as? String else { throw Failure.message("Docker Hub: no token") }
        let auth = ["Authorization": "Bearer \(token)"]
        let accept = "application/vnd.oci.image.index.v1+json, application/vnd.docker.distribution.manifest.list.v2+json, "
            + "application/vnd.oci.image.manifest.v1+json, application/vnd.docker.distribution.manifest.v2+json"
        let base = Self.registry + repository
        var manifest = try json(try await data(URL(string: "\(base)/manifests/\(tag)")!, headers: auth.merging(["Accept": accept]) { a, _ in a }))
        if let list = manifest["manifests"] as? [[String: Any]] {
            guard let arm64 = list.first(where: {
                let p = $0["platform"] as? [String: Any]
                return p?["architecture"] as? String == "arm64" && (p?["variant"] as? String ?? "v8") == "v8"
            }), let digest = arm64["digest"] as? String else { throw Failure.message("\(repository): no arm64 image") }
            manifest = try json(try await data(URL(string: "\(base)/manifests/\(digest)")!, headers: auth.merging(["Accept": accept]) { a, _ in a }))
        }
        guard let layers = manifest["layers"] as? [[String: Any]] else { throw Failure.message("\(repository): no layers") }
        let total = layers.reduce(Int64(0)) { $0 + (($1["size"] as? NSNumber)?.int64Value ?? 0) }
        var done: Int64 = 0
        var lines: [String] = []
        for (i, layer) in layers.enumerated() {
            guard let digest = layer["digest"] as? String, digest.hasPrefix("sha256:") else { continue }
            let zstd = (layer["mediaType"] as? String ?? "").contains("zstd")
            let file = "layer\(i).tar.\(zstd ? "zst" : "gz")"
            var hash = SHA256()
            let size = try await download(URL(string: "\(base)/blobs/\(digest)")!, to: dir.appendingPathComponent(file),
                                          headers: auth, label: installation.label, offset: done, total: total) { hash.update(data: $0) }
            done += size
            let hex = hash.finalize().map { String(format: "%02x", $0) }.joined()
            guard "sha256:" + hex == digest else { throw Failure.message("\(file): digest doesn't match") }
            lines.append("layer \(file)")
        }
        return lines
    }

    private func arch(_ dir: URL) async throws -> [String] {
        var lastError: Error = Failure.message("No mirror")
        for mirror in Self.archMirrors {
            do {
                let signature = try PGPSignature(try await data(URL(string: mirror + Self.archArchive + ".sig")!), key: SigningKeys.arch)
                _ = try await download(URL(string: mirror + Self.archArchive)!, to: dir.appendingPathComponent("rootfs.tar.gz"),
                                       label: installation.label) { signature.update($0) }
                guard signature.verify() else { throw Failure.message("Arch Linux ARM: signature mismatch") }
                return ["tar rootfs.tar.gz"]
            } catch {
                lastError = error
            }
        }
        throw lastError
    }

    private func gentoo(_ dir: URL) async throws -> [String] {
        let index = String(decoding: try await data(URL(string: Self.gentooBase + "latest-stage3-arm64-systemd.txt")!), as: UTF8.self)
        guard let path = index.split(separator: "\n").compactMap({ line -> String? in
            let parts = line.trimmingCharacters(in: .whitespaces).split(separator: " ")
            guard parts.count == 2, parts[0].contains("/stage3-arm64-systemd-"), parts[0].hasSuffix(".tar.xz") else { return nil }
            return String(parts[0])
        }).first else { throw Failure.message("No stage 3 in Gentoo's index") }
        let signature = try PGPSignature(try await data(URL(string: Self.gentooBase + path + ".asc")!), key: SigningKeys.gentoo)
        _ = try await download(URL(string: Self.gentooBase + path)!, to: dir.appendingPathComponent("stage3.tar.xz"),
                               label: installation.label) { signature.update($0) }
        guard signature.verify() else { throw Failure.message("Gentoo stage 3: signature mismatch") }
        return ["tar stage3.tar.xz"]
    }

    private func nixos(_ dir: URL) async throws -> [String] {
        let listing = String(decoding: try await data(URL(string: Self.nixosBase)!), as: UTF8.self)
        let regex = try NSRegularExpression(pattern: "href=\"([0-9]{8}_[0-9]{2}%3A[0-9]{2})/\"")
        let builds = regex.matches(in: listing, range: NSRange(listing.startIndex..., in: listing)).compactMap {
            Range($0.range(at: 1), in: listing).map { String(listing[$0]) }
        }
        guard let build = builds.max() else { throw Failure.message("No NixOS build") }
        let url = Self.nixosBase + build + "/rootfs.squashfs"
        let signature = try PGPSignature(try await data(URL(string: url + ".asc")!), key: SigningKeys.linuxContainers)
        _ = try await download(URL(string: url)!, to: dir.appendingPathComponent("rootfs.squashfs"),
                               label: installation.label) { signature.update($0) }
        guard signature.verify() else { throw Failure.message("NixOS image: signature mismatch") }
        return ["squashfs rootfs.squashfs"]
    }

    /// LinDeck's Arch Linux ARM image: image.json's parts, each checked by SHA-256, joined into one
    /// archive as they download. The archive is an installation export (files under rootfs/).
    private func image(_ dir: URL) async throws -> [String] {
        let info = try json(try await data(URL(string: Self.imageBase + "image.json")!))
        guard let parts = info["parts"] as? [[String: Any]], !parts.isEmpty else { throw Failure.message("image.json: no parts") }
        let total = parts.reduce(Int64(0)) { $0 + (($1["size"] as? NSNumber)?.int64Value ?? 0) }
        let target = dir.appendingPathComponent("image.tar.zst")
        FileManager.default.createFile(atPath: target.path, contents: nil)
        var done: Int64 = 0
        for part in parts {
            guard let file = part["file"] as? String, let sha = (part["sha256"] as? String)?.lowercased(),
                  file.range(of: #"^lindeck-arch-image-[0-9-]+\.tar\.zst\.[0-9]{3}$"#, options: .regularExpression) != nil else {
                throw Failure.message("image.json: a part without name or SHA-256")
            }
            var hash = SHA256()
            let size = try await download(URL(string: Self.imageBase + file)!, to: target, append: true,
                                          label: installation.label, offset: done, total: total) { hash.update(data: $0) }
            done += size
            guard hash.finalize().map({ String(format: "%02x", $0) }).joined() == sha else {
                throw Failure.message("\(file): SHA-256 doesn't match")
            }
        }
        return ["export image.tar.zst"]
    }

    // MARK: - HTTP

    private func data(_ url: URL, headers: [String: String] = [:]) async throws -> Data {
        var req = URLRequest(url: url)
        headers.forEach { req.setValue($1, forHTTPHeaderField: $0) }
        let (data, response) = try await URLSession.shared.data(for: req)
        guard (response as? HTTPURLResponse)?.statusCode == 200 else {
            throw Failure.message("\(url.lastPathComponent): HTTP \((response as? HTTPURLResponse)?.statusCode ?? 0)")
        }
        return data
    }

    private func json(_ data: Data) throws -> [String: Any] {
        guard let obj = try JSONSerialization.jsonObject(with: data) as? [String: Any] else { throw Failure.message("Bad JSON") }
        return obj
    }

    /// Downloads url to file (appended with append), passing each chunk to consume; the bytes written.
    @discardableResult
    private func download(_ url: URL, to file: URL, append: Bool = false, headers: [String: String] = [:], label: String,
                          offset: Int64 = 0, total: Int64 = 0, consume: (Data) -> Void) async throws -> Int64 {
        var req = URLRequest(url: url)
        headers.forEach { req.setValue($1, forHTTPHeaderField: $0) }
        let (bytes, response) = try await URLSession.shared.bytes(for: req)
        guard (response as? HTTPURLResponse)?.statusCode == 200 else {
            throw Failure.message("\(url.lastPathComponent): HTTP \((response as? HTTPURLResponse)?.statusCode ?? 0)")
        }
        let size = total > 0 ? total : max(response.expectedContentLength, 1)
        if !append { FileManager.default.createFile(atPath: file.path, contents: nil) }
        let handle = try FileHandle(forWritingTo: file)
        defer { try? handle.close() }
        if append { try handle.seekToEnd() }
        var written: Int64 = 0
        var chunk = Data(capacity: 1 << 20)
        var lastReport = Date.distantPast
        for try await byte in bytes {
            chunk.append(byte)
            if chunk.count >= 1 << 20 {
                consume(chunk)
                try handle.write(contentsOf: chunk)
                written += Int64(chunk.count)
                chunk.removeAll(keepingCapacity: true)
                if Date().timeIntervalSince(lastReport) > 0.5 {
                    lastReport = Date()
                    progress(Double(offset + written) / Double(size), "Downloading \(label)")
                }
                try Task.checkCancellation()
            }
        }
        if !chunk.isEmpty {
            consume(chunk)
            try handle.write(contentsOf: chunk)
            written += Int64(chunk.count)
        }
        progress(Double(offset + written) / Double(size), "Downloading \(label)")
        return written
    }
}

extension FileManager {
    /// Removes the files in a folder and keeps the folder (a VM's 9p share keeps it open).
    func removeContents(of dir: URL) {
        for url in (try? contentsOfDirectory(at: dir, includingPropertiesForKeys: nil)) ?? [] {
            try? removeItem(at: url)
        }
    }
}
