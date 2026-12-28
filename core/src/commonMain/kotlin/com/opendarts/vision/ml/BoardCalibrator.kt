package com.opendarts.vision.ml

import com.opendarts.geometry.BoardGeometry
import com.opendarts.geometry.Homography
import com.opendarts.geometry.Point
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.random.Random

/**
 * BoardNet (see `training/board_model.py`) reads where every cell of the picture is on the dartboard, so the board is
 * calibrated from the picture itself, no corner taps and no corner detector. [run] takes the letterboxed RGB picture
 * (size x size x 3, 0..1) and gives size/4 x size/4 x 3 values per cell: board x and y in units of 100 mm (x right, y down,
 * bull at 0,0, the 20 at the top) and the on-board margin (above 0 = the cell is on the board).
 */
interface BoardNet {
    val inputSize: Int
    fun run(input: FloatArray): FloatArray
}

/** What [BoardCalibrator.update] found in one picture. */
class BoardLook(
    /** The four calibration corners in frame pixels (order of [BoardGeometry.MODEL_CALIBRATION_POINTS]), or null while the board is not known. */
    val corners: List<Point>?,
    /** Share of the on-board cells that agree with this picture's own fit (0 when no fit). */
    val quality: Double,
    val state: State,
) {
    enum class State { NONE, INIT, TRACKING, HELD, MOVED, REUSED, FLOW }

    override fun toString() = "board ${state.name.lowercase()} q=${"%.2f".format(quality)}"
}

/**
 * Turns BoardNet maps into the board's corners in frame pixels, steady over time. Every picture gives a fit (RANSAC of a
 * homography to the position map) and a quality. A poor picture (hand over the board, darts being pulled, blur) is ignored and the
 * last calibration is kept; good ones are low-pass filtered; a large change that persists for [confirm] looks that agree with each other
 * is a real camera move and the calibration jumps to it. Same logic as `training/board_track.py`.
 */
