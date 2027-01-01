package com.opendarts.vision.ml

import com.opendarts.geometry.Point
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Independent evidence for a whole-board pull. A missed Personal or ShaftNet
 * detection is a reason to check the image, never proof that the visit ended.
 * Keep our own canonical luma grids because the detector reuses its RGB buffer.
 */
internal class VisitProof {
    private var empty: ByteArray? = null
    private var emptyPose: List<Point>? = null
    private var sampledPose: List<Point>? = null
    private var padding = 0
    private var previousEmpty: ByteArray? = null
    private var occupied: ByteArray? = null
    private var occupiedPose: List<Point>? = null
    private var reacquiring = false
    private var clearedSpots = emptyList<Point>()
    private var clearedAt = 0L
    private val current = ByteArray(SIDE * SIDE)
    private val blocks = IntArray(CELLS * CELLS)
    private val offsets = IntArray(511)

    val hasOccupied get() = occupied != null

    class RetainedMiss(val board: Point, val occupied: ByteArray)

    // Two missing detections alone cannot release a miss that has come back
    // into view. Require a visible change at the old tip as well.
    fun missGone(found: FrameDetections, miss: RetainedMiss): Boolean {
        val spot = miss.board
        if (!sample(found) || clipped(spot)) return false
        val x = (160 + spot.x * SIDE * TwoPassDetector.FLAT_SCALE).roundToInt()
        val y = (160 - spot.y * SIDE * TwoPassDetector.FLAT_SCALE).roundToInt()
        var gone = 0
        for (row in maxOf(1, y-8)..minOf(SIDE-2, y+8)) for (col in maxOf(1, x-8)..minOf(SIDE-2, x+8)) {
            val i = row * SIDE + col
            val old = miss.occupied[i].toInt() and 255
            if (old == 114 || current[i].toInt() == 114) continue
            if (outside(old, current, i, 48) && ++gone >= 6) return true
        }
        return false
    }

    // The references are private copies, never the detector's reusable buffer.
    // Only current is written in place. A snapshot can share these read-only
    // grids while the old analyzer finishes a look during screen recreation.
    class Snapshot(
        val empty: ByteArray?, val emptyPose: List<Point>?,
        val occupied: ByteArray?, val occupiedPose: List<Point>?,
    )

    fun snapshot() = Snapshot(empty, emptyPose, occupied, occupiedPose)

    fun restore(saved: Snapshot) {
        reset()
        empty = saved.empty
        emptyPose = saved.emptyPose
        occupied = saved.occupied
        occupiedPose = saved.occupiedPose
        reacquiring = empty != null && occupied == null
    }

    fun reset() {
        lostView()
        empty = null
        emptyPose = null
        reacquiring = false
    }

    // With no counted darts, a brief tracking loss can coincide with an edit
    // or the first throw. Keep one empty image until the new pose is known.
    fun lostView() {
        forgetClearedSpots()
        reacquiring = empty != null
        previousEmpty = null
        occupied = null
        occupiedPose = null
    }

    fun baseline(found: FrameDetections) {
        occupied = null
        if ((empty == null || reacquiring) && sample(found)) {
            empty = current.copyOf()
            emptyPose = sampledPose
            reacquiring = false
        }
    }

    fun landed(found: FrameDetections, bullOff: Boolean = false) {
        forgetClearedSpots()
        if (sample(found)) {
            // The calibrated board is still useful after a small nudge between
            // bull-off throws. The full empty-image comparison remains mandatory.
            if (reacquiring && !sameView(emptyPose) && !(bullOff && nearbyView(emptyPose))) {
                empty = null
                emptyPose = null
            }
            reacquiring = false
            occupied = current.copyOf()
            occupiedPose = sampledPose
        }
    }

    fun forgetClearedSpots() { clearedSpots = emptyList() }

    fun recentlyEmptied(p: Point, now: Long): Boolean =
        now - clearedAt in 1..5000 && clearedSpots.any { hypot(it.x - p.x, it.y - p.y) <= 5.5 }

