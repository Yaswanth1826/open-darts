package com.opendarts.vision.ml

import com.opendarts.geometry.BoardGeometry
import com.opendarts.geometry.Point
import kotlin.math.hypot

/** Separate contact readings after a reveal, even if the silhouette barely changed. */
internal class VisiblePair {
    private var anchor: Point? = null
    private var contact: Point? = null
    private var last = 0L
    private var count = 0

    fun reset() {
        count = 0
        anchor = null
        contact = null
    }

    /** Caller supplies only a single unambiguous pair on a fresh stable board. */
    fun observe(front: Point, tip: Point, now: Long): Boolean {
        val first = contact
        if (front != anchor || first == null || now - last !in 1..1100 ||
            hypot(first.x - tip.x, first.y - tip.y) > 1.5 ||
            BoardGeometry.hitInPicture(first) != BoardGeometry.hitInPicture(tip)) {
            anchor = front
            contact = tip
            count = 1
            last = now
        } else if (now - last >= 100) {
            last = now
            count++
        }
        return count >= 3
    }
}
