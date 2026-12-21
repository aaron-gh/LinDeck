import AVFoundation
import Foundation
import UIKit
import UserNotifications

/// LinDeck's pairing file made on the phone (iOS 27 and later): LinDeck advertises itself as a
/// computer to pair with (_remotepairing-pairable-host._tcp, with NetService) and pairs when the user
/// picks it in Settings > Privacy & Security > Developer Mode and types the PIN LinDeck shows
/// (ios/pairing, idevice's Remote Pairing). The result is JITController.pairingFile.
@MainActor
final class PairingHost: NSObject, ObservableObject {
    enum State: Equatable {
        case idle
        case waiting
        case pin(String)
        case done
        case failed(String)
    }

    @Published private(set) var state: State = .idle

    private var host: OpaquePointer?
    private var service: NetService?
    private let keepAwake = AVAudioEngine()

    func start() {
        guard host == nil else { return }
        var port: UInt16 = 0
        var txtJSON: UnsafeMutablePointer<CChar>?
        var identifier: UnsafeMutablePointer<CChar>?
        guard let h = lp_host_new("LinDeck", "Mac17,7", &port, &txtJSON, &identifier) else {
            state = .failed("The pairing service did not start.")
            return
        }
        host = h
        let txt = txtJSON.map { String(cString: $0) } ?? "{}"
        let name = identifier.map { String(cString: $0) } ?? "LinDeck"
        lp_string_free(txtJSON)
        lp_string_free(identifier)

        let service = NetService(domain: "local.", type: "_remotepairing-pairable-host._tcp.", name: name, port: Int32(port))
        if let records = try? JSONSerialization.jsonObject(with: Data(txt.utf8)) as? [String: String] {
            service.setTXTRecord(NetService.data(fromTXTRecord: records.mapValues { Data($0.utf8) }))
        }
        service.publish()
        self.service = service
        state = .waiting
        keepRunning()
        UNUserNotificationCenter.current().requestAuthorization(options: [.alert, .sound]) { _, _ in }

        let contextBits = Int(bitPattern: Unmanaged.passRetained(self).toOpaque())
        let hostBits = Int(bitPattern: UnsafeRawPointer(h))
        Thread.detachNewThread {
            let host = OpaquePointer(bitPattern: hostBits)
            let context = UnsafeMutableRawPointer(bitPattern: contextBits)!
            var data: UnsafeMutablePointer<UInt8>?
            var length = 0
            var error: UnsafeMutablePointer<CChar>?
            let status = lp_host_accept(host, { pin, context in
                guard let pin, let context else { return }
                let text = String(cString: pin)
                let bits = Int(bitPattern: context)
                DispatchQueue.main.async {
                    Unmanaged<PairingHost>.fromOpaque(UnsafeMutableRawPointer(bitPattern: bits)!).takeUnretainedValue().showPIN(text)
                }
            }, context, &data, &length, &error)
            let file = status == 0 && data != nil ? Data(bytes: data!, count: length) : nil
            let message = error.map { String(cString: $0) } ?? "Pairing failed"
            lp_bytes_free(data, length)
            lp_string_free(error)
            DispatchQueue.main.async {
                let me = Unmanaged<PairingHost>.fromOpaque(UnsafeMutableRawPointer(bitPattern: contextBits)!).takeRetainedValue()
                me.finish(file: file, error: message)
            }
        }
    }

    func cancel() {
        if let host { lp_host_cancel(host) }
    }

    private func showPIN(_ pin: String) {
        state = .pin(pin)
        let spaced = pin.map(String.init).joined(separator: " ")
        UIAccessibility.post(notification: .announcement, argument: "PIN \(spaced)")
        let content = UNMutableNotificationContent()
        content.title = "LinDeck pairing PIN"
        content.body = spaced
        content.sound = .default
        UNUserNotificationCenter.current().add(UNNotificationRequest(identifier: "lindeck-pin", content: content, trigger: nil))
    }

    private func finish(file: Data?, error: String) {
        service?.stop()
        service = nil
        keepAwake.stop()
        if let host { lp_host_free(host) }
        host = nil
        UNUserNotificationCenter.current().removeDeliveredNotifications(withIdentifiers: ["lindeck-pin"])
        guard let file else {
            state = error == "canceled" ? .idle : .failed(error)
            return
        }
        do {
            try FileManager.default.createDirectory(at: JITController.pairingFile.deletingLastPathComponent(), withIntermediateDirectories: true)
            try file.write(to: JITController.pairingFile, options: [.atomic, .completeFileProtection])
            state = .done
        } catch {
            state = .failed(error.localizedDescription)
        }
    }

    /// Silent audio keeps LinDeck running (background mode audio) while the user is in Settings.
    private func keepRunning() {
        let session = AVAudioSession.sharedInstance()
        try? session.setCategory(.playback, options: [.mixWithOthers])
        try? session.setActive(true)
        _ = keepAwake.mainMixerNode
        keepAwake.mainMixerNode.outputVolume = 0
        try? keepAwake.start()
    }
}
