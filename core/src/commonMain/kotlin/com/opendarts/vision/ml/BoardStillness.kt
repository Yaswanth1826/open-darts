package com.opendarts.vision.ml

import com.opendarts.geometry.BoardGeometry
import com.opendarts.geometry.Homography
import com.opendarts.geometry.Point
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Checks whether a recently fitted board is still in the same pixels. Sample high-contrast
 * edges all over the scoring surface. A landing dart can cover a few of them. A pan, zoom
 * or hand will change many. Always compare to the last actual fit, never to a reused frame.
 */
internal class BoardStillness {
    private val indices = IntArray(41 * 41)
    private val values = IntArray(indices.size)
    private var width = 0
    private var height = 0
    private var count = 0

    fun clear() { count = 0 }

    fun capture(frame: ColorFrame, corners: List<Point>) {
        clear()
        val fit = runCatching { Homography.fromFourPoints(BoardGeometry.MODEL_CALIBRATION_POINTS, corners) }
            .getOrNull() ?: return
        width = frame.width
        height = frame.height
        val quadrants = IntArray(4)
        for (row in -20..20) for (col in -20..20) {
            if (row * row + col * col > 20 * 20) continue
            val point = fit.apply(col * 8.0, row * 8.0)
            if (!point.x.isFinite() || !point.y.isFinite()) continue
            val x = point.x.roundToInt()
            val y = point.y.roundToInt()
            if (x !in 3 until width - 3 || y !in 3 until height - 3) continue
            val i = (y * width + x) * 3
            val dx = abs(luma(frame.rgb, i - 6) - luma(frame.rgb, i + 6))
            val dy = abs(luma(frame.rgb, i - 6 * width) - luma(frame.rgb, i + 6 * width))
            if (maxOf(dx, dy) < 70) continue
            indices[count] = i
            values[count++] = sample(frame.rgb, i)
            quadrants[(if (col < 0) 1 else 0) + (if (row < 0) 2 else 0)]++
        }
        if (quadrants.any { it < 12 }) clear()
    }

    fun matches(frame: ColorFrame): Boolean {
        if (count < 80 || frame.width != width || frame.height != height) return false
        var changed = 0
        for (n in 0 until count) {
            if (abs(sample(frame.rgb, indices[n]) - values[n]) > 22 && ++changed * 6 > count) return false
        }
        return true
    }

    private fun sample(rgb: ByteArray, i: Int): Int =
        (luma(rgb, i) * 2 + luma(rgb, i - 3) + luma(rgb, i + 3) +
            luma(rgb, i - width * 3) + luma(rgb, i + width * 3)) / 6

    private fun luma(rgb: ByteArray, i: Int): Int =
        ((rgb[i].toInt() and 255) + (rgb[i + 1].toInt() and 255) * 2 + (rgb[i + 2].toInt() and 255)) / 4
}
