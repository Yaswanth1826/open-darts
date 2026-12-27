package com.opendarts.ui.camera

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import kotlin.math.abs
import kotlin.math.max

/** Listens to the microphone for a double clap (two sharp sounds 0.2-0.9 s apart) and calls [onDoubleClap] on the main thread. Needs the RECORD_AUDIO permission. */
class ClapTrigger(private val onDoubleClap: () -> Unit) {
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var running = false
    @Volatile private var thread: Thread? = null

    fun start() {
        if (running) return
        running = true
        thread = Thread({ listen() }, "clap-trigger").apply { isDaemon = true }
        thread?.start()
    }

    fun stop() {
        running = false
        main.removeCallbacksAndMessages(null)
        thread = null
    }

    @SuppressLint("MissingPermission")
    private fun listen() {
        val rate = 16000
        val chunk = rate / 50
        val size = max(AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT), chunk * 4)
        val record = runCatching { AudioRecord(MediaRecorder.AudioSource.MIC, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, size) }.getOrNull() ?: return
        if (record.state != AudioRecord.STATE_INITIALIZED) { record.release(); return }
        val buffer = ShortArray(chunk)
        var background = 500.0
        var firstClap = 0L
        var lastPeak = 0L
        var lastFired = 0L
        try {
            record.startRecording()
            val worker = Thread.currentThread()
            while (running && thread === worker) {
                val n = record.read(buffer, 0, chunk)
                if (n < 0) break
                if (n == 0) continue
                var peak = 0
                for (i in 0 until n) peak = max(peak, abs(buffer[i].toInt()))
                val now = System.currentTimeMillis()
                val loud = peak > max(MIN_PEAK, background * RATIO)
                if (!loud) {
                    background = background * 0.98 + peak * 0.02
                    continue
                }
                // One clap spans several chunks and echoes: count it once.
                if (now - lastPeak < REFRACTORY_MS) { lastPeak = now; continue }
                lastPeak = now
                if (now - lastFired < COOLDOWN_MS) continue
                if (firstClap != 0L && now - firstClap in MIN_GAP_MS..MAX_GAP_MS) {
                    firstClap = 0L
                    lastFired = now
                    main.post { if (running && thread === worker) onDoubleClap() }
                } else {
                    firstClap = now
                }
            }
        } catch (_: IllegalStateException) {
            // The input can become unavailable between initialization and recording.
        } finally {
            runCatching { record.stop() }
            record.release()
        }
    }

    private companion object {
        const val MIN_PEAK = 9000.0
        const val RATIO = 6.0
        const val REFRACTORY_MS = 120L
        const val MIN_GAP_MS = 200L
        const val MAX_GAP_MS = 900L
        const val COOLDOWN_MS = 2000L
    }
}
