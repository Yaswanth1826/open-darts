package com.opendarts.ui.camera

import android.content.Context
import com.opendarts.vision.ml.ColorFrame
import com.opendarts.vision.ml.DartNet
import com.opendarts.vision.ml.Detection
import com.opendarts.vision.ml.YoloDecoder
import org.tensorflow.lite.DataType
import org.tensorflow.lite.Delegate
import org.tensorflow.lite.Interpreter
import org.tensorflow.lite.nnapi.NnApiDelegate
import org.tensorflow.lite.gpu.CompatibilityList
import org.tensorflow.lite.gpu.GpuDelegate
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The trained dart detector, run with TensorFlow Lite. The model file is `assets/dartnet.tflite`
 * (see the `training` folder); without it the app falls back to the classic detection.
 */
class TfliteDartNet private constructor(private val model: ByteBuffer, private val wantGpu: Boolean, private val threads: Int) : DartNet, AutoCloseable {
    private var interpreter = Interpreter(model, Interpreter.Options().setNumThreads(threads))
    private var gpu: Delegate? = null
    private var gpuTried = false
    /** The plain processor interpreter kept next to the AI chip one, to check that the chip computes the same thing. */
    private var reference: Interpreter? = null
    private var nnapiWrong = false
    private var darkChecks = 0
    private var checkNote = "unchecked"
    private val quantised = interpreter.getInputTensor(0).dataType() != DataType.FLOAT32
    /** Quantised models are meant for the phone's AI chip (through NNAPI), so they go there on the first look. */
    private val wantAccelerator = wantGpu || quantised

    /** What the network is really running on, for the test log: the GPU may have been asked for and refused. */
    val backend: String get() = when {
        gpu is NnApiDelegate -> "nnapi($checkNote)"
        gpu != null -> "gpu"
        nnapiWrong -> "cpu$threads(nnapi wrong: $checkNote)"
        wantAccelerator && gpuTried -> "cpu$threads(${if (quantised) "nnapi" else "gpu"} refused)"
        wantAccelerator -> "cpu$threads(${if (quantised) "nnapi" else "gpu"} pending)"
        else -> "cpu$threads"
    }
    private val shape = interpreter.getInputTensor(0).shape()
    /** Models are exported either as [1, H, W, 3] or, less often, as [1, 3, H, W]. */
    private val channelsFirst = shape[1] == 3 && shape[3] != 3
    override val inputSize: Int = if (channelsFirst) shape[2] else shape[1]
    private val outputShape = interpreter.getOutputTensor(0).shape()
    private val elementBytes = if (quantised) 1 else 4
    private val input = ByteBuffer.allocateDirect(inputSize * inputSize * 3 * elementBytes).order(ByteOrder.nativeOrder())
    private val output = ByteBuffer.allocateDirect(outputShape.fold(1) { a, b -> a * b } * elementBytes).order(ByteOrder.nativeOrder())
    private val referenceOutput = ByteBuffer.allocateDirect(output.capacity()).order(ByteOrder.nativeOrder())
    private val inputQuant = interpreter.getInputTensor(0).quantizationParams()
    private val outputQuant = interpreter.getOutputTensor(0).quantizationParams()
    /** A quantised model takes pixels 0..255 as integers: q = pixel / scale + zero. */
    private val pixelToByte = ByteArray(256) { Math.round(it / inputQuant.scale + inputQuant.zeroPoint).coerceIn(-128, 127).toByte() }

    private val scratch = FloatArray(inputSize * inputSize * 3)

    @Volatile private var closed = false

