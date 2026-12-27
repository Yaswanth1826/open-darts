package com.opendarts.geometry

import com.opendarts.game.model.DartHit
import com.opendarts.game.model.Multiplier
import com.opendarts.util.toDegrees
import com.opendarts.util.toRadians
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.sin

data class Point(val x: Double, val y: Double)

/**
 * Regulation dartboard in millimetres. Board plane: origin at the bullseye, +x to the right, +y up
 * (towards the 20), so a dart at (0, 100) is a treble 20.
 */
object BoardGeometry {
    const val INNER_BULL_RADIUS = 6.35
    const val OUTER_BULL_RADIUS = 15.9
    const val TREBLE_INNER_RADIUS = 99.0
    const val TREBLE_OUTER_RADIUS = 107.0
    const val DOUBLE_INNER_RADIUS = 162.0
    const val DOUBLE_OUTER_RADIUS = 170.0

    /**
     * Where the treble ring really is in a picture flattened with the four corners on the outer double edge. The ring is
     * about 2 mm closer to the bull than the regulation 99-107 mm: measured on 120 labelled photos (band 96-105 mm) and on
     * 40 trebles the player confirmed (95% between 97 and 105 mm, only 75% between 99 and 107 mm).
     */
    const val SEEN_TREBLE_INNER_RADIUS = 97.0
    const val SEEN_TREBLE_OUTER_RADIUS = 105.0

    /** Segment numbers clockwise starting from the top. */
    val SEGMENT_ORDER = intArrayOf(20, 1, 18, 4, 13, 6, 10, 15, 2, 17, 3, 19, 7, 16, 8, 11, 14, 9, 12, 5)

    /** Angle (degrees clockwise from the top) of the wire between segment index i and i+1. */
    private fun wireAngle(index: Int) = index * 18.0 + 9.0

    fun hitAt(x: Double, y: Double): DartHit {
        val r = hypot(x, y)
        if (r > DOUBLE_OUTER_RADIUS) return DartHit.MISS
        if (r <= INNER_BULL_RADIUS) return DartHit.INNER_BULL
        if (r <= OUTER_BULL_RADIUS) return DartHit.OUTER_BULL
        val degrees = (toDegrees(atan2(x, y)) + 360.0 + 9.0) % 360.0
        val number = SEGMENT_ORDER[floor(degrees / 18.0).toInt().coerceIn(0, 19)]
        val multiplier = when {
            r > DOUBLE_INNER_RADIUS -> Multiplier.DOUBLE
            r in TREBLE_INNER_RADIUS..TREBLE_OUTER_RADIUS -> Multiplier.TRIPLE
            else -> Multiplier.SINGLE
        }
        return DartHit(number, multiplier)
    }

    fun hitAt(p: Point) = hitAt(p.x, p.y)

    /** The score of a dart tip at [p] on the board as seen in the camera picture: the treble ring is moved to where it really is. */
    fun hitInPicture(p: Point): DartHit {
        val r = hypot(p.x, p.y)
        if (r < 1e-9) return hitAt(p)
        val k = regulationRadius(r) / r
        return hitAt(p.x * k, p.y * k)
    }

    private fun regulationRadius(r: Double): Double = when {
        r <= OUTER_BULL_RADIUS -> r
        r <= SEEN_TREBLE_INNER_RADIUS -> OUTER_BULL_RADIUS + (r - OUTER_BULL_RADIUS) * (TREBLE_INNER_RADIUS - OUTER_BULL_RADIUS) / (SEEN_TREBLE_INNER_RADIUS - OUTER_BULL_RADIUS)
        r <= SEEN_TREBLE_OUTER_RADIUS -> TREBLE_INNER_RADIUS + (r - SEEN_TREBLE_INNER_RADIUS)
        r <= DOUBLE_OUTER_RADIUS -> TREBLE_OUTER_RADIUS + (r - SEEN_TREBLE_OUTER_RADIUS) * (DOUBLE_OUTER_RADIUS - TREBLE_OUTER_RADIUS) / (DOUBLE_OUTER_RADIUS - SEEN_TREBLE_OUTER_RADIUS)
        else -> r
    }

