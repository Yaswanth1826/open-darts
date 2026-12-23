package com.opendarts.ui.camera

import android.content.Context
import com.opendarts.vision.ml.BoardNet
import org.tensorflow.lite.Delegate
import org.tensorflow.lite.Interpreter
import org.tensorflow.lite.gpu.CompatibilityList
import org.tensorflow.lite.gpu.GpuDelegate
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** BoardNet run with TensorFlow Lite; the model is `assets/boardnet.tflite` (see `training/export_boardnet.py`), input and output channels last. */
class TfliteBoardNet private constructor(private val model: ByteBuffer, private val wantGpu: Boolean, private val threads: Int) : BoardNet, AutoCloseable {
    private var interpreter = Interpreter(model, Interpreter.Options().setNumThreads(threads))
    private var gpu: Delegate? = null
    private var gpuTried = false
    private val inputShape = interpreter.getInputTensor(0).shape()
    private val outputShape = interpreter.getOutputTensor(0).shape()
    override val inputSize: Int = inputShape[1]
    private val input = ByteBuffer.allocateDirect(inputShape.fold(1) { a, b -> a * b } * 4).order(ByteOrder.nativeOrder())
    private val output = ByteBuffer.allocateDirect(outputShape.fold(1) { a, b -> a * b } * 4).order(ByteOrder.nativeOrder())

    @Volatile private var closed = false

    val backend: String get() = when {
        gpu != null -> "gpu"
        wantGpu && gpuTried -> "cpu$threads(gpu refused)"
        else -> "cpu$threads"
    }

    @Synchronized
    override fun run(input: FloatArray): FloatArray {
        check(!closed) { "BoardNet is closed" }
        require(input.size * 4 == this.input.capacity()) { "BoardNet input has ${input.size} values" }
        this.input.rewind()
        this.input.asFloatBuffer().put(input)
        if (wantGpu && !gpuTried) tryGpu()
        try {
            invoke()
        } catch (e: Throwable) {
            if (gpu == null) throw e
            useProcessor()
            invoke()
        }
        output.rewind()
        return FloatArray(output.capacity() / 4).also { output.asFloatBuffer().get(it) }
    }

    private fun invoke() {
        input.rewind()
        output.rewind()
        interpreter.run(input, output)
    }

    private fun tryGpu() {
        gpuTried = true
        if (!CompatibilityList().use { it.isDelegateSupportedOnThisDevice }) return
        val delegate = GpuDelegate()
        try {
            val onGpu = Interpreter(model, Interpreter.Options().addDelegate(delegate))
            input.rewind()
            output.rewind()
            onGpu.run(input, output)
            interpreter.close()
            interpreter = onGpu
            gpu = delegate
        } catch (e: Throwable) {
            runCatching { delegate.close() }
        }
    }

    private fun useProcessor() {
        runCatching { interpreter.close() }
        runCatching { (gpu as? AutoCloseable)?.close() }
        gpu = null
        interpreter = Interpreter(model, Interpreter.Options().setNumThreads(threads))
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        interpreter.close()
        runCatching { (gpu as? AutoCloseable)?.close() }
    }

    companion object {
        const val ASSET = "boardnet.tflite"

        fun present(context: Context): Boolean = runCatching { context.assets.list("").orEmpty().contains(ASSET) }.getOrDefault(false)

        fun loadOrNull(context: Context, onError: (Throwable) -> Unit = {}): TfliteBoardNet? = runCatching {
            val bytes = context.assets.open(ASSET).use { it.readBytes() }
            val model = ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder()).put(bytes).also { it.rewind() }
            TfliteBoardNet(model, DetectionOptions.gpu(context), DetectionOptions.threads(context))
        }.onFailure(onError).getOrNull()
    }
}

/** Where the four calibration corners come from: the detector as before, or BoardNet reading them from the picture (no taps). */
enum class BoardCalMode(val label: String) {
    OFF("Off (detector corners)"), AUTO("BoardNet auto-calibration");

    companion object {
        private const val PREFS = "opendarts_detector"
        private const val KEY = "board_cal_mode"

        fun get(context: Context): BoardCalMode = runCatching { valueOf(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null) ?: AUTO.name) }.getOrDefault(AUTO)
        fun set(context: Context, mode: BoardCalMode) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, mode.name).apply()
        fun next(mode: BoardCalMode) = values()[(mode.ordinal + 1) % values().size]
    }
}
