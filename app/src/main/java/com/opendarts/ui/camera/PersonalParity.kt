package com.opendarts.ui.camera

import kotlin.math.abs

/**
 * One check when starting the RGB Personal detector. Use the same input buffer
 * for both interpreters. Background anchors provide a signal on an empty board.
 * Their regressed box sizes are unused and can overflow in reduced precision.
 */
internal object PersonalParity {
    private const val ROW = 9
    private const val ANCHORS = 8400

    data class Result(val meanXY: Double, val maxScoreDelta: Float) {
        // Recorded channel swaps averaged >1.28 px. Matched colors averaged
        // <0.08 px. Keep a margin for ordinary floating-point variation.
        val accepted: Boolean get() = meanXY <= 0.5 && maxScoreDelta <= 0.25f
    }

    private val invalid = Result(Double.POSITIVE_INFINITY, Float.POSITIVE_INFINITY)

    fun compare(cpu: FloatArray, gpu: FloatArray): Result {
        if (cpu.size != ANCHORS * ROW || gpu.size != cpu.size) return invalid
        var distance = 0.0
        var maxScore = 0f
        for (i in cpu.indices step ROW) {
            distance += abs(cpu[i] - gpu[i]) + abs(cpu[i + 1] - gpu[i + 1])
            for (j in i + 4 until i + ROW) {
                val delta = abs(cpu[j] - gpu[j])
                if (!delta.isFinite()) return invalid
                maxScore = maxOf(maxScore, delta)
            }
        }
        if (!distance.isFinite()) return invalid
        return Result(distance / (2 * ANCHORS), maxScore)
    }
}
