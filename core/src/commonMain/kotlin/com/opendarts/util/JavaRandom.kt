package com.opendarts.util

import kotlin.math.ln
import kotlin.math.min
import kotlin.math.sqrt

/**
 * java.util.Random, step for step. A seed gives the same numbers on every platform, which the board detector's search
 * and the synthetic scenes of the tests depend on (kotlin.random.Random would give other numbers and move the results).
 */
class JavaRandom(seed: Long) {
    private var state: Long = (seed xor MULTIPLIER) and MASK
    private var nextGaussianValue = 0.0
    private var haveNextGaussian = false

    private fun next(bits: Int): Int {
        state = (state * MULTIPLIER + ADDEND) and MASK
        return (state ushr (48 - bits)).toInt()
    }

    fun nextInt(): Int = next(32)

    fun nextInt(bound: Int): Int {
        require(bound > 0) { "bound must be positive" }
        var r = next(31)
        val m = bound - 1
        if (bound and m == 0) {
            r = ((bound.toLong() * r.toLong()) shr 31).toInt()
        } else {
            var u = r
            r = u % bound
            while (u - r + m < 0) {
                u = next(31)
                r = u % bound
            }
        }
        return r
    }

    fun nextDouble(): Double = ((next(26).toLong() shl 27) + next(27)) * DOUBLE_UNIT

    fun nextGaussian(): Double {
        if (haveNextGaussian) {
            haveNextGaussian = false
            return nextGaussianValue
        }
        var v1: Double
        var v2: Double
        var s: Double
        do {
            v1 = 2 * nextDouble() - 1
            v2 = 2 * nextDouble() - 1
            s = v1 * v1 + v2 * v2
        } while (s >= 1 || s == 0.0)
        val multiplier = sqrt(-2 * ln(s) / s)
        nextGaussianValue = v2 * multiplier
        haveNextGaussian = true
        return v1 * multiplier
    }

    fun nextBytes(bytes: ByteArray) {
        var i = 0
        while (i < bytes.size) {
            var rnd = nextInt()
            var n = min(bytes.size - i, 4)
            while (n-- > 0) {
                bytes[i++] = rnd.toByte()
                rnd = rnd shr 8
            }
        }
    }

    private companion object {
        const val MULTIPLIER = 0x5DEECE66DL
        const val ADDEND = 0xBL
        const val MASK = 0xFFFFFFFFFFFFL
        const val DOUBLE_UNIT = 1.0 / 9007199254740992.0
    }
}
