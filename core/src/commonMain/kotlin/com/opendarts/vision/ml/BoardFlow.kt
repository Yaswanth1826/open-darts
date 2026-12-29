package com.opendarts.vision.ml

import com.opendarts.geometry.BoardGeometry
import com.opendarts.geometry.Homography
import com.opendarts.geometry.Point
import com.opendarts.vision.GrayFrame
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Sparse direct alignment to a fixed BoardNet keyframe. The previous transform
 * only seeds the next search. Never integrate incremental motion as calibration.
 * Translation, roll and uniform zoom are cheap to follow. Perspective changes,
 * a covered board or motion beyond the search range require a new BoardNet fit.
 * Input luminance is half resolution, corners are in full camera pixels.
 */
class BoardFlow(private val anchor: GrayFrame, private val corners: List<Point>, cacheReference: Boolean) {
    constructor(anchor: GrayFrame, corners: List<Point>) : this(anchor, corners, false)
    data class Pose(val corners: List<Point>, val view: ByteArray, val error: Double, val shift: Double)
    private val map = Homography.fromFourPoints(BoardGeometry.MODEL_CALIBRATION_POINTS, corners)
    private val centre = map.apply(0.0, 0.0)
    private val radius = corners.map { hypot(it.x - centre.x, it.y - centre.y) }.average()
    private val samples = buildList {
        for (y in -19..19) for (x in -19..19) if (x*x + y*y <= 19*19) {
            val p = map.apply(x * 8.5, y * 8.5)
            add(Site((p.x - centre.x) / radius, (p.y - centre.y) / radius,
                (if (x > 0) 1 else 0) + (if (y > 0) 2 else 0)))
        }
    }
    private data class Site(val x: Double, val y: Double, val quadrant: Int)
    private val grid = Array(96 * 96) {
        val p = map.apply((it % 96 - 47.5) * 4, (47.5 - it / 96) * 4)
        Site((p.x - centre.x) / radius, (p.y - centre.y) / radius, 0)
    }
    private val templates = pyramid(anchor)

    // The reference never moves during the life of this flow. Cache each
    // level on first use, so a stationary camera never builds coarse tables.
    private class Reference(n: Int) {
        val value = DoubleArray(n)
        val dx = DoubleArray(n)
        val dy = DoubleArray(n)
        val valid = BooleanArray(n)
    }
    private val reference = if (cacheReference) arrayOfNulls<Reference>(templates.size) else null
    private fun level(index: Int): Reference? {
        val tables = reference ?: return null
        tables[index]?.let { return it }
        val ref = templates[index]
        val step = (2 shl index).toDouble()
        val table = Reference(samples.size)
        for ((i, s) in samples.withIndex()) {
            val x = (centre.x + radius * s.x) / step - .5
            val y = (centre.y + radius * s.y) / step - .5
            table.valid[i] = x >= 1 && y >= 1 && x < ref.width - 2 && y < ref.height - 2
            table.value[i] = ref.read(x,y)
            table.dx[i] = ref.read(x+1,y) - ref.read(x-1,y)
            table.dy[i] = ref.read(x,y+1) - ref.read(x,y-1)
        }
        tables[index] = table
        return table
    }
    // tx, ty, change of radius, tangential displacement (all in full pixels).
    private var seed = DoubleArray(4)

    fun track(frame: GrayFrame): Pose? {
        if (frame.width != anchor.width || frame.height != anchor.height || radius < 64) return null
        val params = seed.copyOf()
        var error = verify(frame, params)
        if (error == null || error > 4.0) {
            val images = pyramid(frame)
            for (level in images.indices.reversed()) {
                val step = (2 shl level).toDouble()
                if (radius / step < 9) continue
                for (iteration in 0 until 7) {
                    val delta = refine(templates[level], images[level], params, step, this.level(level)) ?: return null
                    for (i in params.indices) params[i] += delta[i] * step
                    if (delta.all { abs(it) < .035 }) break
                }
            }
            error = verify(frame, params) ?: return null
        }
        if (abs(params[3]) > .30 * radius || abs(params[2]) > .20 * radius) return null
        val fit = corners.map {
            val x = (it.x - centre.x) / radius
            val y = (it.y - centre.y) / radius
            Point(it.x + params[0] + x * params[2] - y * params[3],
                it.y + params[1] + y * params[2] + x * params[3])
        }
        val view = ByteArray(grid.size) { i ->
            val s = grid[i]
            frame.read(px(s, params) / 2 - .5, py(s, params) / 2 - .5).coerceAtLeast(0.0).toInt().toByte()
        }
        seed = params
        return Pose(fit, view, error, fit.indices.maxOf { hypot(fit[it].x - corners[it].x, fit[it].y - corners[it].y) })
    }

