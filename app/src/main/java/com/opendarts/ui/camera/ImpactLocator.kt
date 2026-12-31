package com.opendarts.ui.camera

import com.opendarts.geometry.Point
import com.opendarts.vision.ml.TwoPassDetector
import kotlin.math.abs
import kotlin.math.hypot

/** Locate an impact for a small ShaftNet search. This only chooses where to look.
 * Grid points that can be explained by a two-pixel shift of the previous image
 * are discarded before looking for spatially connected change. */
internal class ImpactLocator {
    private val grid = BooleanArray(160 * 160)
    private val queue = IntArray(grid.size)
    private val neighbours = IntArray(25) { (it/5 - 2)*640 + it%5 - 2 }
    var concentrated = false
        private set
    var residual = 0
        private set
    var broad = false
        private set

    // A first full-board search only needs a small amount of new structure.
    // Stop well before the eight connected sites required for a crop.
    fun hasNewStructure(before: ByteArray, after: ByteArray): Boolean {
        var count = 0
        for (y in 18 until 622 step 4) for (x in 18 until 622 step 4) {
            val i = y * 640 + x
            val v = after[i].toInt() and 255
            val original = before[i].toInt() and 255
            if (abs(original - v) >= 36 && unexplained(before, i, original, v) && ++count >= 4) return true
        }
        return false
    }

    private fun unexplained(before: ByteArray, i: Int, original: Int, v: Int): Boolean {
        var lo = original
        var hi = original
        for (offset in neighbours) {
            val b = before[i+offset].toInt() and 255
            lo = minOf(lo, b)
            hi = maxOf(hi, b)
            if (v <= hi + 34 && v >= lo - 34) return false
        }
        return true
    }

    fun locate(before: ByteArray, after: ByteArray, reflected: Boolean): Point? {
        broad = false
        concentrated = false
        residual = 0
        grid.fill(false)
        var raw = 0
        var count = 0
        // Four empty grid cells at every edge let the flood fill stay bounds-free.
        for (y in 4 until 156) for (x in 4 until 156) {
            val i = (4*y + 2)*640 + 4*x + 2
            val v = after[i].toInt() and 255
            val original = before[i].toInt() and 255
            if (abs(original - v) < 36) continue
            if (++raw > 3600) {
                broad = true
                return null
            }
            if (unexplained(before, i, original, v)) {
                grid[y*160+x] = true
                count++
            }
        }
        residual = count
        if (count > 750) broad = true
        if (broad || count < 8) return null

        var largest = 0
        var tipX = 0
        var tipY = 0
        for (at in grid.indices) {
            if (!grid[at]) continue
            var head = 0
            var size = 1
            queue[0] = at
            grid[at] = false
            var end = at % 160
            while (head < size) {
                val i = queue[head++]
                val x = i % 160
                end = if (reflected) minOf(end, x) else maxOf(end, x)
                for (dy in -4..4) for (dx in -4..4) {
                    val j = i + dy*160 + dx
                    if (grid[j]) {
                        grid[j] = false
                        queue[size++] = j
                    }
                }
            }
            if (size <= largest) continue
            // The input is in true board coordinates. On the opposite side
            // the visible shaft extends right from the contact instead of left.
            var sum = 0
            var n = 0
            for (k in 0 until size) if (abs(queue[k] % 160 - end) <= 5) {
                sum += queue[k] / 160
                n++
            }
            largest = size
            tipX = end*4 + 2
            tipY = sum*4/n + 2
        }
        concentrated = largest*4 >= count*3
        if (largest < 8 || largest*3 < count) return null
        val scale = 640 * TwoPassDetector.FLAT_SCALE
        val target = Point((tipX-320)/scale, (320-tipY)/scale)
        return target.takeIf { hypot(it.x, it.y) <= 215 }
    }
}
