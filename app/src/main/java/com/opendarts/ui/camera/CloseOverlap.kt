package com.opendarts.ui.camera

import com.opendarts.geometry.BoardGeometry
import com.opendarts.geometry.Point
import com.opendarts.vision.TrackerEvent
import com.opendarts.vision.ml.TemporalArrival
import com.opendarts.vision.ml.TwoPassDetector
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Two tips inside the ordinary match radius. While the front is still firmly
 * visible, keep the pixels of a second shaft. Only a later Personal reading
 * can supply the score, after the front has gone and the new pixels remain.
 */
internal class CloseOverlap private constructor(
    private val front: Point,
    private val shaft: Point,
    private val time: Long,
    private val pose: List<Point>,
    private val added: IntArray,
    private val original: IntArray,
) {
    private var following: Point? = null
    private var vote: TemporalArrival? = null
    val pending get() = vote != null
    fun interrupt() { vote = null }

    fun valid(now: Long, corners: List<Point>, known: List<Point>) =
        now - time in 0..12000 && front in known && (following == null || following in known) &&
            pose.indices.all { distance(pose[it], corners[it]) <= 5 }

    // One unrelated score may intervene before the player pulls the front dart.
    fun follow(point: Point, now: Long): Boolean {
        interrupt()
        if (following != null || now - time < 350 || distance(point, front) < 25 ||
            distance(point, shaft) < 20) return false
        following = point
        return true
    }

    fun earlier() = following?.let { TrackerEvent.EarlierImpact(front, it, time) }

    fun reveal(tip: Point?, now: Long, image: ByteArray): TemporalArrival? {
        val first = vote
        vote = null
        if (tip == null || now - time !in 350..12000 || distance(tip, front) !in 3.5..8.0 ||
            distance(tip, shaft) > 3 || hypot(tip.x, tip.y) > 170 ||
            BoardGeometry.wireMarginMm(tip) < 1 ||
            BoardGeometry.hitInPicture(tip) != BoardGeometry.hitInPicture(shaft)) return null

        // Packed samples store an index and the original luma in the low byte.
        val retained = added.count { abs(luma(image, it ushr 8) - (it and 255)) < 36 }
        if (retained < 8 || retained * 2 < added.size) return null
        if (original.count { outside(it and 255, image, it ushr 8, 40) } < 16) return null
        if (first != null && now - first.firstSeen in 100..1100 &&
            distance(first.board, tip) <= 1.5) return first.copy(board = tip)
        vote = TemporalArrival(tip, now, revealedBehind = front)
        return null
    }

    companion object {
        private fun distance(a: Point, b: Point) = hypot(a.x-b.x, a.y-b.y)
        private fun luma(image: ByteArray, i: Int) = image[i].toInt() and 255

        // Ignore one-pixel registration differences at a wire or barrel edge.
        private fun outside(v: Int, image: ByteArray, i: Int, tolerance: Int): Boolean {
            val lighter = v > luma(image, i)
            for (row in -1..1) for (col in -1..1) {
                val d = v - luma(image, i + row*640 + col)
                if (if (lighter) d <= tolerance else d >= -tolerance) return false
            }
            return true
        }

        fun observe(front: Point, hit: ShaftContact.Estimate, now: Long, corners: List<Point>,
                    before: ByteArray, current: ByteArray): CloseOverlap? {
            val p = hit.board
            if (hit.tip + hit.shaft < 6 || hit.shaft < 1.5 || distance(front, p) !in 3.0..11.0 ||
                hypot(front.x, front.y) > 170 || hypot(p.x, p.y) > 170) return null
            val scale = 640 * TwoPassDetector.FLAT_SCALE
            val x = (320 + front.x * scale).roundToInt()
            val y = (320 - front.y * scale).roundToInt()
            val added = IntArray(512)
            val original = IntArray(29*29)
            var n = 0
            var kept = 0
            for (dy in -32..32) for (dx in -32..32) {
                val r2 = dx*dx + dy*dy
                if (r2 > 32*32) continue
                val i = (y + dy)*640 + x + dx
                val v = luma(current, i)
                val difference = abs(v - luma(before, i))
                if (r2 <= 14*14 && difference < 24) original[kept++] = (i shl 8) or v
                if (difference <= 32 || !outside(v, before, i, 32)) continue
                if (n == added.size) return null
                added[n++] = (i shl 8) or v
            }
            if (n < 8 || kept < 450) return null
            return CloseOverlap(front, p, now, corners.toList(), added.copyOf(n), original.copyOf(kept))
        }
    }
}
