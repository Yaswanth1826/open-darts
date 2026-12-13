import AVFoundation
import Foundation
import Shared

// UNVERIFIED: written on Windows, never compiled. See HANDOFF.md ("iOS milestone 2").

/// Spoken calls (AVSpeechSynthesizer) and the beeps and sound effects the shared code makes as raw samples (AVAudioPlayer).
final class SpeechBridge: NSObject, IosSpeechBridge, AVAudioPlayerDelegate {
    private let synthesizer = AVSpeechSynthesizer()
    private var players: [AVAudioPlayer] = []

    override init() {
        super.init()
        // Playback, mixed with other apps' audio, and not stopped by the silent switch.
        try? AVAudioSession.sharedInstance().setCategory(.playback, mode: .default, options: [.mixWithOthers])
        try? AVAudioSession.sharedInstance().setActive(true)
    }

    func speak(text: String, speed: Float, queue: Bool) {
        DispatchQueue.main.async {
            if !queue && self.synthesizer.isSpeaking {
                self.synthesizer.stopSpeaking(at: .immediate)
            }
            let utterance = AVSpeechUtterance(string: text)
            utterance.voice = AVSpeechSynthesisVoice(language: Locale.preferredLanguages.first ?? "en-US")
            let rate = AVSpeechUtteranceDefaultSpeechRate * speed
            utterance.rate = min(max(rate, AVSpeechUtteranceMinimumSpeechRate), AVSpeechUtteranceMaximumSpeechRate)
            self.synthesizer.speak(utterance)
        }
    }

    func stop() {
        DispatchQueue.main.async {
            self.synthesizer.stopSpeaking(at: .immediate)
        }
    }

    func play(pcm: Data, sampleRate: Int32) {
        let wav = SpeechBridge.wav(pcm: pcm, sampleRate: Int(sampleRate))
        DispatchQueue.main.async {
            guard let player = try? AVAudioPlayer(data: wav) else { return }
            player.delegate = self
            self.players.append(player)
            player.play()
        }
    }

    func audioPlayerDidFinishPlaying(_ player: AVAudioPlayer, successfully flag: Bool) {
        players.removeAll { $0 === player }
    }

    /// 16-bit mono little-endian samples with a 44-byte WAV header.
    private static func wav(pcm: Data, sampleRate: Int) -> Data {
        var data = Data()
        func text(_ s: String) { data.append(contentsOf: Array(s.utf8)) }
        func int32(_ v: Int) { var x = UInt32(v).littleEndian; withUnsafeBytes(of: &x) { data.append(contentsOf: $0) } }
        func int16(_ v: Int) { var x = UInt16(v).littleEndian; withUnsafeBytes(of: &x) { data.append(contentsOf: $0) } }
        text("RIFF"); int32(36 + pcm.count); text("WAVE")
        text("fmt "); int32(16); int16(1); int16(1); int32(sampleRate); int32(sampleRate * 2); int16(2); int16(16)
        text("data"); int32(pcm.count)
        data.append(pcm)
        return data
    }
}
