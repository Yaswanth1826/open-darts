package com.opendarts.vision.ml

import kotlin.math.abs

/**
 * Tells whether a camera frame still shows the same scene as the one before, so the network need not run again. The frame is cut into blocks
 * and each block's average brightness is compared; the whole picture's brightness change is removed first, so a flickering light does not count.
 * A dart is small, but it still moves one block's average by more than [BLOCK_LEVELS].
 */
class FrameChange {
    private var last: IntArray? = null
    private var width = 0
    private var height = 0
    private val changes = BooleanArray(COLUMNS * ROWS)

    /** True when [frame] differs from the previous one given to this method (or there was none). */
    fun changed(frame: ColorFrame): Boolean {
        val now = blocks(frame)
        val before = last
        val sameSize = width == frame.width && height == frame.height
        last = now
        width = frame.width
        height = frame.height
        if (before == null || !sameSize) {
            changes.fill(true)
            return true
        }
        val shift = (0 until now.size).sumOf { now[it] - before[it] } / now.size
        for (i in now.indices) changes[i] = abs(now[i] - before[i] - shift) > BLOCK_LEVELS
        return changes.any { it }
    }

    /** Reuse the same motion grid to invalidate a cached empty zoom around a tip. */
    fun changedNear(pixelX: Double, pixelY: Double): Boolean {
        val x = (pixelX * COLUMNS / width).toInt()
        val y = (pixelY * ROWS / height).toInt()
        for (row in maxOf(0, y - 1)..minOf(ROWS - 1, y + 1)) {
            for (col in maxOf(0, x - 1)..minOf(COLUMNS - 1, x + 1)) {
                if (changes[row * COLUMNS + col]) return true
            }
        }
        return false
    }

    private fun blocks(frame: ColorFrame): IntArray {
        val w = frame.width
        val h = frame.height
        val out = IntArray(COLUMNS * ROWS)
        val rgb = frame.rgb
        for (by in 0 until ROWS) for (bx in 0 until COLUMNS) {
            val x0 = bx * w / COLUMNS
            val x1 = (bx + 1) * w / COLUMNS
            val y0 = by * h / ROWS
            val y1 = (by + 1) * h / ROWS
            var sum = 0L
            var n = 0
            var y = y0
            while (y < y1) {
                var x = x0
                while (x < x1) {
                    val i = (y * w + x) * 3
                    sum += (rgb[i].toInt() and 0xFF) + (rgb[i + 1].toInt() and 0xFF) * 2 + (rgb[i + 2].toInt() and 0xFF)
                    n++
                    x += STEP
                }
                y += STEP
            }
            out[by * COLUMNS + bx] = if (n == 0) 0 else (sum / (n * 4)).toInt()
        }
        return out
    }

    private companion object {
        const val COLUMNS = 32
        const val ROWS = 24
        const val STEP = 3
        const val BLOCK_LEVELS = 4
    }
}
