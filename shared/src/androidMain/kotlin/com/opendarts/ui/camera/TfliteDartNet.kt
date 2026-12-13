package com.opendarts.ui.camera

import android.content.Context
import com.opendarts.platform.DetectorSource
import com.opendarts.platform.KeyValueStore
import com.opendarts.platform.Platform
import com.opendarts.vision.ml.ColorFrame
import com.opendarts.vision.ml.DartNet
import com.opendarts.vision.ml.Detection
import com.opendarts.vision.ml.YoloDecoder
import org.tensorflow.lite.Delegate
import org.tensorflow.lite.Interpreter
import org.tensorflow.lite.gpu.CompatibilityList
import org.tensorflow.lite.gpu.GpuDelegate
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The trained dart detector, run with TensorFlow Lite. The model file is `assets/dartnet.tflite`
 * (see the `training` folder); without it the app falls back to the classic detection.
 * Its weights are stored as int8 to halve the download; it still takes and gives floats, so every phone runs it the same way.
 */
class TfliteDartNet private constructor(private val model: ByteBuffer, private val wantGpu: Boolean, private val threads: Int) : DartNet, AutoCloseable {
    private var interpreter = Interpreter(model, Interpreter.Options().setNumThreads(threads))
    private var gpu: Delegate? = null
    private var gpuTried = false

    /** What the network is really running on, for the test log: the GPU may have been asked for and refused. */
    val backend: String get() = when {
        gpu != null -> "gpu"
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
        input.rewind()
        output.rewind()
        if (wantGpu && !gpuTried) tryGpu()
        try {
            interpreter.run(input, output)
        } catch (e: Throwable) {
            if (gpu == null) throw e
            useProcessor()
            output.rewind()
            interpreter.run(input, output)
        }
        output.rewind()
        val result = FloatArray(output.capacity() / 4)
        output.asFloatBuffer().get(result)
        val dims = outputShape.filter { it > 1 }
        return YoloDecoder.decode(result, dims[0], dims[1], inputSize, scoreThreshold = YoloDecoder.WEAK_SCORE, suppressDistance = YoloDecoder.TIP_SEPARATION)
    }

    /**
     * The graphics chip is much faster on phones that support it. Its delegate must be made on the thread that runs the network, so it is
     * made on the first look, not when the model is loaded. A phone or model it cannot handle stays on the processor.
     */
    private fun tryGpu() {
        gpuTried = true
        if (!CompatibilityList().use { it.isDelegateSupportedOnThisDevice }) return
        val delegate = GpuDelegate()
        try {
            val onGpu = Interpreter(model, Interpreter.Options().addDelegate(delegate))
            onGpu.run(input, output)
            interpreter.close()
            interpreter = onGpu
            gpu = delegate
        } catch (e: Throwable) {
            runCatching { delegate.close() }
        }
        input.rewind()
        output.rewind()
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
        private val LUT = FloatArray(256) { it / 255f }

        const val PREFS = "opendarts_detector"
        private const val CHOSEN = "asset"
        /** Evaluation builds can carry several detectors side by side; this is the order they are offered in. */
        private val KNOWN = listOf("dartnet_yolox_tiny.tflite", "dartnet_yolox_nano.tflite")

        /** Every detector file shipped in the app. A release has just [ASSET], so nothing is offered there. */
        fun available(context: Context): List<String> {
            val found = runCatching { context.assets.list("").orEmpty().filter { it.startsWith("dartnet") && it.endsWith(".tflite") } }.getOrDefault(emptyList())
            return found.sortedBy { KNOWN.indexOf(it).let { i -> if (i < 0) KNOWN.size else i } }
        }

        fun label(asset: String): String = when (asset) {
            "dartnet_yolox_tiny.tflite" -> "YOLOX-Tiny"
            "dartnet_yolox_nano.tflite" -> "YOLOX-Nano"
            ASSET -> "Standard"
            else -> asset.removePrefix("dartnet").removePrefix("_").removeSuffix(".tflite").replace('_', ' ').ifBlank { "Default" }
        }

        /** The detector to use: the player's pick if it is still shipped, else [ASSET], else the first one available. */
        fun chosen(context: Context, prefs: KeyValueStore): String {
            val all = available(context)
            val picked = prefs.getString(CHOSEN)
            return picked?.takeIf { it in all } ?: ASSET.takeIf { it in all } ?: all.firstOrNull() ?: ASSET
        }

        fun choose(prefs: KeyValueStore, asset: String) {
            prefs.putString(CHOSEN, asset)
        }

        /** The loaded model, or null when the model file is not in the app or cannot be loaded. */
        fun loadOrNull(context: Context, options: DetectionOptions, asset: String = ASSET): TfliteDartNet? = runCatching {
            val bytes = context.assets.open(asset).use { it.readBytes() }
            val model = ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder()).put(bytes).also { it.rewind() }
            TfliteDartNet(model, options.gpu(), options.threads())
        }.getOrNull()
    }
}

/** The detectors shipped in the app's assets, run with TensorFlow Lite. */
class AndroidDetectors(private val context: Context, private val platform: Platform) : DetectorSource {
    private val prefs get() = platform.store(TfliteDartNet.PREFS)

    override fun available() = TfliteDartNet.available(context)
    override fun label(name: String) = TfliteDartNet.label(name)
    override fun chosen() = TfliteDartNet.chosen(context, prefs)
    override fun choose(name: String) = TfliteDartNet.choose(prefs, name)
    override fun load(name: String): DartNet? = TfliteDartNet.loadOrNull(context, DetectionOptions(platform.store(DetectionOptions.FILE)), name)
    override fun backendOf(net: DartNet) = (net as? TfliteDartNet)?.backend ?: "?"
}