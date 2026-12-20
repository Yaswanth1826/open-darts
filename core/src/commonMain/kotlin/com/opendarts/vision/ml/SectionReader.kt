package com.opendarts.vision.ml

import com.opendarts.game.model.DartHit
import com.opendarts.geometry.BoardGeometry
import com.opendarts.geometry.Homography
import com.opendarts.geometry.Point
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.time.TimeSource

/**
 * SectionNet: reads the score of the newest dart from the flattened board before and after the throw.
 * Input is [inputSize] x [inputSize] pixels with 6 channels last (before RGB, then after RGB, 0..1); output is
 * [inputSize / 2] square with [SectionReader.CHANNELS] channels last: 7 ring logits, 20 sector logits, new-dart heat, all-dart heat, tip offset x and y.
 */
interface SectionNet {
    val inputSize: Int
    fun run(input: FloatArray): FloatArray
}

/** The section SectionNet read for a dart: its score, where it put the tip (board mm, y up) and how sure it was (0..1). */
data class SectionReading(val read: DartHit, val tip: Point, val strength: Float)

class SectionReader(private val net: SectionNet, private val heatThreshold: Double = 0.5, private val matchMm: Double = 12.0) {
    class Spent {
        var warpMs = 0L
        var netMs = 0L
        var decodeMs = 0L
        val totalMs: Long get() = warpMs + netMs + decodeMs
    }
    val spent = Spent()

    /**
     * The reading for the dart that [near] (board mm) points at: the new-dart peak closest to it within [matchMm], or null when
     * SectionNet saw no new dart there or a board could not be flattened. [beforeFit] and [afterFit] take board mm to frame pixels.
     */
    fun read(before: ColorFrame, beforeFit: Homography, after: ColorFrame, afterFit: Homography, near: Point): SectionReading? {
        val size = net.inputSize
        val start = TimeSource.Monotonic.markNow()
        val a = flatten(before, beforeFit, size) ?: return null
        val b = flatten(after, afterFit, size) ?: return null
        val input = FloatArray(size * size * 6)
        var o = 0
        for (i in 0 until size * size) {
            for (c in 0 until 3) input[o++] = (a.rgb[i * 3 + c].toInt() and 0xFF) / 255f
            for (c in 0 until 3) input[o++] = (b.rgb[i * 3 + c].toInt() and 0xFF) / 255f
        }
        spent.warpMs = start.elapsedNow().inWholeMilliseconds
        val netStart = TimeSource.Monotonic.markNow()
        val out = net.run(input)
        spent.netMs = netStart.elapsedNow().inWholeMilliseconds
        val decodeStart = TimeSource.Monotonic.markNow()
        return decode(out, size / 2, near).also { spent.decodeMs = decodeStart.elapsedNow().inWholeMilliseconds }
    }

    private fun flatten(frame: ColorFrame, fit: Homography, size: Int): ColorFrame? {
        val flat = BoardGeometry.MODEL_CALIBRATION_POINTS.map { Point(size * (0.5 + TwoPassDetector.FLAT_SCALE * it.x), size * (0.5 - TwoPassDetector.FLAT_SCALE * it.y)) }
        val pixels = BoardGeometry.MODEL_CALIBRATION_POINTS.map { fit.apply(it) }
        val toFrame = runCatching { Homography.fromFourPoints(flat, pixels) }.getOrNull() ?: return null
        return frame.warp(toFrame, size)
    }

    internal fun decode(out: FloatArray, side: Int, near: Point): SectionReading? {
        require(out.size == side * side * CHANNELS) { "SectionNet output has ${out.size} values, expected ${side * side * CHANNELS}" }
        val logit = ln(heatThreshold / (1 - heatThreshold)).toFloat()
        fun heat(x: Int, y: Int) = out[(y * side + x) * CHANNELS + NEW_HEAT]
        val perMm = net.inputSize * TwoPassDetector.FLAT_SCALE
        var best: SectionReading? = null
        var bestDistance = matchMm
        for (y in 0 until side) for (x in 0 until side) {
            val h = heat(x, y)
            if (h < logit) continue
            var top = true
            for (dy in -1..1) for (dx in -1..1) {
                val nx = x + dx
                val ny = y + dy
                if (nx in 0 until side && ny in 0 until side && heat(nx, ny) > h) top = false
            }
            if (!top) continue
            val at = (y * side + x) * CHANNELS
            val cx = x + 0.5 + out[at + OFFSET_X].toDouble().coerceIn(-0.75, 0.75)
            val cy = y + 0.5 + out[at + OFFSET_Y].toDouble().coerceIn(-0.75, 0.75)
            val tip = Point((cx * 2 - net.inputSize / 2.0) / perMm, -(cy * 2 - net.inputSize / 2.0) / perMm)
            val d = hypot(tip.x - near.x, tip.y - near.y)
            if (d > bestDistance) continue
            bestDistance = d
            best = SectionReading(SectionRead.hitOf(argmax(out, at, RINGS), argmax(out, at + RINGS, SECTORS)), tip, (1.0 / (1.0 + exp(-h.toDouble()))).toFloat())
        }
        return best
    }

    private fun argmax(a: FloatArray, from: Int, count: Int): Int {
        var best = 0
        for (i in 1 until count) if (a[from + i] > a[from + best]) best = i
        return best
    }

    companion object {
        const val RINGS = 7
        const val SECTORS = 20
        const val NEW_HEAT = RINGS + SECTORS
        const val OFFSET_X = NEW_HEAT + 2
        const val OFFSET_Y = NEW_HEAT + 3
        const val CHANNELS = 31
    }
}
