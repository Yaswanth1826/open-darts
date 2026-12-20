package com.opendarts.vision.ml

import com.opendarts.game.model.DartHit
import com.opendarts.geometry.Point
import kotlin.math.hypot

/** One new-dart peak from a SectionNet look: tip in board millimetres and the section read there. */
data class SectionPeak(val tip: Point, val strength: Double, val read: DartHit)

/** A dart confirmed by [SectionConfirmer]: its latest tip and the section most of its looks agreed on. */
data class ConfirmedSection(val tip: Point, val read: DartHit)

/**
 * Two-look confirmation for SectionNet (port of `training/section_track.py`): one look gives phantoms on about 1 in 10 empty
 * pairs, but a phantom is rarely at the same place twice. Votes are kept per place, so a missed look does not lose a dart that
 * was already confirmed.
 */
class SectionConfirmer(private val matchMm: Double = 6.0, private val need: Int = 2, private val forget: Int = 3) {
    private class Track(var tip: Point, var hits: Int, var missed: Int, val reads: MutableList<DartHit>)

    private var tracks = mutableListOf<Track>()

    fun update(peaks: List<SectionPeak>): List<ConfirmedSection> {
        val taken = HashSet<Int>()
        for (track in tracks) {
            var best = -1
            var bestDistance = matchMm
            peaks.forEachIndexed { i, p ->
                val d = hypot(p.tip.x - track.tip.x, p.tip.y - track.tip.y)
                if (i !in taken && d <= bestDistance) { best = i; bestDistance = d }
            }
            if (best < 0) { track.missed++; continue }
            taken += best
            track.tip = peaks[best].tip
            track.hits++
            track.missed = 0
            track.reads += peaks[best].read
        }
        peaks.forEachIndexed { i, p -> if (i !in taken) tracks += Track(p.tip, 1, 0, mutableListOf(p.read)) }
        tracks = tracks.filter { it.missed < forget || it.hits >= need }.toMutableList()
        return tracks.filter { it.hits >= need }.map { ConfirmedSection(it.tip, it.reads.groupingBy { r -> r }.eachCount().maxBy { e -> e.value }.key) }
    }

    fun reset() { tracks = mutableListOf() }
}
