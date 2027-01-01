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

/** Personal RGB v2. Verify GPU output against the same model on CPU before switching. */
class TfliteDartNet private constructor(
    private val model: ByteBuffer,
    private val wantGpu: Boolean,
    private val threads: Int,
    private val precise: Boolean,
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
            // Keep the CPU result until the delegate passes, even if it throws.
            infer(interpreter)
            reference = result.copyOf()
            val delegate = if (precise) GpuDelegate(GpuDelegateFactory.Options().setPrecisionLossAllowed(false))
                else GpuDelegate()
            pending = delegate
            val accelerated = Interpreter(model, Interpreter.Options().addDelegate(delegate))
            trial = accelerated
            infer(accelerated)
            val check = PersonalParity.compare(reference, result)
            log?.invoke("Personal RGB parity precise=$precise meanXY=${check.meanXY} maxScoreDelta=${check.maxScoreDelta} accepted=${check.accepted}")
            if (!check.accepted) {
                rejected = true
                reference.copyInto(result)
                return true
            }
            interpreter.close()
            interpreter = accelerated
            gpu = delegate
            trial = null
            pending = null
            return true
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
        const val ASSET = "personal_rgb_v2.tflite"
        const val LABEL = "Auto 5 (Personal RGB v2)"
        private val LUT = FloatArray(256) { it / 255f }

        /** The loaded model, or null when the model file is not in the app or cannot be loaded. */
        fun loadOrNull(
            context: Context, precise: Boolean = false, log: ((String) -> Unit)? = null,
        ): TfliteDartNet? = runCatching {
            val bytes = context.assets.open(ASSET).use { it.readBytes() }
            val model = ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder()).put(bytes).also { it.rewind() }
            TfliteDartNet(model, DetectionOptions.gpu(context), DetectionOptions.threads(context),
                precise, log)
        }.onFailure { log?.invoke("Personal RGB v2 failed to load: ${it.javaClass.simpleName}") }.getOrNull()
    }
}
