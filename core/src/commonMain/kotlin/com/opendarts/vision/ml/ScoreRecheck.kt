package com.opendarts.vision.ml

import com.opendarts.game.model.DartHit
import com.opendarts.geometry.BoardGeometry
import com.opendarts.geometry.Homography
import com.opendarts.geometry.Point
import com.opendarts.vision.TrackerEvent
import kotlin.math.hypot

/** Evidence for editing the last camera throw. This is never a new arrival. */
data class ScoreReview(
    val firstSeenMillis: Long,
    val from: Point,
    val to: Point,
    val observedAt: Long,
    val automatic: Boolean,
    val videoFrames: Int = 0,
) {
    val original get() = BoardGeometry.hitInPicture(from)
    val hit get() = BoardGeometry.hitInPicture(to)

    /** One nearby boundary only. An unrelated tip in a different part of
     * the board must never replace a score, even if it is very clear. */
    fun plausible(): Boolean {
        if (hypot(from.x - to.x, from.y - to.y) !in 0.0..7.0) return false
        val a = original
        val b = hit
        if (a == b) return false
        if (a == DartHit.MISS || b == DartHit.MISS) {
            val outside = if (a == DartHit.MISS) from else to
            val r = hypot(outside.x, outside.y)
            if (r > BoardGeometry.DOUBLE_OUTER_RADIUS + 5) return false
            val p = Point(outside.x * 166 / r, outside.y * 166 / r)
            return BoardGeometry.wireMarginMm(p) >= 3 && BoardGeometry.hitInPicture(p) == (if (a == DartHit.MISS) b else a)
        }
        if (a.base == b.base) return true
        if (a.isBull || b.isBull) return a.multiplier == b.multiplier
        val order = BoardGeometry.SEGMENT_ORDER
        val gap = kotlin.math.abs(order.indexOf(a.base) - order.indexOf(b.base))
        return a.multiplier == b.multiplier && (gap == 1 || gap == order.lastIndex)
    }
}

/** Reuse independent video looks. A break in continuity permanently disables automatic edits for this dart. */
class ScoreRecheck {
    private class Watch(val first: Long, val start: Long, val from: Point) {
        var uninterrupted = true
        var lastFrame = start
        var lastVote = start
        var since = start
        val votes = ArrayList<Point>(4)
        var frames = 0
        var strong = true
        fun restart() {
            votes.clear()
            frames = 0
            strong = true
        }
        fun interrupted() {
            uninterrupted = false
            restart()
        }
    }

    private var watch: Watch? = null
    val confirming get() = watch?.votes?.size in 1..3
    fun reset() { watch = null }

    fun observe(
        now: Long, events: List<TrackerEvent>, known: List<RememberedDart>,
        found: FrameDetections?, fit: Homography?, steady: Boolean,
        activity: Boolean, pending: Boolean, uncertainty: Double,
        // Number of consecutive stable video frames since the preceding
        // inference, excluding that inference. Zero means missing or moving.
        stableFrames: (Long, Point) -> Int,
    ): ScoreReview? {
        if (events.isNotEmpty()) {
            reset()
            val landed = events.singleOrNull() as? TrackerEvent.DartLanded ?: return null
            val first = landed.firstSeenMillis ?: return null
            if (known.lastOrNull()?.board != landed.board || landed.earlierImpact != null ||
                known.last().personal != null || known.any { it.ignored } || pending) return null
            val p = landed.board
            if (BoardGeometry.hitInPicture(p) != landed.hit ||
                BoardGeometry.wireMarginMm(p) > (if (landed.hit == DartHit.MISS) 5.0 else 3.5)) return null
            watch = Watch(first, now, p).also {
                it.uninterrupted = steady && found?.fresh == true && found.found == 4 &&
                    found.aligned != null && found.temporal == null && found.heldDarts.isEmpty() &&
                    found.darts.size == known.size
            }
            return null
        }
        val w = watch ?: return null
        val age = now - w.start
        if (age !in 1..7000 || known.lastOrNull()?.board != w.from || known.any { it.ignored } ||
            known.dropLast(1).any { distance(it.board, w.from) < 25.0 } || pending) {
            reset()
            return null
        }
        val previous = w.lastFrame
        if (now - previous !in 1..1100) w.interrupted()
        w.lastFrame = now
        if (activity || !steady || found == null || fit == null || !found.fresh || found.aligned == null ||
            found.found != 4 || found.temporal != null || found.heldDarts.isNotEmpty() ||
            found.strengths.size != found.darts.size || found.darts.size != known.size) {
            w.interrupted()
            return null
        }

        // Every old dart must have its own unambiguous reading. A new nearby
        // throw or a disappearing neighbour cannot supply the deciding vote.
        val toBoard = fit.inverse()
        val marks = found.darts.map { toBoard.apply(it) }
        val matches = known.map { d -> marks.indices.singleOrNull { distance(d.board, marks[it]) <= 8.0 } }
        if (null in matches || matches.distinct().size != known.size) {
            w.interrupted()
            return null
        }
        val i = requireNotNull(matches.last())
        val p = marks[i]
        val score = found.strengths[i]
        val margin = BoardGeometry.wireMarginMm(p)
        val proposal = ScoreReview(w.first, w.from, p, now, automatic = false)
        if (!proposal.plausible() ||
            score !in .75f..1f || !uncertainty.isFinite() || margin < maxOf(1.0, uncertainty)) {
            if (w.votes.isNotEmpty()) w.uninterrupted = false
            w.restart()
            return null
        }
        if (w.votes.any { distance(it, p) > 1.5 || BoardGeometry.hitInPicture(it) != proposal.hit }) w.interrupted()
        val frames = stableFrames(previous, found.darts[i])
        if (frames <= 0) w.uninterrupted = false
        w.frames += frames.coerceAtLeast(0)
        if (now - w.lastVote < 100) return null
        if (w.votes.isEmpty()) w.since = now
        w.lastVote = now
        if (w.votes.size == 4) w.votes.removeAt(0)
        w.votes.add(p)
        w.strong = w.strong && score >= .82f && margin >= maxOf(2.2, uncertainty * 1.5) &&
            (proposal.original == DartHit.MISS || margin >= BoardGeometry.wireMarginMm(w.from) + .5)
        if (w.votes.size < 3 || now - w.since < 500) return null
        val point = Point(w.votes.map { it.x }.average(), w.votes.map { it.y }.average())
        val automatic = w.uninterrupted && w.strong && w.votes.size == 4 && w.frames >= 6 &&
            age <= 3500 && now - w.since >= 800 && distance(w.from, point) <= 6.0
        return proposal.copy(to = point, automatic = automatic, videoFrames = w.frames)
            .takeIf { it.plausible() && it.hit == proposal.hit }
    }

    private fun distance(a: Point, b: Point) = hypot(a.x - b.x, a.y - b.y)
}
