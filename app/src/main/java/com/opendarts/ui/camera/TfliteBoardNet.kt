package com.opendarts.ui.camera

import android.content.Context
import com.opendarts.vision.ml.BoardCalibrator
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

        fun present(context: Context, asset: String = ASSET): Boolean = runCatching { context.assets.list("").orEmpty().contains(asset) }.getOrDefault(false)

        fun loadOrNull(context: Context, asset: String = ASSET, onError: (Throwable) -> Unit = {}): TfliteBoardNet? = runCatching {
            val bytes = context.assets.open(asset).use { it.readBytes() }
            val model = ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder()).put(bytes).also { it.rewind() }
            TfliteBoardNet(model, DetectionOptions.gpu(context), DetectionOptions.threads(context))
        }.onFailure(onError).getOrNull()
    }
}

/**
 * One network for the board and the darts (`assets/dartnet_joint.tflite`, see `training/export_dartnet.py`): per cell board x, y, on-board margin,
 * tip heat, tip offset x, y. As a [BoardNet] it hands the first three channels to [BoardCalibrator]; [tips] reads the heat peaks of the same run.
 */
class JointNet(private val net: TfliteBoardNet) : BoardNet, AutoCloseable {
    override val inputSize: Int = net.inputSize
    private val grid = inputSize / 4
    @Volatile private var full = FloatArray(0)

    val backend: String get() = net.backend

    override fun run(input: FloatArray): FloatArray {
        val out = net.run(input)
        full = out
        val cells = grid * grid
        return FloatArray(cells * 3).also { slim -> for (i in 0 until cells) { slim[i * 3] = out[i * 6]; slim[i * 3 + 1] = out[i * 6 + 1]; slim[i * 3 + 2] = out[i * 6 + 2] } }
    }

    /** Dart tips of the latest [run] as (x, y, score) in input pixels, strongest first: 3x3 peaks of the heat above [threshold]. */
    fun tips(threshold: Float = TIP_THRESHOLD): List<Triple<Double, Double, Float>> {
        val out = full
        if (out.size < grid * grid * 6) return emptyList()
        val found = ArrayList<Triple<Double, Double, Float>>()
        for (y in 0 until grid) for (x in 0 until grid) {
            val p = out[(y * grid + x) * 6 + 3]
            if (p <= threshold) continue
            var peak = true
            loop@ for (dy in -1..1) for (dx in -1..1) {
                val nx = x + dx; val ny = y + dy
                if ((dx == 0 && dy == 0) || nx < 0 || ny < 0 || nx >= grid || ny >= grid) continue
                if (out[(ny * grid + nx) * 6 + 3] > p) { peak = false; break@loop }
            }
            if (!peak) continue
            val ox = out[(y * grid + x) * 6 + 4].coerceIn(-0.6f, 0.6f)
            val oy = out[(y * grid + x) * 6 + 5].coerceIn(-0.6f, 0.6f)
            found.add(Triple((x + 0.5 + ox) * 4, (y + 0.5 + oy) * 4, p))
        }
        return found.sortedByDescending { it.third }
    }

    override fun close() = net.close()

    companion object {
        const val ASSET = "dartnet_joint.tflite"
        const val TIP_THRESHOLD = 0.4f

        fun present(context: Context): Boolean = TfliteBoardNet.present(context, ASSET)
        fun loadOrNull(context: Context, onError: (Throwable) -> Unit = {}): JointNet? = TfliteBoardNet.loadOrNull(context, ASSET, onError)?.let { JointNet(it) }
    }
}

/**
 * Second stage for DartNet's tips (`assets/tiprefine.tflite`, see `training/export_tiprefine.py`): looks at a 96 px window of the full-resolution frame
 * around a tip (axis aligned, 2.5 px per board mm) and says where the tip really is, to a fraction of a millimetre, and whether there is a tip at all.
 */
class TipRefiner private constructor(private val interpreter: Interpreter) : AutoCloseable {
    private val input = ByteBuffer.allocateDirect(WIN * WIN * 3 * 4).order(ByteOrder.nativeOrder())
    private val output = ByteBuffer.allocateDirect(3 * 4).order(ByteOrder.nativeOrder())

    /** What the refiner saw: the tip's offset from the window centre in frame pixels, and the logit that the window holds a tip. */
    class Result(val dx: Double, val dy: Double, val logit: Float)

    /** [pxPerMm] is the frame's scale at the tip (from the board fit). */
    @Synchronized
    fun refine(frame: com.opendarts.vision.ml.ColorFrame, x: Double, y: Double, pxPerMm: Double): Result {
        val win = frame.window(x, y, WIN / PX_PER_MM * pxPerMm, WIN)
        input.rewind()
        val f = input.asFloatBuffer()
        for (b in win.rgb) f.put((b.toInt() and 0xFF) / 255f)
        input.rewind()
        output.rewind()
        interpreter.run(input, output)
        output.rewind()
        val o = FloatArray(3).also { output.asFloatBuffer().get(it) }
        return Result(o[0] * pxPerMm, o[1] * pxPerMm, o[2])
    }

    override fun close() = interpreter.close()

    companion object {
        const val ASSET = "tiprefine.tflite"
        const val WIN = 96
        const val PX_PER_MM = 2.5

        fun present(context: Context): Boolean = TfliteBoardNet.present(context, ASSET)

        fun loadOrNull(context: Context, onError: (Throwable) -> Unit = {}): TipRefiner? = runCatching {
            val bytes = context.assets.open(ASSET).use { it.readBytes() }
            val model = ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder()).put(bytes).also { it.rewind() }
            TipRefiner(Interpreter(model, Interpreter.Options().setNumThreads(DetectionOptions.threads(context))))
        }.onFailure(onError).getOrNull()
    }
}

/** One line per event of the DartNet source in `dartnet_log.txt` (same folder and format as the SectionNet log), for analysing it offline. */
class DartNetLog(context: Context) {
    private val file = java.io.File(context.getExternalFilesDir(null), "dartnet_log.txt")
    private val stamp = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US)

    @Synchronized
    fun write(line: String) {
        if (!com.opendarts.BuildConfig.DEBUG) return
        android.util.Log.i("OpenDartsDartNet", line)
        runCatching { file.appendText("${stamp.format(java.util.Date())} $line\n") }
    }
}

/** Where the darts come from: the YOLOX detector (with BoardNet or detector corners as set below), or DartNet, one network for the board and the tips. */
enum class DartSource(val label: String) {
    YOLOX("YOLOX (current)"), DARTNET("DartNet (board + tips, one network)"), DARTNET_REFINED("DartNet + tip refiner (2nd stage at full resolution)"),
    WHOLE_BOARD("Whole-board sections (no tip detector)");

    val usesJoint: Boolean get() = this == DARTNET || this == DARTNET_REFINED

    companion object {
        private const val PREFS = "opendarts_detector"
        private const val KEY = "dart_source"

        fun get(context: Context): DartSource = runCatching { valueOf(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null) ?: YOLOX.name) }.getOrDefault(YOLOX)
        fun set(context: Context, source: DartSource) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, source.name).apply()
        fun next(source: DartSource, jointPresent: Boolean, refinerPresent: Boolean, wholeBoardPresent: Boolean): DartSource {
            val all = values().filter { (it == YOLOX) || (it == DARTNET && jointPresent) || (it == DARTNET_REFINED && jointPresent && refinerPresent) || (it == WHOLE_BOARD && wholeBoardPresent) }
            return all[(all.indexOf(source) + 1) % all.size]
        }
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