    /** The caller has seen two independent, calm, verified returns to the board. */
    fun cleared(spots: List<Point> = emptyList(), now: Long = 0L) {
        // A late start without an empty reference cannot authorize a rapid repeat.
        clearedSpots = if (empty != null) spots else emptyList()
        clearedAt = now
        previousEmpty = empty
        emptyPose = sampledPose
        empty = current.copyOf()
        occupied = null
    }

    enum class Method { BOARD, RELOCATED, CONTACT, CROPPED_MISS }
    data class Check(
        val remaining: Int?, val removed: Int, val accepted: Boolean,
        val method: Method = Method.BOARD, val retainedMiss: RetainedMiss? = null,
    )

    fun check(found: FrameDetections, darts: List<Point>): Check = check(found, darts, allowCroppedMiss = true)

    fun check(found: FrameDetections, darts: List<Point>, allowCroppedMiss: Boolean, bullOff: Boolean = false): Check {
        val full = occupied ?: return Check(null, 0, false)
        if (!sample(found)) return Check(null, 0, false)
        val baseline = empty
        // New structure on an empty board includes hands and incoming or missed darts.
        // An edge of a retreating hand can contaminate the latest reference.
        // Another verified empty view can still explain the whole current image.
        val latest = baseline?.let { peak(current, it) }
        var remaining = latest
        val prior = previousEmpty
        if (remaining != null && remaining >= BLOCKED && prior != null) {
            remaining = minOf(remaining, peak(current, prior))
        }
        if (darts.any { clipped(it) }) {
            if (allowCroppedMiss && found.found == 4) croppedMiss(darts, baseline, full)?.let { return it }
            return Check(remaining, 0, false)
        }
        if (remaining != null && remaining >= BLOCKED) {
            if (baseline == null || padding >= 500 || darts.isEmpty() ||
                darts.any { hypot(it.x, it.y) > 170.0 }) return Check(remaining, 0, false)
            if (!relocated()) {
                // A nudge before the throw may bring a strip of printed numbers
                // into view. Only replace old warp padding in that outer strip,
                // and only with pixels already visible before the pull.
                if (emptyPose == null || sameView(emptyPose) || !sameView(occupiedPose))
                    return Check(remaining, 0, false)
                val visible = peak(current, baseline, revealedRim = full)
                if (visible >= BLOCKED || peak(full, baseline, 125) < BLOCKED)
                    return Check(visible, 0, false, Method.RELOCATED)
                val removed = peak(full, current, 125)
                // A dark shaft can reveal a bright board or vice versa.
                val unresolved = darts.filterNot { changedNear(it, extra = 1) }
                val gone = removed >= BLOCKED && (unresolved.isEmpty() ||
                    peak(current, full, 125) < 280 && unresolved.all { changedNear(it, extra = 1) })
                return Check(visible, removed, gone, Method.RELOCATED)
            }
            // Across camera sides, the old crop can end inside the number ring.
            // Compare the entire playing surface, with a second guard over the
            // doubles and adjacent surround. Never use rim motion as a pull.
            val face = peak(current, baseline, 120)
            if (face >= BLOCKED || peak(current, baseline, 130) >= 32)
                return Check(face, 0, false, Method.RELOCATED)
            // Each contact must have had visible structure in the old view and
            // lost it in the new one. Reject a shifted crop of a blank board.
            if (peak(full, baseline, 125) < BLOCKED || !darts.all { changedNear(it, extra = 1) })
                return Check(face, 0, false, Method.RELOCATED)
            val removed = peak(full, current, 125)
            return Check(face, removed, removed >= BLOCKED && darts.all { changedNear(it, extra = 1) }, Method.RELOCATED)
        }
        // Require an actual disappearance, even when the baseline was acquired late.
        val removed = peak(full, current)
        // A thin shaft against lettering can disappear inside peak's edge tolerance.
        // Check the surround too, including misses outside the usual 137-pixel radius.
        if (removed < 9 && baseline != null && latest != null && latest < 9 && darts.isNotEmpty() &&
            sameView(emptyPose) && sameView(occupiedPose) &&
            darts.all { hypot(it.x, it.y) > 170.0 && contactGone(it, full, baseline) }) {
            return Check(remaining, removed, true, Method.CONTACT)
        }
        // A resumed visit may have no empty image. Require a localized disappearance
        // near every counted contact then, and reject broad changes such as a hand.
        if (bullOff && baseline == null && darts.size == 1) {
            // When the camera started with a dart already in view, a dark tip
            // can disappear inside the wire tolerance of the whole-board check.
            // Look closer at the tip and require three independent clear views.
            val p = darts.single()
            val gone = found.found == 4 && padding < 500 && nearbyView(occupiedPose) &&
                removed in 12..255 && (changedNear(p) || thinTipGone(p, full)) && noNewObject(p, full)
            return Check(null, removed, gone, Method.CONTACT)
        }
        val gone = if (baseline != null) removed >= 9 else
            removed in 12..255 && darts.all { changedNear(it) } && peak(current, full) < 280
        return Check(remaining, removed, gone)
    }