    private fun px(s: Site, p: DoubleArray) = centre.x + p[0] + (radius + p[2])*s.x - p[3]*s.y
    private fun py(s: Site, p: DoubleArray) = centre.y + p[1] + (radius + p[2])*s.y + p[3]*s.x

    private fun verify(frame: GrayFrame, p: DoubleArray): Double? {
        var sum = 0.0
        var visible = 0
        val edges = IntArray(4)
        val bad = IntArray(4)
        val fixed = level(0)
        for ((i, s) in samples.withIndex()) {
            val x = (centre.x + radius * s.x) / 2 - .5
            val y = (centre.y + radius * s.y) / 2 - .5
            val a = fixed?.value?.get(i) ?: anchor.read(x, y)
            val b = frame.read(px(s,p) / 2 - .5, py(s,p) / 2 - .5)
            if (a < 0 || b < 0) continue
            visible++
            val diff = abs(a - b)
            sum += diff
            val dx = fixed?.dx?.get(i) ?: (anchor.read(x+1,y) - anchor.read(x-1,y))
            val dy = fixed?.dy?.get(i) ?: (anchor.read(x,y+1) - anchor.read(x,y-1))
            if (abs(dx) + abs(dy) > 40) {
                edges[s.quadrant]++
                if (diff > 25) bad[s.quadrant]++
            }
        }
        if (visible * 20 < samples.size * 19) return null
        if (edges.indices.any { edges[it] < 12 || bad[it] * 4 > edges[it] }) return null
        return (sum / visible).takeIf { it <= 12 }
    }

    /** Robust Lucas-Kanade step. Downweight new darts and other local changes. */
    private fun refine(ref: GrayFrame, frame: GrayFrame, p: DoubleArray, step: Double, fixed: Reference?): DoubleArray? {
        val a = Array(4) { DoubleArray(5) }
        val j = DoubleArray(4)
        for ((i, s) in samples.withIndex()) {
            val value = frame.read(px(s,p) / step - .5, py(s,p) / step - .5)
            if (value < 0) continue
            val dx: Double
            val dy: Double
            val residual: Double
            if (fixed != null) {
                if (!fixed.valid[i]) continue
                dx = fixed.dx[i] * .5
                dy = fixed.dy[i] * .5
                residual = fixed.value[i] - value
            } else {
                val x = (centre.x + radius * s.x) / step - .5
                val y = (centre.y + radius * s.y) / step - .5
                if (x < 1 || y < 1 || x >= ref.width - 2 || y >= ref.height - 2) continue
                dx = (ref.read(x+1,y) - ref.read(x-1,y)) * .5
                dy = (ref.read(x,y+1) - ref.read(x,y-1)) * .5
                residual = ref.read(x,y) - value
            }
            val weight = 24.0 / maxOf(24.0, abs(residual))
            j[0] = dx
            j[1] = dy
            j[2] = s.x*dx + s.y*dy
            j[3] = s.x*dy - s.y*dx
            for (row in 0..3) {
                val w = weight * j[row]
                for (col in 0..3) a[row][col] += w * j[col]
                a[row][4] += w * residual
            }
        }
        for (col in 0..3) {
            if (a[col][col] < 1e-6) return null
            for (row in 0..3) if (row != col) {
                val f = a[row][col] / a[col][col]
                for (k in col..4) a[row][k] -= f * a[col][k]
            }
        }
        return DoubleArray(4) { a[it][4] / a[it][it] }
    }

    private fun GrayFrame.read(x: Double, y: Double): Double {
        if (x < 0 || y < 0 || x >= width - 1 || y >= height - 1) return -1.0
        val i = x.toInt()
        val j = y.toInt()
        val u = x - i
        val v = y - j
        return (1-v)*((1-u)*get(i,j) + u*get(i+1,j)) + v*((1-u)*get(i,j+1) + u*get(i+1,j+1))
    }

    private fun pyramid(frame: GrayFrame): List<GrayFrame> {
        val levels = mutableListOf(frame)
        repeat(3) {
            val f = levels.last()
            val w = f.width / 2
            val h = f.height / 2
            levels.add(GrayFrame(w, h, ByteArray(w*h) {
                val x = it % w * 2
                val y = it / w * 2
                ((f[x,y] + f[x+1,y] + f[x,y+1] + f[x+1,y+1] + 2) / 4).toByte()
            }))
        }
        return levels
    }
}