    @Synchronized
    override fun run(image: ColorFrame): List<Detection> {
        if (closed) return emptyList()
        require(image.width == inputSize && image.height == inputSize)
        input.rewind()
        val rgb = image.rgb
        val values = scratch
        if (quantised) {
            val plane = inputSize * inputSize
            if (channelsFirst) {
                for (c in 0 until 3) for (i in 0 until plane) input.put(c * plane + i, pixelToByte[rgb[i * 3 + c].toInt() and 0xFF])
            } else {
                for (i in rgb.indices) input.put(i, pixelToByte[rgb[i].toInt() and 0xFF])
            }
        } else {
            if (channelsFirst) {
                val plane = inputSize * inputSize
                for (c in 0 until 3) for (i in 0 until plane) values[c * plane + i] = LUT[rgb[i * 3 + c].toInt() and 0xFF]
            } else {
                for (i in rgb.indices) values[i] = LUT[rgb[i].toInt() and 0xFF]
            }
            input.asFloatBuffer().put(values)
        }
        input.rewind()
        output.rewind()
        if (wantAccelerator && !gpuTried) tryGpu()
        try {
            interpreter.run(input, output)
        } catch (e: Throwable) {
            if (gpu == null) throw e
            useProcessor()
            output.rewind()
            interpreter.run(input, output)
        }
        output.rewind()
        val dims = outputShape.filter { it > 1 }
        if (quantised) {
            val found = decodeQuantised(output, dims)
            if (gpu is NnApiDelegate && darkChecks < DART_CHECKS) return verified(found, dims)
            return found
        }
        val result = FloatArray(output.capacity() / 4)
        output.asFloatBuffer().get(result)
        return YoloDecoder.decode(result, dims[0], dims[1], inputSize, scoreThreshold = YoloDecoder.WEAK_SCORE, suppressDistance = YoloDecoder.TIP_SEPARATION)
    }

    /**
     * The int8 model keeps x and y as small cell offsets (divided by 8) so they stay precise; this turns every value back into a real
     * number and x, y into a share of the picture using the grid of the three strides. Layout [4 + classes, candidates].
     */
    private fun decodeQuantised(buffer: ByteBuffer, dims: List<Int>): List<Detection> =
        YoloDecoder.decode(dequantise(buffer, dims[1]), dims[0], dims[1], inputSize, scoreThreshold = YoloDecoder.WEAK_SCORE, suppressDistance = YoloDecoder.TIP_SEPARATION)

    /**
     * The AI chip's drivers can compute int8 networks slightly differently (the board was found but no dart on one phone), so until
     * the chip has agreed with the plain processor on a few looks that show darts, both run and the chip is dropped if they disagree.
     */
    private fun verified(chip: List<Detection>, dims: List<Int>): List<Detection> {
        val ref = reference ?: return chip
        val cpu = try {
            input.rewind()
            referenceOutput.rewind()
            ref.run(input, referenceOutput)
            referenceOutput.rewind()
            decodeQuantised(referenceOutput, dims)
        } catch (e: Throwable) {
            return chip
        }
        val sure = { d: Detection -> d.score >= SURE }
        val darts = chip.count { it.cls == 0 && sure(it) } + cpu.count { it.cls == 0 && sure(it) }
        val agree = covers(cpu, chip) && covers(chip, cpu)
        if (!agree) {
            checkNote = "chip ${chip.count { it.cls == 0 && sure(it) }} darts, cpu ${cpu.count { it.cls == 0 && sure(it) }}, marks ${chip.count { it.cls > 0 && sure(it) }}/${cpu.count { it.cls > 0 && sure(it) }}"
            nnapiWrong = true
            useProcessor()
            return cpu
        }
        if (darts > 0) darkChecks++
        checkNote = "agrees on $darkChecks/$DART_CHECKS dart looks"
        return chip
    }

    /** Every sure mark in [of] has a mark of the same kind in [by] at nearly the same place. */
    private fun covers(of: List<Detection>, by: List<Detection>): Boolean = of.all { d ->
        d.score < SURE || by.any { it.cls == d.cls && it.score >= UNSURE && Math.hypot(it.x - d.x, it.y - d.y) <= NEAR }
    }

    private fun dequantise(buffer: ByteBuffer, candidates: Int): FloatArray {
        val out = FloatArray(outputShape.filter { it > 1 }[0] * candidates)
        val scale = outputQuant.scale
        val zero = outputQuant.zeroPoint
        for (i in out.indices) out[i] = (buffer.get(i) - zero) * scale
        var k = 0
        for (stride in STRIDES) {
            val n = inputSize / stride
            for (gy in 0 until n) for (gx in 0 until n) {
                out[k] = (out[k] * 8f + gx) * stride / inputSize
                out[candidates + k] = (out[candidates + k] * 8f + gy) * stride / inputSize
                k++
            }
        }
        return out
    }

