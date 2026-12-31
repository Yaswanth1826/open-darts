package com.opendarts.session

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.opendarts.game.model.DartHit
import kotlin.math.ceil

/** Local to this play session. A player correction is evidence of an issue, never proof of accuracy. */
class CameraReport {
    var detectorLabel by mutableStateOf<String?>(null)
        internal set

    private data class Slot(val original: DartHit?, val camera: Boolean, val delayMs: Long? = null)
    private class Visit {
        val slots = mutableListOf<Slot>()
        var hits = emptyList<DartHit>()
        var removed = 0
        var paired = false
        var incomplete = false
        val standard = mutableListOf<Observation>()
        val candidate = mutableListOf<Observation>()
    }

    data class Observation(val hit: DartHit, val confirmationMs: Long?)
    data class Totals(val detected: Int, val changed: Int, val added: Int, val removed: Int, val delays: List<Long>)
    data class Comparison(val visits: Int, val standard: Result, val candidate: Result)
    class Result {
        var exact = 0
            private set
        var wrong = 0
            private set
        var missing = 0
            private set
        var extra = 0
            private set
        val delays = mutableListOf<Long>()

        // A hidden dart can be recovered out of order. Match identical scores first, including repeats.
        internal fun add(expected: List<DartHit>, seen: List<Observation>) {
            val left = expected.toMutableList()
            var unmatched = 0
            for (dart in seen) {
                if (left.remove(dart.hit)) exact++ else unmatched++
                dart.confirmationMs?.let(delays::add)
            }
            val changed = minOf(unmatched, left.size)
            wrong += changed
            missing += left.size - changed
            extra += unmatched - changed
        }
    }

    private val finished = mutableListOf<Visit>()
    var comparing by mutableStateOf(false)
        private set
    private var current = Visit()
    var comparisonError by mutableStateOf<String?>(null)
        private set

    internal fun landed(hits: List<DartHit>, camera: Boolean, delayMs: Long?, insertBeforeLast: Boolean = false) {
        val index = if (insertBeforeLast) current.slots.lastIndex else current.slots.size
        val hit = if (insertBeforeLast) hits[1] else hits.last()
        current.slots.add(index, Slot(hit, camera, delayMs?.takeIf { it >= 0 }))
        // A revealed second dart may itself finish the leg or bust the visit.
        if (insertBeforeLast && current.slots.size > hits.size) current.slots.removeAt(current.slots.lastIndex)
        current.hits = hits
    }

    internal fun edit(index: Int, hit: DartHit?, hits: List<DartHit>, camera: Boolean, moved: Boolean = false) {
        val slots = current.slots
        if (index == slots.size && hit != null) slots.add(Slot(null, camera))
        else if (index in slots.indices) {
            val slot = slots[index]
            if (hit == null) {
                if (slot.camera && slot.original != null) current.removed++
                slots.removeAt(index)
            } else if (moved) slots[index] = slot.copy(original = hit)
        }
        // Replaying the edit may end the visit early. Later darts are void, not phantoms.
        while (slots.size > hits.size) slots.removeAt(slots.lastIndex)
        current.hits = hits
    }

    internal fun close(hits: List<DartHit>, camera: Boolean) {
        // Unseen throws filled by NEXT are not player-reported detection failures.
        while (current.slots.size < hits.size) current.slots.add(Slot(null, camera))
        current.hits = hits
        finished.add(current)
        current = Visit()
    }

    internal fun back(hits: List<DartHit>) {
        current = finished.removeLastOrNull() ?: Visit().apply {
            incomplete = true
            hits.forEach { slots.add(Slot(it, false)) }
        }
        current.hits = hits
    }

    internal fun restore(hits: List<DartHit>) {
        current.incomplete = hits.isNotEmpty()
        current.hits = hits
        hits.forEach { current.slots.add(Slot(it, false)) }
    }

    internal fun undo(hits: List<DartHit>, crossedTurn: Boolean) {
        if (crossedTurn) back(hits)
        while (current.slots.size > hits.size) current.slots.removeAt(current.slots.lastIndex)
        current.hits = hits
    }

    internal fun compare(standard: List<Observation>, candidate: List<Observation>) {
        comparing = true
        comparisonError = null
        if (!current.paired && current.slots.isNotEmpty()) current.incomplete = true
        current.paired = true
        current.standard.addAll(standard)
        current.candidate.addAll(candidate)
    }

    internal fun comparisonFailed(reason: String) {
        comparing = false
        current.incomplete = true
        comparisonError = reason
    }

    fun totals(): Totals {
        var detected = 0
        var changed = 0
        var added = 0
        var removed = 0
        val delays = mutableListOf<Long>()
        for (visit in finished + current) {
            removed += visit.removed
            for ((i, slot) in visit.slots.withIndex()) {
                if (!slot.camera) continue
                val hit = visit.hits.getOrNull(i) ?: continue
                if (slot.original == null) {
                    if (hit != DartHit.MISS) added++
                } else {
                    detected++
                    if (hit != slot.original) changed++
                    slot.delayMs?.let(delays::add)
                }
            }
        }
        return Totals(detected, changed, added, removed, delays)
    }

    fun comparison(gameFinished: Boolean): Comparison? {
        val standard = Result()
        val candidate = Result()
        var visits = 0
        for (visit in if (gameFinished) finished + current else finished) {
            if (!visit.paired || visit.incomplete || visit.slots.any { !it.camera }) continue
            // A blank on the scorecard may be a bounce-out or a padded miss. Compare board scores only.
            val expected = visit.hits.filter { it != DartHit.MISS }
            val a = visit.standard.filter { it.hit != DartHit.MISS }
            val b = visit.candidate.filter { it.hit != DartHit.MISS }
            if (expected.isEmpty() && a.isEmpty() && b.isEmpty()) continue
            standard.add(expected, a)
            candidate.add(expected, b)
            visits++
        }
        return if (visits > 0) Comparison(visits, standard, candidate) else null
    }
}

internal fun List<Long>.percentile(fraction: Double): Long? =
    if (isEmpty()) null else sorted()[(ceil(size * fraction).toInt() - 1).coerceIn(indices)]
