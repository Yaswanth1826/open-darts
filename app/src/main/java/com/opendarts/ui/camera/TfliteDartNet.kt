package com.opendarts.ui.camera

import android.content.Context
import com.opendarts.vision.ml.ColorFrame
import com.opendarts.vision.ml.DartNet
import com.opendarts.vision.ml.Detection
import com.opendarts.vision.ml.YoloDecoder
import org.tensorflow.lite.Delegate
import org.tensorflow.lite.Interpreter
import org.tensorflow.lite.gpu.CompatibilityList
import org.tensorflow.lite.gpu.GpuDelegate
import org.tensorflow.lite.gpu.GpuDelegateFactory
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The trained dart detector, run with TensorFlow Lite. The model file is `assets/dartnet.tflite`
 * (see the `training` folder); without it the app falls back to the classic detection.
 * The standard and personal exports both accept and return float tensors. Their output layouts may differ.
 */
class TfliteDartNet private constructor(
    private val model: ByteBuffer,
    private val wantGpu: Boolean,
    private val threads: Int,
    private val precise: Boolean,
    private val checkRgb: Boolean,
    private val log: ((String) -> Unit)?,
) : DartNet, AutoCloseable {
    private var interpreter = Interpreter(model, Interpreter.Options().setNumThreads(threads))
    private var gpu: Delegate? = null
    private var gpuTried = false
    private var rejected = false

    /** What the network is really running on, for the test log: the GPU may have been asked for and refused. */
    val backend: String get() = when {
        gpu != null -> if (precise) "gpu-precise" else "gpu"
        rejected -> "cpu$threads(gpu parity failed)"
        wantGpu && gpuTried -> "cpu$threads(gpu refused)"
        wantGpu -> "cpu$threads(gpu pending)"
        else -> "cpu$threads"
    }
    private val shape = interpreter.getInputTensor(0).shape()
    /** Models are exported either as [1, H, W, 3] or, less often, as [1, 3, H, W]. */
    private val channelsFirst = shape[1] == 3 && shape[3] != 3
    override val inputSize: Int = if (channelsFirst) shape[2] else shape[1]
    private val outputShape = interpreter.getOutputTensor(0).shape()
    private val input = ByteBuffer.allocateDirect(inputSize * inputSize * 3 * 4).order(ByteOrder.nativeOrder())
    private val output = ByteBuffer.allocateDirect(outputShape.fold(1) { a, b -> a * b } * 4).order(ByteOrder.nativeOrder())
    private val result = FloatArray(output.capacity() / 4)
    internal fun outputSnapshot() = result.copyOf()
    private val scratch = FloatArray(inputSize * inputSize * 3)

    @Volatile private var closed = false

    @Synchronized
    override fun run(image: ColorFrame): List<Detection> {
        if (closed) return emptyList()
        require(image.width == inputSize && image.height == inputSize)
        input.rewind()
        val rgb = image.rgb
        val values = scratch
        if (channelsFirst) {
            val plane = inputSize * inputSize
            for (c in 0 until 3) for (i in 0 until plane) values[c * plane + i] = LUT[rgb[i * 3 + c].toInt() and 0xFF]
        } else {
            for (i in rgb.indices) values[i] = LUT[rgb[i].toInt() and 0xFF]
        }
        input.asFloatBuffer().put(values)
        val haveOutput = wantGpu && !gpuTried && tryGpu()
        if (!haveOutput) {
            try {
                infer(interpreter)
            } catch (e: Throwable) {
                if (gpu == null) throw e
                useProcessor()
                log?.invoke("GPU runtime failure, falling back to $backend")
                infer(interpreter)
            }
        }
        val dims = outputShape.filter { it > 1 }
        return YoloDecoder.decode(result, dims[0], dims[1], inputSize, scoreThreshold = YoloDecoder.WEAK_SCORE, suppressDistance = YoloDecoder.TIP_SEPARATION)
    }

    private fun infer(engine: Interpreter) {
        input.rewind()
        output.rewind()
        engine.run(input, output)
        output.rewind()
        output.asFloatBuffer().get(result)
    }

    /** Create and use the delegate on the analyzer thread. Returns true if the
     * first frame already has a usable result, including a rejected GPU trial. */
    private fun tryGpu(): Boolean {
        gpuTried = true
        var pending: GpuDelegate? = null
        var trial: Interpreter? = null
        var reference: FloatArray? = null
        try {
            if (!CompatibilityList().use { it.isDelegateSupportedOnThisDevice }) {
                log?.invoke("GPU unavailable, using $backend")
                return false
            }
            if (checkRgb) {
                // Both interpreters see the identical normalized RGB bytes. Retain
                // the CPU result until the delegate passes, even if it throws.
                infer(interpreter)
                reference = result.copyOf()
            }
            val delegate = if (precise) GpuDelegate(GpuDelegateFactory.Options().setPrecisionLossAllowed(false))
                else GpuDelegate()
            pending = delegate
            val accelerated = Interpreter(model, Interpreter.Options().addDelegate(delegate))
            trial = accelerated
            infer(accelerated)
            if (reference != null) {
                val check = PersonalParity.compare(reference, result)
                log?.invoke("Personal RGB parity precise=$precise meanXY=${check.meanXY} maxScoreDelta=${check.maxScoreDelta} accepted=${check.accepted}")
                if (!check.accepted) {
                    rejected = true
                    reference.copyInto(result)
                    return true
                }
            }
            interpreter.close()
            interpreter = accelerated
            gpu = delegate
            trial = null
            pending = null
            // Reuse the checked frame. Preserve the existing warm-up for other models.
            return checkRgb
        } catch (e: Throwable) {
            log?.invoke("GPU startup failed (${e.javaClass.simpleName}), using CPU")
            reference?.copyInto(result)
            return reference != null
        } finally {
            runCatching { trial?.close() }
            runCatching { pending?.close() }
        }
    }

    private fun useProcessor() {
        runCatching { interpreter.close() }
        runCatching { (gpu as? AutoCloseable)?.close() }
        gpu = null
        interpreter = Interpreter(model, Interpreter.Options().setNumThreads(threads))
    }

    /** Waits for a running look to finish, so the interpreter is never freed while it is in use. */
    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        interpreter.close()
        runCatching { (gpu as? AutoCloseable)?.close() }
    }

    companion object {
        const val ASSET = "dartnet.tflite"
        const val CANDIDATE = "dartnet_personal.tflite"
        const val RGB_CANDIDATE = "personal_rgb_v2.tflite"
        const val LEGACY_RGB = "personal_rgb.tflite"
        private val LUT = FloatArray(256) { it / 255f }

        private const val PREFS = "opendarts_detector"
        private const val CHOSEN = "asset"
        /** Evaluation builds can carry several detectors side by side; this is the order they are offered in. */
        private val KNOWN = listOf("dartnet_yolox_tiny.tflite", "dartnet_yolox_nano.tflite")

        /** The personal export is available only through the debug detector selector. */
        fun available(context: Context): List<String> {
            val found = runCatching { context.assets.list("").orEmpty().filter { it.startsWith("dartnet") && it.endsWith(".tflite") } }.getOrDefault(emptyList())
            return found.filterNot { it == CANDIDATE }.sortedBy { KNOWN.indexOf(it).let { i -> if (i < 0) KNOWN.size else i } }
        }

        fun label(asset: String): String = when (asset) {
            "dartnet_yolox_tiny.tflite" -> "YOLOX-Tiny"
            "dartnet_yolox_nano.tflite" -> "YOLOX-Nano"
            ASSET -> "Standard"
            CANDIDATE -> "Personal"
            LEGACY_RGB -> "Personal RGB v1"
            RGB_CANDIDATE -> "Personal RGB v2"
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
        fun loadOrNull(
            context: Context, asset: String = ASSET, precise: Boolean = false, log: ((String) -> Unit)? = null,
        ): TfliteDartNet? = runCatching {
            val bytes = context.assets.open(asset).use { it.readBytes() }
            val model = ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder()).put(bytes).also { it.rewind() }
            TfliteDartNet(model, DetectionOptions.gpu(context), DetectionOptions.threads(context),
                precise, asset == RGB_CANDIDATE || asset == LEGACY_RGB, log)
        }.getOrNull()
    }
}
