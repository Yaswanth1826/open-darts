import CoreML
import CoreVideo
import Foundation
import Shared

// UNVERIFIED: written on Windows, never compiled. See HANDOFF.md ("iOS milestone 2").
// The model is models/DartNet.mlpackage (training/yolox_darts/export_coreml.py): image input "images" (RGB, 1/255 scale inside the model),
// output [1, 4 + classes, 8400] with centre x/y, width/height in pixels and one score per class. The Kotlin side decodes it (YoloDecoder),
// exactly as for the Android TensorFlow Lite model, so this file only has to hand back the raw numbers as 32-bit floats.

final class DetectorBridge: NSObject, IosDetectorBridge {
    func isAvailable() -> Bool {
        Bundle.main.url(forResource: "DartNet", withExtension: "mlmodelc") != nil
    }

    func load() -> IosDetectorModel? {
        CoreMLDartModel.make()
    }
}

final class CoreMLDartModel: NSObject, IosDetectorModel {
    private let model: MLModel
    private let inputName: String
    private let outputName: String
    private let side: Int
    private let rows: Int
    private let cols: Int
    private let pixels: CVPixelBuffer
    private let lock = NSLock()

    private init(model: MLModel, inputName: String, outputName: String, side: Int, rows: Int, cols: Int, pixels: CVPixelBuffer) {
        self.model = model
        self.inputName = inputName
        self.outputName = outputName
        self.side = side
        self.rows = rows
        self.cols = cols
        self.pixels = pixels
        super.init()
    }

    /// Loads the compiled model with every compute unit allowed (Neural Engine, GPU, CPU); nil when it is missing or not shaped as expected.
    static func make() -> CoreMLDartModel? {
        guard let url = Bundle.main.url(forResource: "DartNet", withExtension: "mlmodelc") else { return nil }
        let configuration = MLModelConfiguration()
        configuration.computeUnits = .all
        guard let model = try? MLModel(contentsOf: url, configuration: configuration) else { return nil }
        let description = model.modelDescription
        guard let input = description.inputDescriptionsByName.first(where: { $0.value.type == .image }),
              let image = input.value.imageConstraint,
              image.pixelsWide == image.pixelsHigh,
              let output = description.outputDescriptionsByName.first(where: { $0.value.type == .multiArray }),
              let shape = output.value.multiArrayConstraint?.shape.map({ $0.intValue }).filter({ $0 != 1 }),
              shape.count == 2 else { return nil }
        var buffer: CVPixelBuffer?
        let attributes: [String: Any] = [kCVPixelBufferIOSurfacePropertiesKey as String: [String: Any]()]
        guard CVPixelBufferCreate(kCFAllocatorDefault, image.pixelsWide, image.pixelsHigh, kCVPixelFormatType_32BGRA, attributes as CFDictionary, &buffer) == kCVReturnSuccess,
              let pixels = buffer else { return nil }
        return CoreMLDartModel(model: model, inputName: input.key, outputName: output.key, side: image.pixelsWide, rows: shape[0], cols: shape[1], pixels: pixels)
    }

    func inputSize() -> Int32 { Int32(side) }

    func outputRows() -> Int32 { Int32(rows) }

    func outputCols() -> Int32 { Int32(cols) }

    func backend() -> String { "coreml(all)" }

    func close() {}

    /// [rgb] is side x side x 3 bytes. Returns rows x cols 32-bit floats, tightly packed, or nil when the model fails.
    func run(rgb: Data) -> Data? {
        lock.lock()
        defer { lock.unlock() }
        guard rgb.count >= side * side * 3 else { return nil }
        fillPixels(from: rgb)
        do {
            let features = try MLDictionaryFeatureProvider(dictionary: [inputName: MLFeatureValue(pixelBuffer: pixels)])
            let result = try model.prediction(from: features)
            guard let array = result.featureValue(for: outputName)?.multiArrayValue else { return nil }
            return repack(array)
        } catch {
            return nil
        }
    }

    private func fillPixels(from rgb: Data) {
        CVPixelBufferLockBaseAddress(pixels, [])
        defer { CVPixelBufferUnlockBaseAddress(pixels, []) }
        guard let base = CVPixelBufferGetBaseAddress(pixels) else { return }
        let stride = CVPixelBufferGetBytesPerRow(pixels)
        rgb.withUnsafeBytes { (source: UnsafeRawBufferPointer) in
            guard let start = source.bindMemory(to: UInt8.self).baseAddress else { return }
            for y in 0..<side {
                let destination = base.advanced(by: y * stride).assumingMemoryBound(to: UInt8.self)
                let row = start + y * side * 3
                for x in 0..<side {
                    destination[x * 4] = row[x * 3 + 2]
                    destination[x * 4 + 1] = row[x * 3 + 1]
                    destination[x * 4 + 2] = row[x * 3]
                    destination[x * 4 + 3] = 255
                }
            }
        }
    }

    /// Copies the output into rows x cols floats whatever its element type and strides are (Core ML may pad rows and answers half floats).
    private func repack(_ array: MLMultiArray) -> Data? {
        let dimensions = array.shape.enumerated().filter { $0.element.intValue != 1 }.map { $0.offset }
        guard dimensions.count == 2,
              array.shape[dimensions[0]].intValue == rows, array.shape[dimensions[1]].intValue == cols else { return nil }
        let rowStride = array.strides[dimensions[0]].intValue
        let colStride = array.strides[dimensions[1]].intValue
        var result = [Float](repeating: 0, count: rows * cols)
        let pointer = array.dataPointer
        switch array.dataType {
        case .float32:
            let source = pointer.assumingMemoryBound(to: Float.self)
            for r in 0..<rows { for c in 0..<cols { result[r * cols + c] = source[r * rowStride + c * colStride] } }
        case .float16:
            let source = pointer.assumingMemoryBound(to: UInt16.self)
            for r in 0..<rows { for c in 0..<cols { result[r * cols + c] = CoreMLDartModel.half(source[r * rowStride + c * colStride]) } }
        case .double:
            let source = pointer.assumingMemoryBound(to: Double.self)
            for r in 0..<rows { for c in 0..<cols { result[r * cols + c] = Float(source[r * rowStride + c * colStride]) } }
        default:
            return nil
        }
        return result.withUnsafeBufferPointer { Data(buffer: $0) }
    }

    /// IEEE half float to float, including the tiny and the special values.
    private static func half(_ bits: UInt16) -> Float {
        let wide: UInt32 = UInt32(bits)
        let sign: UInt32 = (wide & 0x8000) << 16
        let exponent: UInt32 = (wide >> 10) & 0x1F
        let mantissa: UInt32 = wide & 0x3FF
        if exponent == 0 {
            let scale: Float = 1.0 / 16777216.0
            let magnitude: Float = Float(mantissa) * scale
            return sign == 0 ? magnitude : -magnitude
        }
        let shifted: UInt32 = mantissa << 13
        if exponent == 31 {
            return Float(bitPattern: sign | 0x7F80_0000 | shifted)
        }
        let rebiased: UInt32 = (exponent + 112) << 23
        return Float(bitPattern: sign | rebiased | shifted)
    }
}