    // A completed three-dart visit can include a miss in the surround. After
    // the camera returns to its old position, that part of the surround may
    // be off screen again. Verify both scoring darts and retain the missed
    // position separately. Never infer that the hidden dart was removed.
    private fun croppedMiss(darts: List<Point>, baseline: ByteArray?, full: ByteArray): Check? {
        if (baseline == null || darts.size != 3 || padding >= 500) return null
        val miss = darts.singleOrNull { clipped(it) } ?: return null
        if (hypot(miss.x, miss.y) < 190.0) return null
        val face = darts.filterNot { it == miss }
        if (face.size != 2 || face.any { hypot(it.x, it.y) > 170.0 } ||
            hypot(face[0].x - face[1].x, face[0].y - face[1].y) < 12.0) return null
        val now = sampledPose ?: return null
        val start = emptyPose ?: return null
        val last = occupiedPose ?: return null
        fun distance(a: Point, b: Point) = hypot(a.x - b.x, a.y - b.y)
        val diameter = (distance(start[0], start[1]) + distance(start[2], start[3])) / 2
        if (diameter <= 0 || now.indices.any {
                distance(now[it], start[it]) > diameter * .03 ||
                    distance(now[it], last[it]) < diameter * .05
            }) return null
        val x = (160 + miss.x * SIDE * TwoPassDetector.FLAT_SCALE).roundToInt()
        val y = (160 - miss.y * SIDE * TwoPassDetector.FLAT_SCALE).roundToInt()
        if (x !in 3 until SIDE-3 || y !in 3 until SIDE-3) return null
        val i = y * SIDE + x
        if (!wasPadding(current, i) || !wasPadding(baseline, i) || clipped(miss, full)) return null
        // Check the whole scoring face plus a margin outside the doubles.
        // Only old padding may be explained by the intervening wider view.
        val residual = peak(current, baseline, 130)
        if (residual >= 9 || peak(current, baseline, revealedRim = full) >= 32) return null
        if (peak(full, baseline, 125) < BLOCKED || face.any { !changedNear(it) }) return null
        val removed = peak(full, current, 125)
        if (removed < BLOCKED || face.any { !changedNear(it) }) return null
        return Check(residual, removed, true, Method.CROPPED_MISS, RetainedMiss(miss, full))
    }

    private fun nearbyView(pose: List<Point>?): Boolean {
        val now = sampledPose ?: return false
        if (pose == null) return false
        fun distance(a: Point, b: Point) = hypot(a.x - b.x, a.y - b.y)
        val diameter = (distance(pose[0], pose[1]) + distance(pose[2], pose[3])) / 2
        return diameter > 0 && pose.indices.all { distance(pose[it], now[it]) <= diameter * .03 }
    }

    private fun thinTipGone(p: Point, full: ByteArray): Boolean {
        val x = (160 + p.x * SIDE * TwoPassDetector.FLAT_SCALE).roundToInt()
        val y = (160 - p.y * SIDE * TwoPassDetector.FLAT_SCALE).roundToInt()
        if (x !in 17 until SIDE-17 || y !in 17 until SIDE-17 || clipped(p, full)) return false
        var near = 0
        var gone = 0
        for (dy in -16..16) for (dx in -16..16) {
            val i = (y + dy) * SIDE + x + dx
            if (full[i].toInt() == 114 || current[i].toInt() == 114) continue
            if (outside(full[i].toInt() and 255, current, i, 48)) {
                gone++
                if (dx * dx + dy * dy <= 64) near++
            }
        }
        return gone >= 8 && near >= 3
    }

