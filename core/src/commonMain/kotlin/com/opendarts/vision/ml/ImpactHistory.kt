package com.opendarts.vision.ml

import com.opendarts.geometry.Point
import kotlin.math.hypot

/** Sparse independent readings of an impact. An empty look cannot confirm anything. */
internal class ImpactHistory {
    private class Impact(val point: Point, val start: Long, var best: Float) {
        var last = start
        var count = 1
    }
    private val impacts = mutableListOf<Impact>()

    fun clear() = impacts.clear()

    fun observe(point: Point, score: Float, now: Long, changed: Boolean): Long? {
        impacts.removeAll { now - it.start !in 0..3000 }
        if (score < .35f) return null
        val match = impacts.firstOrNull { distance(it.point, point) <= 2.0 }
        if (match == null) {
            if (changed && impacts.size < 3) impacts += Impact(point, now, score)
            return null
        }
        if (now - match.last < 100) return null
        match.count++
        match.last = now
        match.best = maxOf(match.best, score)
        return match.start.takeIf { match.count >= 3 && match.best >= .50f }
    }

    fun forget(point: Point) {
        impacts.removeAll { distance(it.point, point) <= 20.0 }
    }

    private fun distance(a: Point, b: Point) = hypot(a.x - b.x, a.y - b.y)
}
