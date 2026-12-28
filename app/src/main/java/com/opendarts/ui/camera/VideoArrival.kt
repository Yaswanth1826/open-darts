package com.opendarts.ui.camera

import com.opendarts.geometry.BoardGeometry
import com.opendarts.geometry.Homography
import com.opendarts.geometry.Point
import com.opendarts.vision.ml.FrameDetections
import com.opendarts.vision.ml.RememberedDart
import com.opendarts.vision.ml.TemporalArrival
import com.opendarts.vision.ml.TwoPassDetector
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Search the whole aligned board when pixels change without a new Personal tip.
 * A new Personal mark always wins. Two independent frames must support the
 * same isolated contact against the same pre-impact image before proposing it.
 */
internal class VideoArrival(
    private val infer: (ByteArray, ByteArray) -> ShaftContact.Estimate?,
    private val log: ((String) -> Unit)?,
) {
    private val before = ByteArray(640*640)
    private val current = ByteArray(before.size)
    private var referenceTime: Long? = null
    private var referenceCorners: List<Point>? = null
    private var currentCorners: List<Point>? = null
    private var previousSide = false
    private var proposal: TemporalArrival? = null
    private var attempted: TemporalArrival? = null
    private var signature: Signature? = null
    data class Probe(val before: ByteArray, val estimate: ShaftContact.Estimate, val eligible: Boolean)
    var probe: Probe? = null
        private set
    private var disabled = false
    private val recovered = mutableListOf<Signature>()
    val pending get() = proposal != null

    /** A local changed-pixel signature can retain a known dart, never add one. */
    private class Signature(val board: Point, val indices: List<Int>, val values: ByteArray) {
        fun present(image: ByteArray): Boolean {
            var matches = 0
            indices.forEachIndexed { i, at ->
                if (abs((image[at].toInt() and 255) - (values[i].toInt() and 255)) < 32) matches++
            }
            return matches * 5 >= indices.size * 3
        }
    }

    fun reset(clearDarts: Boolean = false) {
        probe = null
        if (clearDarts) recovered.clear()
        referenceTime = null
        referenceCorners = null
        currentCorners = null
        proposal = null
        attempted = null
    }

    fun read(found: FrameDetections, known: List<RememberedDart>, mirrored: Boolean, now: Long): FrameDetections =
        read(found, known, mirrored, now, capture = false)

    fun read(found: FrameDetections, known: List<RememberedDart>, mirrored: Boolean, now: Long, capture: Boolean): FrameDetections {
        probe = null
        val aligned = found.aligned
        val corners = found.calibration
        if (disabled || aligned == null || aligned.width != 640 || aligned.height != 640 ||
            corners == null || !found.fresh) {
            reset()
            return found
        }
        if (mirrored != previousSide) reset(true)
        previousSide = mirrored
        currentCorners = corners
        attempted = null
        val rgb = aligned.rgb
        var k = 0
        for (row in 0 until 640) for (col in 0 until 640) {
            val i = (row * 640 + if (mirrored) 639-col else col) * 3
            val luma = 299*(rgb[i].toInt() and 255) + 587*(rgb[i+1].toInt() and 255) + 114*(rgb[i+2].toInt() and 255)
            current[k++] = ((luma + 500) / 1000).toByte()
        }
        val fit = Homography.fromFourPoints(BoardGeometry.MODEL_CALIBRATION_POINTS, corners)
        val inverse = fit.inverse()
        val tips = found.darts.map { inverse.apply(it) }
        recovered.removeAll { sig -> known.none { !it.ignored && distance(it.board, sig.board) <= 8 } }
        val retained = recovered.filter { it.present(current) }.map { it.board }
        val old = known.map { it.board }
        val newMark = tips.any { tip -> old.none { distance(it, tip) <= 8 } }
        val missing = known.any { dart -> !dart.ignored && (tips + retained).none { distance(dart.board, it) <= 8 } }
        val previous = referenceCorners
        val comparable = previous != null && previous.indices.all { distance(previous[it], corners[it]) <= 5 }
        val at = referenceTime
        val next = if (at != null && now-at in 65..2500 && comparable && !newMark && !missing &&
            old.size < 3 && changed()) search(now, old, capture) else null
        val first = proposal
        proposal = next
        if (first != null && next != null && now-first.firstSeen in 100..1200 &&
            distance(first.board, next.board) <= 2 &&
            BoardGeometry.hitInPicture(first.board) == BoardGeometry.hitInPicture(next.board)) {
            attempted = first
            proposal = null
        }
        if (retained.isEmpty() && attempted == null) return found
        return FrameDetections(found.corners, found.darts, found.strengths, true,
            found.heldDarts + retained.map { fit.apply(it) }, aligned, attempted)
    }

    /** Called after the normal hand, motion, removal and capacity checks. */
    fun finish(now: Long, stable: Boolean, pendingPersonal: Boolean, scored: List<Point>) {
        val corners = currentCorners
        if (!stable || corners == null) {
            reset()
            return
        }
        val contact = attempted?.board
        if (contact != null && scored.any { distance(contact, it) < 1 }) {
            signature?.let { recovered += it }
        }
        if (pendingPersonal || pending) return
        current.copyInto(before)
        referenceCorners = corners
        referenceTime = now
    }

    private fun changed(): Boolean {
        var count = 0
        // Sparse prefilter prevents running the auxiliary network on idle frames,
        // full-frame exposure changes and large occlusions.
        for (y in 40 until 600 step 4) for (x in 40 until 600 step 4) {
            val i = y * 640 + x
            if (difference(i) >= 40 && ++count > 1150) return false
        }
        return count >= 18
    }

    private fun search(now: Long, old: List<Point>, capture: Boolean): TemporalArrival? {
        val start = System.currentTimeMillis()
        val estimate = try {
            infer(before, current)
        } catch (e: Exception) {
            disabled = true
            log?.invoke("auto4 shaft disabled ${e.javaClass.simpleName}")
            return null
        }
        val elapsed = System.currentTimeMillis() - start
        if (estimate == null) {
            log?.invoke("auto4 shaft none ms=$elapsed")
            return null
        }
        val p = estimate.board
        val support = estimate.tip + estimate.shaft
        val eligible = support >= 12 && estimate.shaft >= 1.5 && estimate.axisLength >= 10 &&
            hypot(p.x, p.y) <= 170 && BoardGeometry.wireMarginMm(p) >= 2 &&
            old.none { distance(p, it) <= 20 }
        val indices = if (eligible) shaftChanges(estimate) else emptyList()
        val allow = indices.size >= 32
        if (capture && support >= 8) probe = Probe(before.copyOf(), estimate, allow)
        signature = if (allow) Signature(p, indices, ByteArray(indices.size) { current[indices[it]] }) else null
        log?.invoke("auto4 shaft ${BoardGeometry.hitInPicture(p)} board=$p support=$support barrel=${estimate.shaft} eligible=$allow ms=$elapsed")
        return if (allow) TemporalArrival(p, now) else null
    }

    /** Check the visible barrel out to 64 pixels along its predicted direction.
     * A buried contact may have no changed pixels at the entry point itself. */
    private fun shaftChanges(hit: ShaftContact.Estimate): List<Int> {
        val x = (320 + hit.board.x * 640 * TwoPassDetector.FLAT_SCALE).roundToInt()
        val y = (320 - hit.board.y * 640 * TwoPassDetector.FLAT_SCALE).roundToInt()
        val indices = mutableListOf<Int>()
        for (dy in -68..68 step 2) for (dx in -68..68 step 2) {
            val along = dx*hit.axisX + dy*hit.axisY
            if (along !in 0.0..64.0 || abs(dy*hit.axisX - dx*hit.axisY) > 10) continue
            val i = (y + dy) * 640 + x + dx
            if (difference(i) >= 40) indices.add(i)
        }
        return indices
    }

    private fun difference(i: Int) = abs((current[i].toInt() and 255) - (before[i].toInt() and 255))
    private fun distance(a: Point, b: Point) = hypot(a.x-b.x, a.y-b.y)
}
