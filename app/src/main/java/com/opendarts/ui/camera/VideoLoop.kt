package com.opendarts.ui.camera

import com.opendarts.geometry.Point
import com.opendarts.vision.GrayFrame
import com.opendarts.vision.ml.BoardFlow
import com.opendarts.vision.ml.BoardLook
import com.opendarts.vision.ml.ColorFrame
import com.opendarts.vision.ml.VideoActivity
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * CameraX owns the lightweight luminance loop. Inference owns its own single
 * thread (including the GPU delegates). Never retain a CameraX buffer or queue
 * stale RGB frames while the network is busy.
 */
internal class VideoLoop(private val fast: Boolean = false, private val cacheReference: Boolean = false, private val recorder: SequenceRecorder? = null) {
    data class Sample(
        val time: Long, val grey: GrayFrame, val pose: BoardFlow.Pose?,
        val onset: Long?, val sequence: Long, val trackMs: Long,
        val tickGapMs: Long? = null, val lostAlignment: Boolean = false,
    ) {
        val interrupted get() = tickGapMs != null || lostAlignment
    }
    private class Anchor(val sample: Sample, val measured: BoardLook)
    private val worker = Executors.newSingleThreadExecutor()
    private val busy = AtomicBoolean()
    private val activity = VideoActivity()
    @Volatile private var key: Anchor? = null
    @Volatile var urgent = false
    // The worker can see a more recent, independently owned half-resolution
    // image by the time RGB inference finishes. No CameraX buffer crosses threads.
    private class Tick(val time: Long, val image: GrayFrame)
    @Volatile private var latest: Tick? = null
    private val recent = TipSequence()

    fun stableFrames(previous: Long, sample: Sample, tip: Point) =
        recent.stableFrames(previous, sample.time, tip)

    fun settled(sample: Sample, tip: Point): Boolean {
        val tick = latest ?: return false
        return tick.time - sample.time in 65..750 && stablePatch(sample.grey, tick.image, tip)
    }

    private var active: Anchor? = null
    private var flow: BoardFlow? = null
    private var lastTick = 0L
    private var lastDispatch = 0L
    private var sequence = 0L
    // Keep both causes until a frame is dispatched, including while inference is busy.
    private var tickGapMs: Long? = null
    private var lostAlignment = false

    /** Called only by the inference worker, never for a propagated pose. */
    fun measured(sample: Sample, look: BoardLook?) {
        key = if (look?.corners != null && look.state != BoardLook.State.HELD &&
            look.quality >= .60) Anchor(sample, look) else null
    }

    fun offer(camera: CameraFrame, now: Long, reset: Boolean, run: (Sample, ColorFrame) -> Unit) {
        // Take the first available frame for a pending score or player change.
        if (!reset && !(fast && urgent && !busy.get()) && now - lastTick in 0..64) return
        if (sequence > 0 && now - lastTick !in 0..500) tickGapMs = now - lastTick
        lastTick = now
        val grey = camera.halfGray()
        latest = Tick(now, grey)
        recent.append(now, grey, reset)
        val anchor = key
        if (anchor !== active) {
            active = anchor
            activity.reset()
            flow = anchor?.let { runCatching { BoardFlow(it.sample.grey, it.measured.corners!!, cacheReference) }.getOrNull() }
        }
        val following = !reset && anchor != null && now - anchor.sample.time in 1..1800
        val pose = if (following) flow?.track(grey) else null
        // A failed alignment invalidates tracking until independent re-localization.
        if (pose == null) {
            if (following && flow != null) lostAlignment = true
            flow = null
            activity.reset()
        }
        val onset = pose?.let { activity.observe(it.view, now) }
        sequence++
        val interrupted = tickGapMs != null || lostAlignment
        recorder?.observe(sequence, now, grey, pose, interrupted, onset)
        val changed = onset != null || pose == null || pose.shift > 2 || interrupted
        if (!reset && !urgent && !changed && now - lastDispatch in 0..499) return
        if (key !== anchor || !busy.compareAndSet(false, true)) return
        try {
            val sample = Sample(now, grey, pose, onset, sequence, System.currentTimeMillis() - now, tickGapMs, lostAlignment)
            val rgb = camera.color()
            lastDispatch = now
            tickGapMs = null
            lostAlignment = false
            worker.execute {
                try {
                    run(sample, rgb)
                } finally {
                    busy.set(false)
                }
            }
        } catch (_: RejectedExecutionException) {
            busy.set(false)
        } catch (e: Exception) {
            busy.set(false)
            throw e
        }
    }

    fun close(cleanup: () -> Unit) {
        worker.execute {
            recorder?.close()
            cleanup()
        }
        worker.shutdown()
    }
}

/** Short in-memory history of the same half-size frames used for motion.
 * The worker copies references under the lock and samples pixels outside it.
 * Intervening movement matters even when both RGB detections look identical. */
internal class TipSequence {
    private class Frame(val time: Long, val grey: GrayFrame)
    private val frames = ArrayDeque<Frame>()

    fun append(time: Long, grey: GrayFrame, reset: Boolean) = synchronized(frames) {
        if (reset || frames.lastOrNull()?.let { time - it.time !in 1..250 } == true) frames.clear()
        while (frames.isNotEmpty() && (frames.size >= 20 || time - frames.first().time > 1600)) frames.removeFirst()
        frames.addLast(Frame(time, grey))
    }

    fun stableFrames(start: Long, end: Long, tip: Point): Int {
        val window = synchronized(frames) { frames.filter { it.time >= start } }
        if (window.firstOrNull()?.time != start) return 0
        val index = window.indexOfFirst { it.time == end }
        if (index <= 0) return 0
        // Check frames already received during inference too, but count them
        // only in the next interval so a tick can never supply two votes.
        val reference = window[index].grey
        return if (window.all { it.grey === reference || stablePatch(reference, it.grey, tip) }) index else 0
    }
}

/** A small registration error can move a wire one pixel. Count only differences
 * outside the entire 3 by 3 neighbourhood of the later view. */
internal fun stablePatch(first: GrayFrame, later: GrayFrame, tip: Point): Boolean {
    if (first.width != later.width || first.height != later.height) return false
    val r = (minOf(first.width, first.height) / 20).coerceIn(8, 36)
    val x = (tip.x / 2).toInt()
    val y = (tip.y / 2).toInt()
    if (x !in 0 until first.width || y !in 0 until first.height) return false
    var count = 0
    var changed = 0
    for (j in maxOf(1, y-r)..minOf(first.height-2, y+r)) {
        for (i in maxOf(1, x-r)..minOf(first.width-2, x+r)) {
            count++
            val v = first[i,j]
            val difference = v - later[i,j]
            if (difference in -31..31) continue
            var moved = true
            check@ for (dy in -1..1) for (dx in -1..1) {
                val d = v - later[i+dx,j+dy]
                if (if (difference > 0) d < 32 else d > -32) {
                    moved = false
                    break@check
                }
            }
            if (moved) changed++
        }
    }
    return count > 0 && changed * 32 < count
}
