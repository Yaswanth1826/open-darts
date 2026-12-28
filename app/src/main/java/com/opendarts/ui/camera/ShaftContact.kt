package com.opendarts.ui.camera

import com.opendarts.geometry.Point
import com.opendarts.vision.ml.TwoPassDetector
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.round

/** Mirrors training/shaft_detect.py. The scorer never reads this estimate. */
internal object ShaftContact {
    private const val SCALE = 640 * TwoPassDetector.FLAT_SCALE
    data class Crop(val x: Int, val y: Int, val pair: FloatArray)
    data class Estimate(val board: Point, val tip: Double, val shaft: Double)
    private data class Vote(val x: Double, val y: Double, val strength: Double, val shaft: Boolean)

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

    fun decode(crop: Crop, out: FloatArray): Estimate? {
        require(out.size == 40 * 40 * 6)
        val votes = ArrayList<Vote>()
        val heat = DoubleArray(1600)
        // Each source votes for a contact. Smooth the binned votes with a
        // 5x5 Gaussian and start from the peak to avoid averaging separate darts.
        for (i in out.indices step 3) {
            if (out[i] <= 1f) continue
            val shaft = i % 6 == 3
            val reach = if (shaft) 40.0 else 8.0
            val x = i / 6 % 40 * 4 + 1.5 + out[i + 1] * reach
            val y = i / 6 / 40 * 4 + 1.5 + out[i + 2] * reach
            val strength = (if (shaft) .45 else 1.0) / (1 + exp(3.0 - out[i]))
            votes += Vote(x, y, strength, shaft)
            val col = floor((x + .5) / 4).toInt()
            val row = floor((y + .5) / 4).toInt()
            if (col !in 0..39 || row !in 0..39) continue
            for (dy in -2..2) for (dx in -2..2) {
                if (row + dy in 0..39 && col + dx in 0..39)
                    heat[(row + dy) * 40 + col + dx] += strength * exp(-.5 * (dx * dx + dy * dy))
            }
        }
        val peak = heat.indices.maxBy { heat[it] }
        if (heat[peak] <= 0) return null
        var px = peak % 40 * 4 + 1.5
        var py = peak / 40 * 4 + 1.5
        var total = 0.0
        var shaft = 0.0
        for (scale in listOf(6.0, 4.0, 3.0)) {
            var sx = 0.0
            var sy = 0.0
            total = 0.0
            shaft = 0.0
            for (v in votes) {
                val dx = v.x - px
                val dy = v.y - py
                val w = v.strength * exp(-.5 * (dx * dx + dy * dy) / (scale * scale))
                sx += w * v.x
                sy += w * v.y
                total += w
                if (v.shaft) shaft += w
            }
            if (!total.isFinite() || total <= 0) return null
            px = sx / total
            py = sy / total
        }
        return Estimate(Point((crop.x + px - 320) / SCALE, (320 - crop.y - py) / SCALE), total - shaft, shaft)
    }
}
