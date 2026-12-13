import Shared

// UNVERIFIED: written on Windows, never compiled.

/// Hands the Swift implementations to the shared code. Call once, before the first screen is made.
enum Bridges {
    static func register() {
        IosBridges.shared.camera = CameraBridge()
        IosBridges.shared.detector = DetectorBridge()
        IosBridges.shared.speech = SpeechBridge()
    }
}
