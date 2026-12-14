import AVFoundation
import UIKit
import Shared

// UNVERIFIED: written on Windows, never compiled. See HANDOFF.md ("iOS milestone 2").
// Mirrors the Android CameraX setup: back camera, about 4:3 / 960 pixels wide, newest frame only, upright frames, letter-boxed preview.

final class CameraBridge: NSObject, IosCameraBridge {
    func makeSession() -> IosCameraSession {
        CameraSession()
    }
}

/// A view whose layer is the live camera picture.
final class PreviewView: UIView {
    override class var layerClass: AnyClass { AVCaptureVideoPreviewLayer.self }

    var previewLayer: AVCaptureVideoPreviewLayer { layer as! AVCaptureVideoPreviewLayer }

    var onLayout: (() -> Void)?

    override func layoutSubviews() {
        super.layoutSubviews()
        onLayout?()
    }
}

final class CameraSession: NSObject, IosCameraSession, AVCaptureVideoDataOutputSampleBufferDelegate {
    private static let zoomLimit = 10.0
    private static let frameWidth = 960

    private let session = AVCaptureSession()
    private let output = AVCaptureVideoDataOutput()
    private let frameQueue = DispatchQueue(label: "opendarts.camera.frames")
    private let configQueue = DispatchQueue(label: "opendarts.camera.config")
    private let preview = PreviewView()
    private let device = AVCaptureDevice.default(.builtInWideAngleCamera, for: .video, position: .back)
    private var sink: IosFrameSink?
    private var configured = false

    override init() {
        super.init()
        preview.backgroundColor = .black
        preview.previewLayer.session = session
        // FIT, so view coordinates map linearly to frame coordinates.
        preview.previewLayer.videoGravity = .resizeAspect
        preview.onLayout = { [weak self] in self?.updateOrientation() }
    }

    func previewView() -> UIView { preview }

    func minZoom() -> Double { 1.0 }

    func maxZoom() -> Double {
        guard let device = device else { return 1.0 }
        return max(1.0, min(Double(device.maxAvailableVideoZoomFactor), CameraSession.zoomLimit))
    }

    func setZoom(ratio: Double) {
        guard let device = device else { return }
        configQueue.async {
            do {
                try device.lockForConfiguration()
                device.videoZoomFactor = CGFloat(max(1.0, min(ratio, self.maxZoom())))
                device.unlockForConfiguration()
            } catch {}
        }
    }

    func start(sink: IosFrameSink) {
        self.sink = sink
        DispatchQueue.main.async {
            UIApplication.shared.isIdleTimerDisabled = true
            self.updateOrientation()
        }
        configQueue.async {
            self.configureOnce()
            if !self.session.isRunning { self.session.startRunning() }
            DispatchQueue.main.async { self.updateOrientation() }
        }
    }

    func stop() {
        sink = nil
        DispatchQueue.main.async { UIApplication.shared.isIdleTimerDisabled = false }
        configQueue.async {
            if self.session.isRunning { self.session.stopRunning() }
        }
    }

    // MARK: - Setup

    private func configureOnce() {
        guard !configured, let device = device, let input = try? AVCaptureDeviceInput(device: device) else { return }
        configured = true
        session.beginConfiguration()
        session.sessionPreset = .hd1280x720
        if session.canAddInput(input) { session.addInput(input) }
        output.videoSettings = [kCVPixelBufferPixelFormatTypeKey as String: kCVPixelFormatType_32BGRA]
        output.alwaysDiscardsLateVideoFrames = true
        output.setSampleBufferDelegate(self, queue: frameQueue)
        if session.canAddOutput(output) { session.addOutput(output) }
        session.commitConfiguration()
        chooseFormat(of: device)
    }

