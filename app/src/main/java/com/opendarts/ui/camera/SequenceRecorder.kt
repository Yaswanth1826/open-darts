package com.opendarts.ui.camera

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import com.opendarts.geometry.Point
import org.json.JSONArray
import org.json.JSONObject
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** No camera buffers, compression or storage operations on the inference thread. */
internal class SequenceRecorder(
    private val mode: String,
    private val write: (String, (OutputStream) -> Unit) -> Unit,
) {
    val session = UUID.randomUUID().toString()
    private val io = ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS, ArrayBlockingQueue(1))
    @Volatile private var stopped: String? = null
    @Volatile private var saved = 0
    @Volatile private var dropped = 0
    private var accepted = 0
    private var bytes = 0L
    val status get() = "Clips $saved" + (stopped?.let { " ($it)" } ?: if (dropped > 0) " (-$dropped)" else "")
    private val windows = ImpactWindows(::enqueue)

    fun observe(id: Long, time: Long, gray: com.opendarts.vision.GrayFrame,
                pose: com.opendarts.vision.ml.BoardFlow.Pose?, interrupted: Boolean, onset: Long?) {
        if (stopped != null) return
        if (gray.pixels.size > 640 * 480) {
            stopped = "resolution"
            return
        }
        windows.frame(id, time, gray, pose, interrupted, onset)
    }

    fun result(hint: ImpactWindows.Hint) {
        if (stopped == null) windows.result(hint)
    }

    private fun enqueue(clip: ImpactWindows.Clip) {
        val size = clip.frames.sumOf { it.gray.pixels.size.toLong() }
        if (stopped != null) return
        if (accepted >= 96 || bytes + size > 512L * 1024 * 1024) {
            stopped = "limit"
            return
        }
        try {
            io.execute {
                if (stopped == "storage") return@execute
                try {
                    write("odseq-$session-${clip.at}.zip") { encode(it, clip) }
                    saved++
                } catch (e: Exception) {
                    stopped = "storage"
                    android.util.Log.w("OpenDarts", "Sequence write failed", e)
                }
            }
            accepted++
            bytes += size
        } catch (_: RejectedExecutionException) {
            dropped++
        }
    }

    fun close() {
        windows.close()
        io.shutdown()
    }

    private fun points(list: List<Point>) = JSONArray().apply {
        list.forEach { put(JSONArray().put(it.x).put(it.y)) }
    }

    private fun encode(out: OutputStream, clip: ImpactWindows.Clip) {
        val first = clip.frames.first().gray
        val frames = JSONArray()
        val manifest = JSONObject().put("schema", "open-darts-sequence-1").put("session", session)
            .put("mode", mode).put("trigger", clip.trigger).put("at", clip.at).put("end", clip.end)
            .put("width", first.width).put("height", first.height).put("frames", frames)
        ZipOutputStream(out.buffered()).use { zip ->
            zip.setLevel(1)
            for (tick in clip.frames) {
                val entry = JSONObject().put("id", tick.id).put("time", tick.time)
                    .put("changes", tick.changes).put("onset", tick.onset).put("interrupted", tick.interrupted)
                // Coordinates are in the original upright camera pixels, twice the Y plane dimensions.
                tick.pose?.let {
                    entry.put("flow", points(it.corners)).put("error", it.error).put("shift", it.shift)
                }
                clip.hints.find { it.id == tick.id }?.let { hint ->
                    entry.put("hint", JSONObject().put("board", hint.corners?.let(::points))
                        .put("reflected", hint.reflected).put("hand", hint.hand).put("moved", hint.moved)
                        .put("pending", hint.pending).put("scores", JSONArray(hint.scores)).put("removed", hint.removed))
                }
                frames.put(entry)
                zip.putNextEntry(ZipEntry("${tick.id}.y"))
                zip.write(tick.gray.pixels)
                zip.closeEntry()
            }
            zip.putNextEntry(ZipEntry("manifest.json"))
            zip.write(manifest.toString().toByteArray())
            zip.closeEntry()
        }
    }

    companion object {
        private const val KEY = "impact_sequences"
        fun enabled(context: Context) = Build.VERSION.SDK_INT >= 29 &&
            context.getSharedPreferences("training", Context.MODE_PRIVATE).getBoolean(KEY, false)

        fun setEnabled(context: Context, on: Boolean) {
            context.getSharedPreferences("training", Context.MODE_PRIVATE).edit().putBoolean(KEY, on).apply()
        }

        fun create(context: Context, mode: String): SequenceRecorder? {
            if (Build.VERSION.SDK_INT < 29 || !enabled(context)) return null
            val app = context.applicationContext
            return SequenceRecorder(mode) { name, encode -> save(app, name, encode) }
        }

        @RequiresApi(29)
        private fun save(context: Context, name: String, encode: (OutputStream) -> Unit) {
            check(checkNotNull(context.getExternalFilesDir(null)).usableSpace > 1024L * 1024 * 1024)
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, "application/zip")
                put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/OpenDarts/Sequences")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = checkNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values))
            try {
                checkNotNull(resolver.openOutputStream(uri)).use(encode)
                values.clear()
                values.put(MediaStore.Downloads.IS_PENDING, 0)
                check(resolver.update(uri, values, null, null) == 1)
            } catch (e: Exception) {
                resolver.delete(uri, null, null)
                throw e
            }
        }
    }
}
