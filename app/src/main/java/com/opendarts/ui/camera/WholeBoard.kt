package com.opendarts.ui.camera

import android.content.Context
import com.opendarts.geometry.BoardGeometry
import com.opendarts.geometry.Homography
import com.opendarts.geometry.Point
import com.opendarts.vision.ml.ColorFrame
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * The whole-board section model (`assets/boardsections.tflite`, see `training/export_board_sections.py`): looks at the flattened board and says,
 * for each of the 82 scoring sections, whether a dart sits in it and how many. There is no tip position anywhere in the decision.
 *
 * To reuse the dart tracker (two-look confirmation, removal, ordering) every section the model reports is handed on as one point inside that section;
 * the tracker scores that point, which is by construction the section the model named. Two darts in one section become two points a few mm apart.
 */
class WholeBoard(private val net: TfliteBoardNet) : AutoCloseable {
    class Section(val index: Int, val name: String, val probability: Float, val count: Int)

    val backend: String get() = net.backend
    private val size = net.inputSize

    /** What the model saw in the latest [read]. */
    @Volatile var sections: List<Section> = emptyList()
        private set

    /** The dart marks (frame pixels, probability) for a board whose four calibration [corners] are known; null if the board cannot be flattened. */
    fun read(frame: ColorFrame, corners: List<Point>): List<Pair<Point, Float>>? {
        val pixels = BoardGeometry.MODEL_CALIBRATION_POINTS.map { Point(it.x, it.y) }
        val toPixel = runCatching { Homography.fromFourPoints(pixels, corners) }.getOrNull() ?: return null
        val flat = pixels.map { Point(size * (0.5 + it.x / BOARD_SPAN_MM), size * (0.5 - it.y / BOARD_SPAN_MM)) }
        val toFrame = runCatching { Homography.fromFourPoints(flat, corners) }.getOrNull() ?: return null
        val board = frame.warp(toFrame, size)
        val input = FloatArray(size * size * 3)
        for (i in input.indices) input[i] = (board.rgb[i].toInt() and 0xFF) / 255f
        val out = net.run(input)
        val marks = ArrayList<Pair<Point, Float>>()
        val seen = ArrayList<Section>()
        for (k in 0 until SECTIONS) {
            val p = 1f / (1f + exp(-out[k * 2]))
            if (p < THRESHOLD) continue
            val count = out[k * 2 + 1].roundToInt().coerceIn(1, 3)
            seen.add(Section(k, nameOf(k), p, count))
            for (n in 0 until count) marks.add(toPixel.apply(pointIn(k, n, count)) to p)
        }
        sections = seen
        return marks
    }

    override fun close() = net.close()

    companion object {
        const val ASSET = "boardsections.tflite"
        const val SECTIONS = 82
        const val THRESHOLD = 0.5f
        private const val BOARD_SPAN_MM = 360.0
        private val SECTOR_NUMBERS = intArrayOf(20, 1, 18, 4, 13, 6, 10, 15, 2, 17, 3, 19, 7, 16, 8, 11, 14, 9, 12, 5)
        private val RING_LETTERS = arrayOf("S", "T", "S", "D")
        private val RING_RADIUS_MM = doubleArrayOf(56.0, 101.0, 133.0, 166.0)

        fun present(context: Context): Boolean = TfliteBoardNet.present(context, ASSET)
        fun loadOrNull(context: Context, onError: (Throwable) -> Unit = {}): WholeBoard? = TfliteBoardNet.loadOrNull(context, ASSET, onError)?.let { WholeBoard(it) }

        fun nameOf(k: Int): String = when (k) {
            0 -> "DB"
            1 -> "SB"
            else -> "${RING_LETTERS[(k - 2) % 4]}${SECTOR_NUMBERS[(k - 2) / 4]}"
        }

        /** A board millimetre position (y up, 20 at the top) inside section [k]; the [n]th of [count] darts in it is moved sideways so they stay apart. */
        internal fun pointIn(k: Int, n: Int, count: Int): Point {
            if (k == 0) return Point(0.0, 0.0)
            if (k == 1) return Point(0.0, 11.0)
            val sector = (k - 2) / 4
            val ring = (k - 2) % 4
            val side = (n - (count - 1) / 2.0) * 4.5
            val angle = (sector * 18.0 + side) * PI / 180
            val r = RING_RADIUS_MM[ring]
            return Point(r * sin(angle), r * cos(angle))
        }
    }
}

/** One line per event of the whole-board source in `wholeboard_log.txt` (same folder and format as the other logs), for analysing it offline. */
class WholeBoardLog(context: Context) {
    private val file = java.io.File(context.getExternalFilesDir(null), "wholeboard_log.txt")
    private val stamp = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US)

    @Synchronized
    fun write(line: String) {
        android.util.Log.i("OpenDartsWholeBoard", line)
        runCatching { file.appendText("${stamp.format(java.util.Date())} $line\n") }
    }
}
