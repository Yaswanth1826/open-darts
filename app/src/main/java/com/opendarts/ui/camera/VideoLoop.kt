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
internal class VideoLoop {
    data class Sample(
        val time: Long, val grey: GrayFrame, val pose: BoardFlow.Pose?,
        val onset: Long?, val sequence: Long, val trackMs: Long,
    )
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
    private var lost = false

    /** Called only by the inference worker, never for a propagated pose. */
    fun measured(sample: Sample, look: BoardLook?) {
        key = if (look?.corners != null && look.state != BoardLook.State.HELD &&
            look.quality >= .60) Anchor(sample, look) else null
    }

    fun offer(camera: CameraFrame, now: Long, reset: Boolean, run: (Sample, ColorFrame) -> Unit) {
        if (!reset && now - lastTick in 0..64) return
        lastTick = now
        val grey = camera.halfGray()
        val anchor = key
        if (anchor !== active) {
            active = anchor
            activity.reset()
            flow = anchor?.let { runCatching { BoardFlow(it.sample.grey, it.measured.corners!!) }.getOrNull() }
        }
        val pose = if (!reset && anchor != null && now - anchor.sample.time in 1..1800)
            flow?.track(grey) else null
        // A failed alignment invalidates tracking until independent re-localization.
        if (pose == null) {
            flow = null
            activity.reset()
            lost = true
        }
        val onset = pose?.let { activity.observe(it.view, now) }
        sequence++
        val changed = onset != null || pose == null || pose.shift > 2 || lost
        if (!reset && !urgent && !changed && now - lastDispatch in 0..499) return
        if (!busy.compareAndSet(false, true)) return
        try {
            val sample = Sample(now, grey, pose, onset, sequence, System.currentTimeMillis() - now)
            val rgb = camera.color()
            lastDispatch = now
            lost = false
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
        worker.execute(cleanup)
        worker.shutdown()
    }
}