    /**
     * How far (mm) a tip at [p] is from the nearest scoring boundary as seen in the camera picture: a ring (bull, treble, double edges)
     * or one of the 20 sector wires (not inside the bull). A tip closer than the position uncertainty may score either side.
     */
    fun wireMarginMm(p: Point): Double {
        val r = hypot(p.x, p.y)
        if (r > DOUBLE_OUTER_RADIUS + 20.0) return Double.MAX_VALUE
        var margin = doubleArrayOf(INNER_BULL_RADIUS, OUTER_BULL_RADIUS, SEEN_TREBLE_INNER_RADIUS, SEEN_TREBLE_OUTER_RADIUS, DOUBLE_INNER_RADIUS, DOUBLE_OUTER_RADIUS).minOf { abs(r - it) }
        if (r > OUTER_BULL_RADIUS && r < DOUBLE_OUTER_RADIUS) {
            val degrees = (toDegrees(atan2(p.x, p.y)) + 360.0) % 360.0
            val m = (degrees + 9.0) % 18.0
            val off = minOf(m, 18.0 - m)
            margin = minOf(margin, r * sin(toRadians(off)))
        }
        return margin
    }

    /** Millimetre position of the middle of a scoring area; used for drawing and tests. */
    fun centreOf(hit: DartHit): Point {
        if (hit.base == 0) return Point(0.0, DOUBLE_OUTER_RADIUS + 20.0)
        if (hit.base == 25) return Point(0.0, if (hit.multiplier == Multiplier.DOUBLE) 0.0 else (INNER_BULL_RADIUS + OUTER_BULL_RADIUS) / 2)
        val index = SEGMENT_ORDER.indexOf(hit.base)
        val r = when (hit.multiplier) {
            Multiplier.SINGLE -> (OUTER_BULL_RADIUS + TREBLE_INNER_RADIUS) / 2
            Multiplier.TRIPLE -> (TREBLE_INNER_RADIUS + TREBLE_OUTER_RADIUS) / 2
            Multiplier.DOUBLE -> (DOUBLE_INNER_RADIUS + DOUBLE_OUTER_RADIUS) / 2
        }
        val a = toRadians(index * 18.0)
        return Point(r * sin(a), r * cos(a))
    }

    /**
     * The four calibration targets: where the outer edge of the double ring meets the wires
     * 20|1, 6|10, 3|19 and 11|14 (90 degrees apart).
     */
    val CALIBRATION_LABELS = listOf("20 | 1", "6 | 10", "3 | 19", "11 | 14")
    val CALIBRATION_POINTS: List<Point> = listOf(0, 5, 10, 15).map { i ->
        val a = toRadians(wireAngle(i))
        Point(DOUBLE_OUTER_RADIUS * sin(a), DOUBLE_OUTER_RADIUS * cos(a))
    }

    /**
     * Calibration points the neural network is trained to find (the DeepDarts convention): the outer edge of the
     * double ring at the 5|20, 17|3, 8|11 and 13|6 wires, in the order cal_1..cal_4.
     */
    val MODEL_CALIBRATION_POINTS: List<Point> = listOf(19, 9, 14, 4).map { i ->
        val a = toRadians(wireAngle(i))
        Point(DOUBLE_OUTER_RADIUS * sin(a), DOUBLE_OUTER_RADIUS * cos(a))
    }

    /** Unit of the board outline used for drawing: 2*PI sampled points at the double outer radius. */
    fun outline(radius: Double = DOUBLE_OUTER_RADIUS, steps: Int = 72): List<Point> =
        (0 until steps).map { val a = 2 * PI * it / steps; Point(radius * sin(a), radius * cos(a)) }
}