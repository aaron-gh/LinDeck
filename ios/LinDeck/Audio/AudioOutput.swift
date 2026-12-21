import AVFoundation
import Foundation

/// Linux's sound: the guest's PulseAudio pipe sink (s16le, 48000 Hz, stereo) from the audio port,
/// played with AVAudioEngine. The active audio session (background mode audio) keeps the app and the
/// VM running in the background.
final class AudioOutput: @unchecked Sendable {
    static let sampleRate = 48000.0
    private static let channels = 2
    /// More buffered than this is dropped, oldest first: speech stays current.
    private static let maxBufferedFrames = Int(sampleRate * 0.15)

    private let engine = AVAudioEngine()
    private let lock = NSLock()
    private var ring = [Int16](repeating: 0, count: 48000 * 2)
    private var readIndex = 0
    private var count = 0
    private var socket: UnixSocket?

    func start(socket: UnixSocket) throws {
        self.socket = socket
        let session = AVAudioSession.sharedInstance()
        try session.setCategory(.playAndRecord, mode: .default,
                                options: [.mixWithOthers, .defaultToSpeaker, .allowBluetoothA2DP])
        try session.setPreferredIOBufferDuration(0.01)
        try session.setActive(true)
        let format = AVAudioFormat(standardFormatWithSampleRate: Self.sampleRate, channels: AVAudioChannelCount(Self.channels))!
        let source = AVAudioSourceNode(format: format) { [weak self] _, _, frameCount, bufferList -> OSStatus in
            self?.render(frames: Int(frameCount), into: UnsafeMutableAudioBufferListPointer(bufferList))
            return noErr
        }
        engine.attach(source)
        engine.connect(source, to: engine.mainMixerNode, format: format)
        try engine.start()
        let t = Thread { [weak self] in self?.readLoop() }
        t.name = "audio"
        t.qualityOfService = .userInteractive
        t.start()
    }

    func stop() {
        engine.stop()
        socket?.close()
        socket = nil
    }

    private func readLoop() {
        guard let socket else { return }
        var carry = Data()
        while true {
            var data = socket.read(max: 8192)
            if data.isEmpty { break }
            if !carry.isEmpty {
                data = carry + data
                carry.removeAll()
            }
            let whole = data.count / 4 * 4
            if whole < data.count { carry = data.suffix(from: data.startIndex + whole) }
            data.prefix(whole).withUnsafeBytes { raw in
                write(raw.bindMemory(to: Int16.self))
            }
        }
    }

    private func write(_ samples: UnsafeBufferPointer<Int16>) {
        lock.lock()
        defer { lock.unlock() }
        let capacity = ring.count
        for s in samples {
            ring[(readIndex + count) % capacity] = Int16(littleEndian: s)
            if count < capacity {
                count += 1
            } else {
                readIndex = (readIndex + 1) % capacity
            }
        }
        let maxSamples = Self.maxBufferedFrames * Self.channels
        if count > maxSamples {
            let drop = (count - maxSamples) / Self.channels * Self.channels
            readIndex = (readIndex + drop) % capacity
            count -= drop
        }
    }

    private func render(frames: Int, into buffers: UnsafeMutableAudioBufferListPointer) {
        lock.lock()
        defer { lock.unlock() }
        let capacity = ring.count
        let left = buffers[0].mData!.assumingMemoryBound(to: Float.self)
        let right = buffers.count > 1 ? buffers[1].mData!.assumingMemoryBound(to: Float.self) : left
        for i in 0..<frames {
            if count >= 2 {
                left[i] = Float(ring[readIndex]) / 32768
                right[i] = Float(ring[(readIndex + 1) % capacity]) / 32768
                readIndex = (readIndex + 2) % capacity
                count -= 2
            } else {
                left[i] = 0
                right[i] = 0
            }
        }
    }
}
