package com.opendarts.ui.camera

import com.opendarts.geometry.Point
import com.opendarts.vision.ml.TwoPassDetector
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/** Evidence for which end of a new dart is the point. All samples are in
 * unmirrored 640px board space. This check can reject a mark, never move one. */
internal class DartSilhouette(private val before: ByteArray, private val current: ByteArray) {
    private val scale = 640 * TwoPassDetector.FLAT_SCALE

    /** Check the other end only for a shaft that points away from the expected
     * flight side. Perspective alone cannot disqualify an actual hidden tip. */
    fun isFlight(hit: ShaftContact.Estimate, mirrored: Boolean,
                 estimate: (Point) -> ShaftContact.Estimate?): Boolean {
        if ((if (mirrored) -hit.axisX else hit.axisX) < .35) return false
        // Look a crop radius beyond the suspected flight so the local model
        // can see the opposite end without locking onto the same peak.
        val aim = Point(hit.board.x + 96 * hit.axisX / scale, hit.board.y - 96 * hit.axisY / scale)
        val direction = Line(hit.board, aim)
        // A compact patch cannot also contain a distant barrel. Allow for
        // the angle between a flight edge and the centre of the shaft.
        if (!direction.wideFlight(0) || direction.count(80, 80, 0, 52) < 16) return false
        val other = estimate(aim) ?: return false
        if (other.tip + other.shaft < 9 || other.shaft < 2 || other.axisLength < 10 ||
            other.axisX*hit.axisX + other.axisY*hit.axisY > -.8) return false
        val line = Line(other.board, hit.board)
        if (line.length !in 90..190 || line.ux*other.axisX + line.uy*other.axisY < .9) return false
        return line.narrowBarrel() && line.wideFlight(line.length - 56)
    }

    /** Two marks on the same shaft need new, narrow structure between them,
     * continuing past the second mark and widening into a flight beyond it. */
    fun onShaft(tip: Point, body: Point): Boolean {
        val line = Line(tip, body)
        return line.length in 60..120 && line.narrowBarrel() &&
            line.count(line.length - 10, 28, 0, 6) >= 12 && line.wideFlight(line.length + 20)
    }

    /** A later impact or removal at the rejected position releases it. */
    fun unchangedAt(p: Point): Boolean {
        val x = (320 + scale*p.x).roundToInt()
        val y = (320 - scale*p.y).roundToInt()
        var changes = 0
        for (v in y-16..y+16 step 2) for (u in x-16..x+16 step 2) {
            if (u !in 1..638 || v !in 1..638) return false
            if (changedAt(before, current, u, v) && ++changes >= 6) return false
        }
        return true
    }

    private inner class Line(start: Point, end: Point) {
        private val x = 320 + scale*start.x
        private val y = 320 - scale*start.y
        private val dx = scale*(end.x-start.x)
        private val dy = scale*(start.y-end.y)
        private val distance = hypot(dx, dy).coerceAtLeast(1.0)
        val length = distance.roundToInt()
        val ux = dx / distance
        val uy = dy / distance

        fun narrowBarrel(): Boolean {
            val core = count(10, 48, 0, 6)
            return core >= 20 && count(10, 48, 10, 24)*2 <= core
        }

        fun wideFlight(from: Int) = count(from, 64, 12, 34) >= 14

        // Two-pixel grid. Check the sides separately from the centre so a
        // hand, registration noise or a second shaft cannot stand in for one.
        fun count(from: Int, span: Int, inner: Int, outer: Int): Int {
            var n = 0
            for (along in from until from+span step 2) for (across in -outer..outer step 2) {
                if (abs(across) < inner) continue
                val u = (x + ux*along - uy*across).roundToInt()
                val v = (y + uy*along + ux*across).roundToInt()
                if (u in 1..638 && v in 1..638 && changedAt(before, current, u, v)) n++
            }
            return n
        }
    }
}

/** A one-pixel registration shift cannot supply evidence of a new contact. */
internal fun changedAt(before: ByteArray, current: ByteArray, x: Int, y: Int): Boolean {
    val i = y*640 + x
    val v = current[i].toInt() and 255
    val diff = v - (before[i].toInt() and 255)
    if (abs(diff) < 36) return false
    for (dy in -1..1) for (dx in -1..1) {
        val d = v - (before[i+dy*640+dx].toInt() and 255)
        if (if (diff > 0) d < 36 else d > -36) return false
    }
    return true
}
