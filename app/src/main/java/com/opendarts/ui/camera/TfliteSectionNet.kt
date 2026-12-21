package com.opendarts.ui.camera

import android.content.Context
import com.opendarts.vision.ml.SectionNet
import org.tensorflow.lite.Delegate
import org.tensorflow.lite.Interpreter
import org.tensorflow.lite.gpu.CompatibilityList
import org.tensorflow.lite.gpu.GpuDelegate
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** SectionNet run with TensorFlow Lite; the model is `assets/sectionnet.tflite` (see `training/export_sections.py`), input and output channels last. */
class TfliteSectionNet private constructor(private val model: ByteBuffer, private val wantGpu: Boolean, private val threads: Int) : SectionNet, AutoCloseable {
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
        check(!closed) { "SectionNet is closed" }
        require(input.size * 4 == this.input.capacity()) { "SectionNet input has ${input.size} values" }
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
        const val ASSET = "sectionnet.tflite"

        fun present(context: Context): Boolean = runCatching { context.assets.list("").orEmpty().contains(ASSET) }.getOrDefault(false)

        fun loadOrNull(context: Context, onError: (Throwable) -> Unit = {}): TfliteSectionNet? = runCatching {
            val bytes = context.assets.open(ASSET).use { it.readBytes() }
            val model = ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder()).put(bytes).also { it.rewind() }
            TfliteSectionNet(model, DetectionOptions.gpu(context), DetectionOptions.threads(context))
        }.onFailure(onError).getOrNull()
    }
}

/** Appends one line per dart and correction to `sectionnet_log.txt` in the app's files folder (Android/data/<app>/files). */
class SectionLog(context: Context) {
    private val file = java.io.File(context.getExternalFilesDir(null), "sectionnet_log.txt")
    private val stamp = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US)

    @Synchronized
    fun write(line: String) {
        android.util.Log.i("OpenDartsSection", line)
        runCatching { file.appendText("${stamp.format(java.util.Date())} $line\n") }
    }
}

/** How SectionNet is used: not at all, read beside the YOLOX score and only logged, or deciding the score near wires (hybrid). */
enum class SectionMode(val label: String) {
    OFF("Off"), LOG("Log only"), HYBRID("Hybrid");

    companion object {
        private const val PREFS = "opendarts_detector"
        private const val KEY = "section_mode"
        private const val MARGIN = "section_margin"

        fun get(context: Context): SectionMode = runCatching { valueOf(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null) ?: LOG.name) }.getOrDefault(LOG)
        fun set(context: Context, mode: SectionMode) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, mode.name).apply()
        fun next(mode: SectionMode) = values()[(mode.ordinal + 1) % values().size]

        /** Millimetres from a wire within which the picture decides in hybrid mode. */
        fun margin(context: Context): Double = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getFloat(MARGIN, 0f).toDouble()
        fun setMargin(context: Context, mm: Double) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putFloat(MARGIN, mm.toFloat()).apply()

        /** Margins the debug menu steps through; [AUTO] follows how much the corners have been moving. */
        const val AUTO = -1.0
        val MARGINS = listOf(0.0, 2.0, 4.0, 6.0, 8.0, 12.0, AUTO)
        fun nextMargin(mm: Double): Double = MARGINS[(MARGINS.indexOfFirst { kotlin.math.abs(it - mm) < 1e-6 } + 1) % MARGINS.size]
        fun marginLabel(mm: Double): String = if (mm < 0) "Auto" else "${"%.0f".format(mm)} mm"
    }
}
