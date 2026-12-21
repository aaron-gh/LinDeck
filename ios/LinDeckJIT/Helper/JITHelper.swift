import ExtensionFoundation
import Foundation
import StikJIT

/// LinDeck's JIT helper: an ExtensionKit extension, a process of its own, that runs StikJIT for
/// LinDeck. StikJIT's calls block; they run one at a time on one serial queue.
final class JITHelperService: NSObject, JITService {
    private static let queue = DispatchQueue(label: "lindeck.jit")
    weak var connection: NSXPCConnection?

    private var client: JITClient? {
        connection?.remoteObjectProxy as? JITClient
    }

    private var root: URL {
        FileManager.default.urls(for: .libraryDirectory, in: .userDomainMask)[0].appendingPathComponent("StikJIT")
    }

    func txmState(reply: @escaping (Int) -> Void) {
        Self.queue.async {
            switch StikJIT.isTXMPresent {
            case .some(true): reply(1)
            case .some(false): reply(0)
            case .none: reply(-1)
            }
        }
    }

    func enableJIT(targetPID: Int32, pairingFile: Data, reply: @escaping (Bool, String) -> Void) {
        Self.queue.async { [self] in
            let pairing = root.appendingPathComponent("pairingFile.plist")
            do {
                try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
                try pairingFile.write(to: pairing, options: [.atomic, .completeFileProtection])
                defer { try? FileManager.default.removeItem(at: pairing) }
                let paths = DDIPaths.default(in: root.appendingPathComponent("DDI"))
                try StikJIT.enableJIT(
                    targetPID: targetPID,
                    pairingFile: pairing,
                    ddiPaths: paths,
                    script: .legacy,
                    preparationProgress: { [weak self] stage in
                        self?.client?.log(Self.describe(stage))
                    },
                    progress: { [weak self] line in
                        self?.client?.log(line)
                    }
                )
                reply(true, "JIT enabled")
            } catch {
                reply(false, error.localizedDescription)
            }
        }
    }

    func resetDiskImage(reply: @escaping (Bool, String) -> Void) {
        Self.queue.async { [self] in
            do {
                try StikJIT.resetCachedDDI(at: DDIPaths.default(in: root.appendingPathComponent("DDI")))
                reply(true, "Developer Disk Image removed")
            } catch {
                reply(false, error.localizedDescription)
            }
        }
    }

    private static func describe(_ stage: StikJIT.PreparationStage) -> String {
        switch stage {
        case .checkingReachability: return "Connecting to the device's RSD tunnel"
        case .checkingDDI: return "Checking the Developer Disk Image"
        case .downloadingDDI(let fraction, let status): return "Downloading the Developer Disk Image, \(Int(fraction * 100))%: \(status)"
        case .mountingDDI(let fraction): return "Mounting the Developer Disk Image, \(Int(fraction * 100))%"
        case .verifyingDDI: return "Checking the mounted Developer Disk Image"
        case .ready: return "The device is ready for JIT"
        @unknown default: return "\(stage)"
        }
    }
}

@main
struct LinDeckJITExtension: AppExtension {
    @AppExtensionPoint.Bind
    var extensionPoint: AppExtensionPoint {
        AppExtensionPoint.Identifier(host: "net.aaronhewitt.lindeck", name: "LinDeckJIT")
    }

    var configuration: some AppExtensionConfiguration {
        ConnectionHandler(onConnection: { connection in
            let service = JITHelperService()
            service.connection = connection
            connection.exportedInterface = NSXPCInterface(with: JITService.self)
            connection.exportedObject = service
            connection.remoteObjectInterface = NSXPCInterface(with: JITClient.self)
            connection.resume()
            return true
        })
    }
}