    /// The smallest 4:3 format that is at least 960 wide and can do 30 frames a second; the 720p preset stays if there is none.
    private func chooseFormat(of device: AVCaptureDevice) {
        let candidates = device.formats.filter { format in
            let size = CMVideoFormatDescriptionGetDimensions(format.formatDescription)
            let width = Int(size.width), height = Int(size.height)
            return width * 3 == height * 4 && width >= CameraSession.frameWidth && width <= 2000
                && format.videoSupportedFrameRateRanges.contains { $0.maxFrameRate >= 30 && $0.minFrameRate <= 30 }
        }
        guard let best = candidates.min(by: {
            CMVideoFormatDescriptionGetDimensions($0.formatDescription).width < CMVideoFormatDescriptionGetDimensions($1.formatDescription).width
        }) else { return }
        do {
            try device.lockForConfiguration()
            device.activeFormat = best
            device.activeVideoMinFrameDuration = CMTime(value: 1, timescale: 30)
            device.activeVideoMaxFrameDuration = CMTime(value: 1, timescale: 30)
            device.unlockForConfiguration()
        } catch {}
    }

    /// Keeps both the preview and the delivered frames upright when the phone is turned. Main thread only.
    private func updateOrientation() {
        let orientation: AVCaptureVideoOrientation
        switch preview.window?.windowScene?.interfaceOrientation {
        case .landscapeLeft: orientation = .landscapeLeft
        case .landscapeRight: orientation = .landscapeRight
        case .portraitUpsideDown: orientation = .portraitUpsideDown
        default: orientation = .portrait
        }
        if let connection = preview.previewLayer.connection, connection.isVideoOrientationSupported {
            connection.videoOrientation = orientation
        }
        if let connection = output.connection(with: .video), connection.isVideoOrientationSupported {
            connection.videoOrientation = orientation
        }
    }

    // MARK: - Frames

    func captureOutput(_ output: AVCaptureOutput, didOutput sampleBuffer: CMSampleBuffer, from connection: AVCaptureConnection) {
        guard let sink = sink, let buffer = CMSampleBufferGetImageBuffer(sampleBuffer) else { return }
        CVPixelBufferLockBaseAddress(buffer, .readOnly)
        defer { CVPixelBufferUnlockBaseAddress(buffer, .readOnly) }
        sink.onFrame(frame: BridgeFrame(buffer: buffer, targetWidth: CameraSession.frameWidth))
    }
}

/// One camera frame (BGRA), valid only while the pixel buffer stays locked, that is during the sink call.
/// The grey and colour pictures are cut down to the target width by picking the nearest pixel, and only built when asked for.
final class BridgeFrame: NSObject, IosCameraFrame {
    private let buffer: CVPixelBuffer
    private let sourceWidth: Int
    private let sourceHeight: Int
    private let outWidth: Int
    private let outHeight: Int

    init(buffer: CVPixelBuffer, targetWidth: Int) {
        self.buffer = buffer
        sourceWidth = CVPixelBufferGetWidth(buffer)
        sourceHeight = CVPixelBufferGetHeight(buffer)
        outWidth = min(targetWidth, sourceWidth)
        outHeight = max(1, sourceHeight * outWidth / sourceWidth)
        super.init()
    }

    func width() -> Int32 { Int32(outWidth) }

    func height() -> Int32 { Int32(outHeight) }

    func gray() -> Data { sample(channels: 1) }

    func rgb() -> Data { sample(channels: 3) }

    private func sample(channels: Int) -> Data {
        guard let base = CVPixelBufferGetBaseAddress(buffer) else { return Data() }
        let stride = CVPixelBufferGetBytesPerRow(buffer)
        var columns = [Int]()
        columns.reserveCapacity(outWidth)
        for x in 0..<outWidth {
            let sourceX: Int = x * sourceWidth / outWidth
            columns.append(sourceX * 4)
        }
        var result = [UInt8](repeating: 0, count: outWidth * outHeight * channels)
        result.withUnsafeMutableBufferPointer { out in
            var o = 0
            for y in 0..<outHeight {
                let sourceY: Int = y * sourceHeight / outHeight
                let rowOffset: Int = sourceY * stride
                let row = base.advanced(by: rowOffset).assumingMemoryBound(to: UInt8.self)
                for offset in columns {
                    let b: Int = Int(row[offset])
                    let g: Int = Int(row[offset + 1])
                    let r: Int = Int(row[offset + 2])
                    if channels == 1 {
                        let weighted: Int = 77 * r + 150 * g + 29 * b
                        out[o] = UInt8(weighted >> 8)
                    } else {
                        out[o] = UInt8(r)
                        out[o + 1] = UInt8(g)
                        out[o + 2] = UInt8(b)
                    }
                    o += channels
                }
            }
        }
        return Data(result)
    }
}
