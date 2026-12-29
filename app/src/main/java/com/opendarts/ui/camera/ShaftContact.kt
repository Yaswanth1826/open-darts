package com.opendarts.ui.camera

import com.opendarts.geometry.Point
import com.opendarts.vision.ml.TwoPassDetector
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.round

/** Mirrors training/shaft_detect.py. Crop diagnostics and full-board video detection share these vote units. */
internal object ShaftContact {
    private const val SCALE = 640 * TwoPassDetector.FLAT_SCALE
    data class Crop(val x: Int, val y: Int, val pair: FloatArray)
    data class Estimate(val board: Point, val tip: Double, val shaft: Double, val axisLength: Double,
        val axisX: Double, val axisY: Double)
    private data class Vote(val x: Double, val y: Double, val strength: Double, val shaft: Boolean, val u: Double, val v: Double)

    fun crop(before: ByteArray, after: ByteArray, target: Point, mirrored: Boolean): Crop {
        require(before.size == 640 * 640 * 3 && before.size == after.size)
        fun origin(p: Double) = (round((p - 80) / 8).toInt() * 8).coerceIn(0, 480)
        val x = origin(320 + SCALE * target.x)
        val y = origin(320 - SCALE * target.y)
        fun grey(rgb: ByteArray, i: Int): Float {
            val r = rgb[i].toInt() and 255
            val g = rgb[i + 1].toInt() and 255
            val b = rgb[i + 2].toInt() and 255
            return ((299 * r + 587 * g + 114 * b + 500) / 1000) / 255f
        }
        val pair = FloatArray(160 * 160 * 2)
        var j = 0
        for (row in y until y + 160) for (col in x until x + 160) {
            val i = 3 * (row * 640 + if (mirrored) 639 - col else col)
            pair[j++] = grey(before, i)
            pair[j++] = grey(after, i)
        }
        return Crop(x, y, pair)
    }

    /** Crop from already unmirrored, aligned video luma, reusing the input array. */
    fun videoCrop(before: ByteArray, after: ByteArray, target: Point, pair: FloatArray): Crop {
        fun origin(p: Double) = (round((p - 80) / 8).toInt() * 8).coerceIn(0, 480)
        val x = origin(320 + SCALE * target.x)
        val y = origin(320 - SCALE * target.y)
        return fill(before, after, x, y, pair)
    }

    private fun fill(before: ByteArray, after: ByteArray, x: Int, y: Int, pair: FloatArray): Crop {
        var j = 0
        for (row in y until y + 160) for (col in x until x + 160) {
            val i = row * 640 + col
            pair[j++] = (before[i].toInt() and 255) / 255f
            pair[j++] = (after[i].toInt() and 255) / 255f
        }
        return Crop(x, y, pair)
    }

    /** Centre the local net on an integer pixel without stride snapping. This
     * changes the sampling phase of its 4-pixel output grid on a second look. */
    fun centered(before: ByteArray, after: ByteArray, target: Point, pair: FloatArray): Crop {
        val x = round(320 + SCALE*target.x - 80).toInt().coerceIn(0, 480)
        val y = round(320 - SCALE*target.y - 80).toInt().coerceIn(0, 480)
        return fill(before, after, x, y, pair)
    }

    /** Mirror both temporal channels together. A local pixel u maps to 159-u. */
    fun reflect(crop: Crop, buffer: FloatArray): Crop {
        for (row in 0 until 160) for (x in 0 until 160) {
            val src = (row*160 + x)*2
            val dst = (row*160 + 159-x)*2
            buffer[dst] = crop.pair[src]
            buffer[dst+1] = crop.pair[src+1]
        }
        return Crop(crop.x, crop.y, buffer)
    }

    fun unreflect(crop: Crop, hit: Estimate): Estimate {
        val x = (2*crop.x + 159 - 640) / SCALE - hit.board.x
        return hit.copy(board = Point(x, hit.board.y), axisX = -hit.axisX)
    }

    fun decode(crop: Crop, out: FloatArray) = decode(crop.x, crop.y, 40, out)
    fun fullBoard(out: FloatArray) = decode(0, 0, 160, out)

    private fun decode(left: Int, top: Int, n: Int, out: FloatArray): Estimate? {
        require(out.size == n * n * 6)
        val votes = ArrayList<Vote>()
        val heat = DoubleArray(n * n)
        // Each source votes for a contact. Smooth the binned votes with a
        // 5x5 Gaussian and start from the peak to avoid averaging separate darts.
        for (i in out.indices step 3) {
            if (out[i] <= 1f) continue
            val shaft = i % 6 == 3
            val reach = if (shaft) 40.0 else 8.0
            val u = i / 6 % n * 4 + 1.5
            val v = i / 6 / n * 4 + 1.5
            val x = u + out[i + 1] * reach
            val y = v + out[i + 2] * reach
            val strength = (if (shaft) .45 else 1.0) / (1 + exp(3.0 - out[i]))
            votes += Vote(x, y, strength, shaft, u, v)
            val col = floor((x + .5) / 4).toInt()
            val row = floor((y + .5) / 4).toInt()
            if (col !in 0 until n || row !in 0 until n) continue
            for (dy in -2..2) for (dx in -2..2) {
                if (row + dy in 0 until n && col + dx in 0 until n)
                    heat[(row + dy) * n + col + dx] += strength * exp(-.5 * (dx * dx + dy * dy))
            }
        }
        val peak = heat.indices.maxBy { heat[it] }
        if (heat[peak] <= 0) return null
        var px = peak % n * 4 + 1.5
        var py = peak / n * 4 + 1.5
        var total = 0.0
        var shaft = 0.0
        var ax = 0.0
        var ay = 0.0
        for (scale in listOf(6.0, 4.0, 3.0)) {
            var sx = 0.0
            var sy = 0.0
            total = 0.0
            shaft = 0.0
            ax = 0.0
            ay = 0.0
            for (v in votes) {
                val dx = v.x - px
                val dy = v.y - py
                val w = v.strength * exp(-.5 * (dx * dx + dy * dy) / (scale * scale))
                sx += w * v.x
                sy += w * v.y
                total += w
                if (v.shaft) {
                    shaft += w
                    ax += w * v.u
                    ay += w * v.v
                }
            }
            if (!total.isFinite() || total <= 0) return null
            px = sx / total
            py = sy / total
        }
        val length = if (shaft > 0) kotlin.math.hypot(ax / shaft - px, ay / shaft - py) else 0.0
        return Estimate(Point((left + px - 320) / SCALE, (320 - top - py) / SCALE), total - shaft, shaft, length,
            if (length > 0) (ax / shaft - px) / length else 0.0,
            if (length > 0) (ay / shaft - py) / length else 0.0)
    }
}
