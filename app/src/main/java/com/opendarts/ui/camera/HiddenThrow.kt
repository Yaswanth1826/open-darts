package com.opendarts.ui.camera

import com.opendarts.geometry.BoardGeometry
import com.opendarts.geometry.Point
import com.opendarts.vision.TrackerEvent
import com.opendarts.vision.ml.TwoPassDetector
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * An unconfirmed shaft behind the first dart can establish order only. Keep
 * the changed pixels and require them to persist through both later scores.
 * The score and contact always come from independently confirmed tips.
 */
internal class HiddenThrow private constructor(
    private val front: Point,
    private val shaft: Point,
    private val time: Long,
    private val pose: List<Point>,
    private val indices: IntArray,
    private val values: ByteArray,
) {
    private var following: Point? = null

    fun valid(now: Long, corners: List<Point>) =
        now - time in 0..12000 && pose.indices.all { distance(pose[it], corners[it]) <= 5 }

    // Called only for a single confirmed dart with two visible Personal tips.
    fun confirm(now: Long, tip: Point, other: Point, image: ByteArray): TrackerEvent.EarlierImpact? {
        if (now - time !in 350..12000 || hypot(tip.x, tip.y) > 170) return null
        val later = following
        if (distance(other, later ?: front) > 4) return null
        var matches = 0
        for (i in indices.indices) {
            if (abs(luma(image, indices[i]) - (values[i].toInt() and 255)) < 36) matches++
        }
        if (matches * 100 < indices.size * 55) return null
        if (later == null) {
            // The new visible score must be distinct from the hidden shaft.
            if (distance(tip, shaft) >= 55 && distance(tip, front) >= 25) following = tip
            return null
        }
        // The front dart has now been pulled. The revealed tip must lie
        // between the old contact and the earlier barrel, along its axis.
        if (distance(tip, later) < 30 || distance(tip, front) !in 18.0..65.0 ||
            distance(tip, shaft) !in 5.0..38.0 || BoardGeometry.wireMarginMm(tip) < 1 ||
            BoardGeometry.hitInPicture(tip) != BoardGeometry.hitInPicture(shaft)) return null
        val dx = shaft.x - front.x
        val dy = shaft.y - front.y
        val along = ((tip.x-front.x)*dx + (tip.y-front.y)*dy) / (dx*dx + dy*dy)
        val across = abs((tip.x-front.x)*dy - (tip.y-front.y)*dx) / hypot(dx, dy)
        if (along !in 0.25..0.92 || across > 6) return null
        return TrackerEvent.EarlierImpact(front, later, time)
    }

    val waitingForReveal get() = following != null

    companion object {
        private fun distance(a: Point, b: Point) = hypot(a.x-b.x, a.y-b.y)
        private fun luma(image: ByteArray, i: Int) = image[i].toInt() and 255

        fun observe(front: Point, estimate: ShaftContact.Estimate, now: Long, corners: List<Point>,
                    before: ByteArray, current: ByteArray): HiddenThrow? {
            val p = estimate.board
            if (estimate.tip + estimate.shaft < 10 || estimate.shaft < 2 || estimate.axisLength < 10 ||
                hypot(p.x, p.y) > 165 || hypot(front.x, front.y) > 170 ||
                distance(front, p) !in 35.0..95.0) return null
            // ShaftNet reports its axis in image coordinates, with Y down.
            // A shaft pointing across or back towards the old dart is unrelated.
            val along = (p.x - front.x) * estimate.axisX - (p.y - front.y) * estimate.axisY
            if (along < .9 * distance(front, p)) return null
            val scale = 640 * TwoPassDetector.FLAT_SCALE
            val x = (320 + p.x * scale).roundToInt()
            val y = (320 - p.y * scale).roundToInt()
            val changed = IntArray(512)
            var size = 0
            for (dy in -44..44 step 2) for (dx in -44..44 step 2) {
                if (dx*dx + dy*dy >= 45*45) continue
                val i = (y + dy)*640 + x + dx
                if (abs(luma(current,i) - luma(before,i)) <= 48) continue
                if (size == changed.size) return null // large occlusion
                changed[size++] = i
            }
            if (size < 24) return null
            return HiddenThrow(front, p, now, corners.toList(), changed.copyOf(size),
                ByteArray(size) { current[changed[it]] })
        }
    }
}