    /**
     * The graphics chip is much faster on phones that support it. Its delegate must be made on the thread that runs the network, so it is
     * made on the first look, not when the model is loaded. A phone or model it cannot handle stays on the processor.
     */
    private fun tryGpu() {
        gpuTried = true
        if (!quantised && !CompatibilityList().use { it.isDelegateSupportedOnThisDevice }) return
        val delegate: Delegate = if (quantised) NnApiDelegate() else GpuDelegate()
        try {
            val onGpu = Interpreter(model, Interpreter.Options().addDelegate(delegate))
            onGpu.run(input, output)
            reference = interpreter
            interpreter = onGpu
            gpu = delegate
            input.rewind()
            output.rewind()
        } catch (e: Throwable) {
            runCatching { (delegate as AutoCloseable).close() }
            input.rewind()
            output.rewind()
        }
    }

    private fun useProcessor() {
        runCatching { interpreter.close() }
        runCatching { (gpu as? AutoCloseable)?.close() }
        gpu = null
        interpreter = reference ?: Interpreter(model, Interpreter.Options().setNumThreads(threads))
        reference = null
    }

    /** Waits for a running look to finish, so the interpreter is never freed while it is in use. */
    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        interpreter.close()
        runCatching { reference?.close() }
        runCatching { (gpu as? AutoCloseable)?.close() }
    }

    companion object {
        private const val DART_CHECKS = 3
        private const val SURE = 0.5f
        private const val UNSURE = 0.25f
        private const val NEAR = 0.012
        const val ASSET = "dartnet.tflite"
        private val LUT = FloatArray(256) { it / 255f }
        private val STRIDES = intArrayOf(8, 16, 32)

        private const val PREFS = "opendarts_detector"
        private const val CHOSEN = "asset"
        /** Evaluation builds carry several detectors side by side; this is the order they are offered in. */
        private val KNOWN = listOf("dartnet_yolox_tiny.tflite", "dartnet_yolox_nano.tflite")

        /** Every detector file shipped in the app. A release has just [ASSET], so nothing is offered there. */
        fun available(context: Context): List<String> {
            val found = runCatching { context.assets.list("").orEmpty().filter { it.startsWith("dartnet") && it.endsWith(".tflite") } }.getOrDefault(emptyList())
            return found.sortedBy { KNOWN.indexOf(it).let { i -> if (i < 0) KNOWN.size else i } }
        }

        fun label(asset: String): String = when (asset) {
            "dartnet_yolox_tiny.tflite" -> "YOLOX-Tiny"
            "dartnet_yolox_nano.tflite" -> "YOLOX-Nano"
            ASSET -> "Standard (float)"
            "dartnet_int8.tflite" -> "Int8 weights"
            "dartnet_apu.tflite" -> "AI chip (full int8)"
            else -> asset.removePrefix("dartnet").removePrefix("_").removeSuffix(".tflite").replace('_', ' ').ifBlank { "Default" }
        }

        /** The detector to use: the player's pick if it is still shipped, else [ASSET], else the first one available. */
        fun chosen(context: Context): String {
            val all = available(context)
            val picked = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(CHOSEN, null)
            return picked?.takeIf { it in all } ?: ASSET.takeIf { it in all } ?: all.firstOrNull() ?: ASSET
        }

        fun choose(context: Context, asset: String) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(CHOSEN, asset).apply()
        }

        /** The loaded model, or null when the model file is not in the app or cannot be loaded. */
        fun loadOrNull(context: Context, asset: String = ASSET): TfliteDartNet? = runCatching {
            val bytes = context.assets.open(asset).use { it.readBytes() }
            val model = ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder()).put(bytes).also { it.rewind() }
            TfliteDartNet(model, DetectionOptions.gpu(context), DetectionOptions.threads(context))
        }.getOrNull()
    }
}