class BoardCalibrator(
    private val net: BoardNet,
    private val minQuality: Double = 0.5,
    private val alpha: Double = 0.25,
    private val acceptFraction: Double = 0.03,
    private val confirm: Int = 4,
    private val toleranceMm: Double = 10.0,
) {
    private val size = net.inputSize
    private val grid = size / 4
    private val random = Random(7)

    /** Bull and the four corners in the picture (frame pixels), smoothed. */
    private var smooth: List<Point>? = null
    private var candidates = ArrayList<List<Point>>()
    @Volatile var last: BoardLook = BoardLook(null, 0.0, BoardLook.State.NONE)
        private set

    private var stillness: BoardStillness? = null
    private var reused = 0
    private var reuseLimit = 2

    fun reset() {
        smooth = null
        candidates.clear()
        stillness?.clear()
        reused = 0
        last = BoardLook(null, 0.0, BoardLook.State.NONE)
    }

    fun update(frame: ColorFrame): BoardLook {
        val check = stillness ?: return measure(frame)
        if (reused < reuseLimit && check.matches(frame)) {
            reused++
            return publish(last.quality, BoardLook.State.REUSED)
        }
        check.clear()
        reused = 0
        val look = measure(frame)
        // Require successive agreeing fits before saving an anchor. A low quality fit,
        // first acquisition, move or occlusion always gets another actual measurement.
        if (look.state == BoardLook.State.TRACKING && look.quality >= 0.60 && look.corners != null) {
            check.capture(frame, look.corners)
        }
        return look
    }

    private fun measure(frame: ColorFrame): BoardLook {
        val side = maxOf(frame.width, frame.height).toDouble()
        val window = frame.window(frame.width / 2.0, frame.height / 2.0, side, size)
        val out = net.run(toFloats(window))
        val toFrame = side / size
        val x0 = frame.width / 2.0 - side / 2
        val y0 = frame.height / 2.0 - side / 2

        val fit = fitBoard(out)
        val quality = fit?.let { quality(out, it) } ?: 0.0
        if (fit == null || quality < minQuality) return publish(quality, if (smooth != null) BoardLook.State.HELD else BoardLook.State.NONE).also { candidates.clear() }
        val inverse = runCatching { fit.inverse() }.getOrNull() ?: return publish(quality, if (smooth != null) BoardLook.State.HELD else BoardLook.State.NONE)
        val seen = REFERENCE_MM.map { inverse.apply(it) }.map { Point(x0 + it.x * toFrame, y0 + it.y * toFrame) }
        if (seen.any { !it.x.isFinite() || !it.y.isFinite() }) return publish(quality, BoardLook.State.HELD)

        val current = smooth
        if (current == null) { smooth = seen; return publish(quality, BoardLook.State.INIT) }
        val deviation = meanDistance(seen, current) / radius(current)
        if (deviation < acceptFraction) {
            val a = alpha * quality
            smooth = current.indices.map { Point(current[it].x + a * (seen[it].x - current[it].x), current[it].y + a * (seen[it].y - current[it].y)) }
            candidates.clear()
            return publish(quality, BoardLook.State.TRACKING)
        }
        if (candidates.isNotEmpty() && meanDistance(seen, candidates.last()) / radius(seen) > acceptFraction) candidates.clear()
        candidates.add(seen)
        if (candidates.size >= confirm) {
            smooth = seen.indices.map { i -> Point(candidates.map { it[i].x }.average(), candidates.map { it[i].y }.average()) }
            candidates.clear()
            return publish(quality, BoardLook.State.MOVED)
        }
        return publish(quality, BoardLook.State.HELD)
    }

    private fun publish(quality: Double, state: BoardLook.State): BoardLook {
        val corners = smooth?.drop(1)
        return BoardLook(corners, quality, state).also { last = it }
    }

    private fun radius(p: List<Point>) = p.drop(1).map { hypot(it.x - p[0].x, it.y - p[0].y) }.average().takeIf { it > 0 } ?: 1.0
    private fun meanDistance(a: List<Point>, b: List<Point>) = a.indices.map { hypot(a[it].x - b[it].x, a[it].y - b[it].y) }.average()

    private fun toFloats(window: ColorFrame): FloatArray {
        val rgb = window.rgb
        return FloatArray(rgb.size) { (rgb[it].toInt() and 0xFF) / 255f }
    }

    private class Cells(val n: Int, val sx: DoubleArray, val sy: DoubleArray, val mx: DoubleArray, val my: DoubleArray)

    private fun cells(out: FloatArray, limit: Int): Cells {
        val on = ArrayList<Int>()
        for (i in 0 until grid * grid) if (out[i * 3 + 2] > 0f) on.add(i)
        if (on.size > limit) { on.shuffle(random); while (on.size > limit) on.removeAt(on.lastIndex) }
        val stride = size.toDouble() / grid
        return Cells(
            on.size,
            DoubleArray(on.size) { (on[it] % grid + 0.5) * stride },
            DoubleArray(on.size) { (on[it] / grid + 0.5) * stride },
            DoubleArray(on.size) { out[on[it] * 3] * MM_SCALE },
            DoubleArray(on.size) { out[on[it] * 3 + 1] * MM_SCALE },
        )
    }

    /** Input pixel to board mm. */
    private fun fitBoard(out: FloatArray): Homography? {
        val c = cells(out, MAX_POINTS)
        if (c.n < MIN_CELLS) return null
        var best: Homography? = null
        var bestInliers = 0
        repeat(ITERATIONS) {
            val pick = IntArray(4) { random.nextInt(c.n) }
            if (pick.toSet().size < 4) return@repeat
            val h = runCatching {
                Homography.fromFourPoints(pick.map { Point(c.sx[it], c.sy[it]) }, pick.map { Point(c.mx[it], c.my[it]) })
            }.getOrNull() ?: return@repeat
            val n = countInliers(h, c, RANSAC_MM, beat = bestInliers)
            if (n > bestInliers) { bestInliers = n; best = h }
        }
        val h0 = best ?: return null
        if (bestInliers < MIN_CELLS) return null
        return refine(h0, c) ?: h0
    }

    // Only the two refinement passes need indices. Avoid building 120 boxed lists
    // per frame and stop testing a trial once it cannot beat the current best.
    private fun countInliers(
        h: Homography, c: Cells, tolerance: Double, beat: Int = -1, indices: IntArray? = null,
    ): Int {
        val m = h.matrix
        val limit = tolerance * tolerance
        var count = 0
        for (i in 0 until c.n) {
            if (count + c.n - i <= beat) return count
            val w = m[6] * c.sx[i] + m[7] * c.sy[i] + m[8]
            if (abs(w) < 1e-9) continue
            val px = (m[0] * c.sx[i] + m[1] * c.sy[i] + m[2]) / w
            val py = (m[3] * c.sx[i] + m[4] * c.sy[i] + m[5]) / w
            val dx = px - c.mx[i]
            val dy = py - c.my[i]
            if (dx * dx + dy * dy < limit) {
                if (indices != null) indices[count] = i
                count++
            }
        }
        return count
    }

    private fun quality(out: FloatArray, h: Homography): Double {
        val c = cells(out, Int.MAX_VALUE)
        if (c.n < MIN_CELLS) return 0.0
        return countInliers(h, c, toleranceMm).toDouble() / c.n
    }

    /** Least squares over the inliers of [h0] (normalised coordinates, normal equations), a few rounds. */
    private fun refine(h0: Homography, c: Cells): Homography? {
        var h = h0
        val indices = IntArray(c.n)
        repeat(2) {
            val count = countInliers(h, c, RANSAC_MM, indices = indices)
            if (count < 8) return null
            val s = size / 2.0
            val a = Array(8) { DoubleArray(9) }
            for (j in 0 until count) {
                val i = indices[j]
                val x = (c.sx[i] - s) / s; val y = (c.sy[i] - s) / s
                val u = c.mx[i] / MM_SCALE; val v = c.my[i] / MM_SCALE
                val r1 = doubleArrayOf(x, y, 1.0, 0.0, 0.0, 0.0, -u * x, -u * y)
                val r2 = doubleArrayOf(0.0, 0.0, 0.0, x, y, 1.0, -v * x, -v * y)
                for (p in 0 until 8) {
                    for (q in 0 until 8) a[p][q] += r1[p] * r1[q] + r2[p] * r2[q]
                    a[p][8] += r1[p] * u + r2[p] * v
                }
            }
            val sol = gauss(a) ?: return null
            val n = doubleArrayOf(sol[0], sol[1], sol[2], sol[3], sol[4], sol[5], sol[6], sol[7], 1.0)
            // normalised (x - s) / s -> u / 100 back to pixels -> mm: H = Td^-1 * Hn * Ts
            val ts = doubleArrayOf(1 / s, 0.0, -1.0, 0.0, 1 / s, -1.0, 0.0, 0.0, 1.0)
            val td = doubleArrayOf(MM_SCALE, 0.0, 0.0, 0.0, MM_SCALE, 0.0, 0.0, 0.0, 1.0)
            val full = mul(td, mul(n, ts))
            h = runCatching { Homography.fromMatrix(full) }.getOrNull() ?: return null
        }
        return h
    }

    private fun mul(a: DoubleArray, b: DoubleArray) = DoubleArray(9) { k ->
        val r = k / 3; val col = k % 3
        a[r * 3] * b[col] + a[r * 3 + 1] * b[3 + col] + a[r * 3 + 2] * b[6 + col]
    }

    private fun gauss(a: Array<DoubleArray>): DoubleArray? {
        val n = 8
        for (col in 0 until n) {
            var pivot = col
            for (row in col + 1 until n) if (abs(a[row][col]) > abs(a[pivot][col])) pivot = row
            if (abs(a[pivot][col]) < 1e-12) return null
            val t = a[col]; a[col] = a[pivot]; a[pivot] = t
            for (row in 0 until n) {
                if (row == col) continue
                val f = a[row][col] / a[col][col]
                for (k in col..n) a[row][k] -= f * a[col][k]
            }
        }
        return DoubleArray(n) { a[it][n] / a[it][it] }
    }

    companion object {
        const val MM_SCALE = 100.0
        private const val MAX_POINTS = 1500
        private const val MIN_CELLS = 40
        private const val ITERATIONS = 120
        private const val RANSAC_MM = 4.0

        /** For a moving phone the current dense fit must drive both cropping and scoring. */
        fun live(net: BoardNet) = BoardCalibrator(net, acceptFraction = 0.01, confirm = 1).apply {
            stillness = BoardStillness()
        }

        /** Auto 3 keeps checking the original edge samples every frame, even when skipping BoardNet. */
        fun fastLive(net: BoardNet) = live(net).apply { reuseLimit = 5 }

        /** Refresh from this image after flow loss, with no reuse of the displaced pose. */
        fun video(net: BoardNet) = BoardCalibrator(net, acceptFraction = .001, confirm = 1)

        /** Bull then the four corners, in BoardNet mm (y down; [BoardGeometry] has y up). */
        val REFERENCE_MM: List<Point> = listOf(Point(0.0, 0.0)) + BoardGeometry.MODEL_CALIBRATION_POINTS.map { Point(it.x, -it.y) }
    }
}
