package com.opendarts.ui.camera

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
