package com.opendarts.vision.ml

import com.opendarts.game.model.DartHit
import com.opendarts.geometry.BoardGeometry
import com.opendarts.geometry.Homography
import com.opendarts.geometry.Point
import com.opendarts.vision.TrackerEvent
import kotlin.math.hypot

/** Evidence for editing the last camera throw. This is never a new arrival. */
data class MissReview(
    val firstSeenMillis: Long,
    val from: Point,
    val to: Point,
    val observedAt: Long,
    val automatic: Boolean,
) {
    val hit get() = BoardGeometry.hitInPicture(to)
}

/** Reuse independent video looks. A break in continuity permanently disables automatic edits for this dart. */
class MissRecheck {
    private class Watch(val first: Long, val start: Long, val from: Point, val double: DartHit) {
        var uninterrupted = true
        var lastFrame = start
        var lastVote = start
        var since = start
        val votes = ArrayList<Point>(4)
        var strong = true
        fun restart() {
            votes.clear()
            strong = true
        }
        fun interrupted() {
            uninterrupted = false
            restart()
        }
    }

    private var watch: Watch? = null
    fun reset() { watch = null }

    fun observe(
        now: Long, events: List<TrackerEvent>, known: List<RememberedDart>,
        found: FrameDetections?, fit: Homography?, steady: Boolean,
        activity: Boolean, pending: Boolean, uncertainty: Double,
    ): MissReview? {
        if (events.isNotEmpty()) {
            reset()
            val landed = events.singleOrNull() as? TrackerEvent.DartLanded ?: return null
            val first = landed.firstSeenMillis ?: return null
            if (landed.hit != DartHit.MISS || known.lastOrNull()?.board != landed.board) return null
            val p = landed.board
            val r = hypot(p.x, p.y)
            val rim = BoardGeometry.DOUBLE_OUTER_RADIUS
            if (r <= rim || r > rim + 5.0) return null
            val centre = Point(p.x * (rim - 4) / r, p.y * (rim - 4) / r)
            if (BoardGeometry.wireMarginMm(centre) < 3.0) return null
            watch = Watch(first, now, p, BoardGeometry.hitInPicture(centre)).also {
                it.uninterrupted = steady && !pending && found?.fresh == true && known.last().personal == null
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
        if (now - w.lastFrame !in 1..1100) w.interrupted()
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
        if (BoardGeometry.hitInPicture(p) != w.double || distance(p, w.from) > 7.0 ||
            score !in .75f..1f || !uncertainty.isFinite() || margin < maxOf(1.0, uncertainty)) {
            if (w.votes.isNotEmpty()) w.uninterrupted = false
            w.restart()
            return null
        }
        if (w.votes.any { distance(it, p) > 1.5 }) w.interrupted()
        if (now - w.lastVote < 100) return null
        if (w.votes.isEmpty()) w.since = now
        w.lastVote = now
        if (w.votes.size == 4) w.votes.removeAt(0)
        w.votes.add(p)
        w.strong = w.strong && score >= .82f && margin >= maxOf(2.2, uncertainty * 1.5)
        if (w.votes.size < 3 || now - w.since < 500) return null
        val point = Point(w.votes.map { it.x }.average(), w.votes.map { it.y }.average())
        val automatic = w.uninterrupted && w.strong && w.votes.size == 4 &&
            age <= 3500 && now - w.since >= 800 && distance(w.from, point) <= 6.0
        return MissReview(w.first, w.from, point, now, automatic)
    }

    private fun distance(a: Point, b: Point) = hypot(a.x - b.x, a.y - b.y)
}
