package com.opendarts.vision.ml

import com.opendarts.game.model.DartHit
import com.opendarts.game.model.Multiplier
import com.opendarts.geometry.BoardGeometry
import com.opendarts.geometry.Point
import com.opendarts.util.toDegrees
import com.opendarts.util.toRadians
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin

/**
 * What SectionNet reads and how it is combined with the geometric score (port of `training/sections.py`).
 * A section class is 0 = off the board, 1 = double bull, 2 = single bull, else 3 + 4 * sector + ring, where sector 0 is the 20
 * and counts clockwise, and ring is 0 inner single, 1 treble, 2 outer single, 3 double.
 */
object SectionRead {
    const val CLASSES = 83

    fun hitOf(cls: Int): DartHit {
        require(cls in 0 until CLASSES) { "section class $cls out of range" }
        if (cls == 0) return DartHit.MISS
        if (cls == 1) return DartHit.INNER_BULL
        if (cls == 2) return DartHit.OUTER_BULL
        val number = BoardGeometry.SEGMENT_ORDER[(cls - 3) / 4]
        val multiplier = when ((cls - 3) % 4) {
            1 -> Multiplier.TRIPLE
            3 -> Multiplier.DOUBLE
            else -> Multiplier.SINGLE
        }
        return DartHit(number, multiplier)
    }

    /** The hit for the network's two outputs: ring 0..6 (off, double bull, single bull, inner single, treble, outer single, double) and sector 0..19. */
    fun hitOf(ring: Int, sector: Int): DartHit = if (ring < 3) hitOf(ring) else hitOf(3 + sector * 4 + (ring - 3))

    /** How far (mm) the point is from the nearest wire or ring edge as seen in the picture: the room the geometric score has before a small corner error flips it. */
    fun wireDistanceMm(p: Point): Double = min(ringDistanceMm(p), sectorDistanceMm(p))

    /** Distance (mm) to the nearest ring edge (bulls, treble, double). */
    fun ringDistanceMm(p: Point): Double {
        val r = hypot(p.x, p.y)
        return EDGES.minOf { abs(r - it) }
    }

    /** Distance (mm) to the nearest wire between two numbers; infinite inside the bull, where there are none. */
    fun sectorDistanceMm(p: Point): Double {
        val r = hypot(p.x, p.y)
        if (r <= BoardGeometry.OUTER_BULL_RADIUS) return Double.POSITIVE_INFINITY
        val offset = (toDegrees(atan2(p.x, p.y)) + 360.0 + 9.0) % 18.0
        return r * sin(toRadians(min(offset, 18.0 - offset)))
    }

    /**
     * The geometric hit, except for what the tip is close to: within [marginMm] of a ring edge the read decides the ring, within [marginMm]
     * of a wire between numbers it decides the number, and a geometric Miss is always replaced by the read.
     */
    fun hybrid(geometry: DartHit, read: DartHit, tip: Point, marginMm: Double): DartHit {
        if (geometry == DartHit.MISS) return read
        val ring = ringDistanceMm(tip) < marginMm
        val sector = sectorDistanceMm(tip) < marginMm
        if (!ring && !sector) return geometry
        if (geometry.isBull || read.isBull || read == DartHit.MISS) return if (ring) read else geometry
        return DartHit(if (sector && neighbours(geometry.base, read.base)) read.base else geometry.base, if (ring) read.multiplier else geometry.multiplier)
    }

    /** A tip next to a wire can only belong to the two numbers either side of it, so a read of a number further away is a mistake. */
    private fun neighbours(a: Int, b: Int): Boolean {
        val order = BoardGeometry.SEGMENT_ORDER
        val i = order.indexOf(a)
        val j = order.indexOf(b)
        if (i < 0 || j < 0) return false
        val gap = abs(i - j)
        return min(gap, order.size - gap) <= 1
    }

    /** The margin that follows the corner uncertainty: about 1.3 times the corner error expected in mm. */
    fun marginFor(cornerErrorMm: Double, max: Double = 6.0): Double = (1.3 * cornerErrorMm).coerceIn(0.0, max)

    private val EDGES = doubleArrayOf(
        BoardGeometry.INNER_BULL_RADIUS, BoardGeometry.OUTER_BULL_RADIUS,
        BoardGeometry.SEEN_TREBLE_INNER_RADIUS, BoardGeometry.SEEN_TREBLE_OUTER_RADIUS,
        BoardGeometry.DOUBLE_INNER_RADIUS, BoardGeometry.DOUBLE_OUTER_RADIUS,
    )

}