    // Removing a dart can reveal a contrasting board. New structure away
    // from the disappearing pixels may be a hand or another dart.
    private fun noNewObject(p: Point, full: ByteArray): Boolean {
        // Bound the entire added area, including two separate small objects
        // which would each pass a local peak test.
        peak(current, full)
        if (blocks.sum() >= 280) return false
        val x = 160 + p.x * SIDE * TwoPassDetector.FLAT_SCALE
        val y = 160 - p.y * SIDE * TwoPassDetector.FLAT_SCALE
        for (i in blocks.indices) {
            if (blocks[i] < BLOCKED / 2) continue
            val dx = (i % CELLS + .5) * CELL - x
            val dy = (i / CELLS + .5) * CELL - y
            if (dx * dx + dy * dy > 80 * 80) return false
        }
        return true
    }

    private fun sameView(pose: List<Point>?): Boolean {
        val now = sampledPose ?: return false
        return pose != null && pose.indices.all { hypot(pose[it].x - now[it].x, pose[it].y - now[it].y) <= 5 }
    }

    // At half resolution, compare a ~45 mm patch. Require the same high-contrast
    // pixels in the occupied view to stand out against BOTH blank images, including
    // evidence near the tip. Allow one pixel of registration error on each side.
    private fun contactGone(p: Point, full: ByteArray, baseline: ByteArray): Boolean {
        val x = (160 + p.x * SIDE * TwoPassDetector.FLAT_SCALE).roundToInt()
        val y = (160 - p.y * SIDE * TwoPassDetector.FLAT_SCALE).roundToInt()
        if (x !in 9 until SIDE-9 || y !in 9 until SIDE-9) return false
        var near = 0
        var gone = 0
        var residual = 0
        for (dy in -16..16) for (dx in -16..16) {
            if (x + dx !in 1 until SIDE-1 || y + dy !in 1 until SIDE-1) continue
            val i = (y + dy) * SIDE + x + dx
            val before = full[i].toInt() and 255
            val after = current[i].toInt() and 255
            val empty = baseline[i].toInt() and 255
            if (before == 114 || after == 114 || empty == 114) continue
            if (outside(after, baseline, i, 40)) {
                residual++
                if (residual > 2) return false
            }
            if (abs(after - empty) <= 32 && outside(before, baseline, i, 48) && outside(before, current, i, 48)) {
                gone++
                if (dx * dx + dy * dy <= 64) near++
            }
        }
        return gone >= 6 && near >= 2
    }

    private fun outside(value: Int, image: ByteArray, i: Int, tolerance: Int): Boolean {
        val delta = value - (image[i].toInt() and 255)
        if (abs(delta) <= tolerance) return false
        for (row in -1..1) {
            val start = i + row * SIDE
            for (j in start-1..start+1) {
                val d = value - (image[j].toInt() and 255)
                if (if (delta > 0) d <= tolerance else d >= -tolerance) return false
            }
        }
        return true
    }

    private fun relocated(): Boolean {
        val old = emptyPose ?: return false
        val now = sampledPose ?: return false
        fun distance(a: Point, b: Point) = hypot(a.x - b.x, a.y - b.y)
        val diameter = (distance(old[0], old[1]) + distance(old[2], old[3])) / 2
        return diameter > 0 && old.indices.all { distance(old[it], now[it]) > diameter * 0.18 }
    }

    private fun sample(found: FrameDetections): Boolean {
        val view = found.aligned ?: return false
        if (view.width != 640 || view.height != 640) return false
        val rgb = view.rgb
        var k = 0
        var padded = 0
        for (y in 0 until SIDE) for (x in 0 until SIDE) {
            val p = (y * 1280 + if (found.reflected) 639 - 2*x else 2*x) * 3
            if (rgb[p].toInt() == 114 && rgb[p+1].toInt() == 114 && rgb[p+2].toInt() == 114 &&
                (x - 160)*(x - 160) + (y - 160)*(y - 160) < 120*120) padded++
            current[k++] = ((77 * (rgb[p].toInt() and 255) + 150 * (rgb[p+1].toInt() and 255) +
                29 * (rgb[p+2].toInt() and 255) + 128) shr 8).toByte()
        }
        padding = padded
        sampledPose = found.corners.filterNotNull().takeIf { it.size == 4 }
        return padded < 3600
    }

