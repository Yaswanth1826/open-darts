package com.opendarts.ui.camera

import com.opendarts.geometry.Point
import com.opendarts.vision.GrayFrame
import com.opendarts.vision.ml.BoardFlow
import kotlin.math.abs

/**
 * Observe the camera ticks, including ticks skipped by inference. GrayFrame owns
 * its pixels. The loop never modifies them after publication. Only the short
 * history, one open window and the bounded writer may retain those arrays.
 */
internal class ImpactWindows(private val emit: (Clip) -> Unit) {
    data class Tick(
        val id: Long, val time: Long, val gray: GrayFrame, val pose: BoardFlow.Pose?,
        val interrupted: Boolean, val onset: Long?, val changes: Int,
    )
    data class Hint(
        val id: Long, val corners: List<Point>?, val reflected: Boolean?, val hand: Boolean,
        val moved: Boolean, val pending: Boolean, val scores: List<String>, val removed: Boolean,
    )
    data class Clip(
        val trigger: String, val at: Long, val frames: List<Tick>, val hints: List<Hint>, val end: String,
    )
    private val history = ArrayDeque<Tick>()
    private val hints = mutableMapOf<Long, Hint>()
    private var window: MutableList<Tick>? = null
    private var trigger = ""
    private var start = 0L
    private var until = 0L
    private var lastBroadChange: Long? = null
    private var closed = false
    private var lastMotion = false

    @Synchronized
    fun frame(id: Long, time: Long, gray: GrayFrame, pose: BoardFlow.Pose?, interrupted: Boolean, onset: Long?) {
        if (closed) return
        val prev = history.lastOrNull()
        if (prev != null && (time - prev.time !in 0..500 ||
                gray.width != prev.gray.width || gray.height != prev.gray.height)) {
            finish("gap")
            history.clear()
            hints.clear()
            lastMotion = false
        }
        // Bound memory even for unusual CameraX resolutions or urgent scoring bursts.
        if (gray.pixels.size > 640 * 480 || time == history.lastOrNull()?.time) return
        val prior = history.lastOrNull()
        val changes = if (prior == null) 0 else changeCount(prior.gray, gray)
        val tick = Tick(id, time, gray, pose, interrupted, onset, changes)
        history.addLast(tick)
        while (history.size > 16 || time - history.first().time > 650) {
            val old = history.removeFirst()
            if (window == null) hints.remove(old.id)
        }
        window?.add(tick)
        // Board motion works with a pose. Sparse raw change also works during
        // reacquisition or when a new keyframe reset VideoActivity.
        val moving = changes >= 12
        val boardChanged = onset != null && onset != prior?.onset
        val rawChanged = moving && !lastMotion
        // Rapid shaking can otherwise consume most of the session budget.
        // Limit broad changes alone. Board activity and scorer cues still win.
        val broad = changes > 200 || (interrupted && prior?.interrupted == false)
        val allowBroad = lastBroadChange?.let { time - it !in 0..2999 } ?: true
        if (window == null) {
            when {
                boardChanged -> open("board", time)
                interrupted && prior?.interrupted == false && allowBroad -> open("tracking", time)
                rawChanged && (!broad || allowBroad) -> open("motion", time)
            }
            if (window != null && broad) lastBroadChange = time
        } else if (boardChanged || (rawChanged && !broad)) {
            // Keep the landing after a camera bump, even at the end of the burst.
            extend(time)
        }
        lastMotion = moving
        window?.let { if (time >= until || it.size >= 36) finish("complete") }
    }

    @Synchronized
    fun result(hint: Hint) {
        if (closed) return
        val tick = history.find { it.id == hint.id }
        if (tick == null && window?.any { it.id == hint.id } != true) return
        hints[hint.id] = hint
        if (tick == null) return
        if (window != null && hint.scores.isNotEmpty()) extend(tick.time)
        if (window == null) {
            when {
                hint.scores.isNotEmpty() -> open("score", tick.time)
                hint.removed -> open("removal", tick.time)
                hint.pending -> open("candidate", tick.time)
            }
        }
    }

    private fun extend(time: Long) {
        until = maxOf(until, minOf(start + 1800, time + 600))
    }

    private fun open(reason: String, time: Long) {
        start = time
        until = time + 950
        trigger = reason
        window = history.toMutableList()
    }

    private fun finish(reason: String) {
        val frames = window ?: return
        window = null
        if (frames.size >= 2) emit(Clip(trigger, start, frames, frames.mapNotNull { hints[it.id] }, reason))
        hints.keys.retainAll(history.map { it.id }.toSet())
    }

    @Synchronized
    fun close() {
        closed = true
        finish("closed")
        history.clear()
        hints.clear()
    }

    // One sample per 4x4 patch. Subtract the global brightness drift.
    private fun changeCount(a: GrayFrame, b: GrayFrame): Int {
        var sum = 0
        var n = 0
        for (y in 0 until a.height step 8) for (x in 0 until a.width step 8) {
            sum += b[x, y] - a[x, y]
            n++
        }
        val drift = sum / maxOf(1, n)
        var changed = 0
        for (y in 0 until a.height step 4) for (x in 0 until a.width step 4) {
            if (abs(b[x, y] - a[x, y] - drift) >= 42) changed++
        }
        return changed
    }
}
