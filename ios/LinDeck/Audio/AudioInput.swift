import AVFoundation
import Foundation

/// iOS audio input for Linux, as AudioInput.java on Android: the input device's sound, converted to
/// s16le, 48000 Hz, stereo, to the audio port, which lindeck-agent writes to the pipe source of the VM's
/// PulseAudio ("iOS Audio Input"). Recording needs the microphone permission.
final class AudioInput: @unchecked Sendable {
    static var enabled: Bool {
        get { UserDefaults.standard.bool(forKey: "audioInput") }
        set { UserDefaults.standard.set(newValue, forKey: "audioInput") }
    }

    private let engine = AVAudioEngine()
    private var converter: AVAudioConverter?
    private weak var socket: UnixSocket?
    private let output = AVAudioFormat(commonFormat: .pcmFormatInt16, sampleRate: 48000, channels: 2, interleaved: true)!

    /// Starts recording to socket; false without the microphone permission.
    func start(socket: UnixSocket) async -> Bool {
        guard await AVAudioApplication.requestRecordPermission() else { return false }
        self.socket = socket
        let input = engine.inputNode
        let format = input.outputFormat(forBus: 0)
        guard format.sampleRate > 0, let converter = AVAudioConverter(from: format, to: output) else { return false }
        self.converter = converter
        input.installTap(onBus: 0, bufferSize: 960, format: format) { [weak self] buffer, _ in
            self?.convert(buffer)
        }
        do {
            try engine.start()
            return true
        } catch {
            input.removeTap(onBus: 0)
            return false
        }
    }

    func stop() {
        engine.inputNode.removeTap(onBus: 0)
        engine.stop()
    }

    private func convert(_ buffer: AVAudioPCMBuffer) {
        guard let converter, let socket else { return }
        let ratio = output.sampleRate / buffer.format.sampleRate
        let capacity = AVAudioFrameCount(Double(buffer.frameLength) * ratio) + 16
        guard let out = AVAudioPCMBuffer(pcmFormat: output, frameCapacity: capacity) else { return }
        var given = false
        var error: NSError?
        converter.convert(to: out, error: &error) { _, status in
            if given {
                status.pointee = .noDataNow
                return nil
            }
            given = true
            status.pointee = .haveData
            return buffer
        }
        guard error == nil, out.frameLength > 0, let data = out.int16ChannelData else { return }
        // Interleaved: one buffer of frames × 2 samples.
        socket.write(Data(bytes: data[0], count: Int(out.frameLength) * 4))
    }
}