    // Calibration may still return a fit while the camera swings off a dart.
    // Missing camera pixels can never prove a removal.
    private fun clipped(p: Point, image: ByteArray = current): Boolean {
        val x = (160 + p.x * SIDE * TwoPassDetector.FLAT_SCALE).roundToInt()
        val y = (160 - p.y * SIDE * TwoPassDetector.FLAT_SCALE).roundToInt()
        if (x !in 2 until SIDE - 2 || y !in 2 until SIDE - 2) return true
        var missing = 0
        for (j in y-2..y+2) for (i in x-2..x+2) if (image[j*SIDE+i].toInt() == 114) missing++
        return missing >= 13
    }

    // Count local differences after brightness compensation. Allow an edge
    // (wire, ring, printed number) to move up to four flat pixels in either axis.
    private fun peak(picture: ByteArray, reference: ByteArray, radius: Int = 137, revealedRim: ByteArray? = null): Int {
        offsets.fill(0)
        var samples = 0
        for (y in 60 until 260 step 8) for (x in 60 until 260 step 8) {
            val i = y * SIDE + x
            offsets[255 + (picture[i].toInt() and 255) - (reference[i].toInt() and 255)]++
            samples++
        }
        var mid = samples / 2
        var index = 0
        while (mid >= offsets[index]) mid -= offsets[index++]
        val shift = index - 255
        blocks.fill(0)
        for (y in 23..297) {
            val dy = y - 160
            for (x in 23..297) {
                val dx = x - 160
                if (dx * dx + dy * dy >= radius * radius) continue
                val i = y * SIDE + x
                val value = picture[i].toInt() and 255
                if (value == 114) continue // warp padding
                val expected = value - shift
                val delta = expected - (reference[i].toInt() and 255)
                if (abs(delta) <= 32) continue
                var different = true
                search@ for (row in -2..2) {
                    val start = i + row * SIDE
                    for (j in start-2..start+2) {
                        val d = expected - (reference[j].toInt() and 255)
                        if (if (delta > 0) d <= 32 else d >= -32) {
                            different = false
                            break@search
                        }
                    }
                }
                if (!different) continue
                if (revealedRim != null && dx * dx + dy * dy >= 130 * 130 &&
                    wasPadding(reference, i) && !outside(value, revealedRim, i, 32)) continue
                blocks[y / CELL * CELLS + x / CELL]++
            }
        }
        var best = 0
        for (y in 1 until CELLS) for (x in 1 until CELLS) {
            val j = y * CELLS + x
            best = maxOf(best, blocks[j] + blocks[j-1] + blocks[j-CELLS] + blocks[j-CELLS-1])
        }
        return best
    }

    private fun wasPadding(image: ByteArray, i: Int): Boolean {
        for (row in -2..2) for (col in -2..2) {
            if (image[i + row * SIDE + col].toInt() != 114) return false
        }
        return true
    }

    private fun changedNear(p: Point, extra: Int = 0): Boolean {
        val x = ((160 + p.x * SIDE * TwoPassDetector.FLAT_SCALE) / CELL).roundToInt()
        val y = ((160 - p.y * SIDE * TwoPassDetector.FLAT_SCALE) / CELL).roundToInt()
        var sum = 0
        for (r in maxOf(0, y-1-extra)..minOf(CELLS-1, y+extra)) for (c in maxOf(0, x-1-extra)..minOf(CELLS-1, x+extra)) {
            sum += blocks[r * CELLS + c]
        }
        return sum >= 6
    }

    private companion object {
        const val BLOCKED = 22
        const val SIDE = 320
        const val CELL = 10
        const val CELLS = SIDE / CELL
    }
}
