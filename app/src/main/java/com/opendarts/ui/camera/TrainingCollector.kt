package com.opendarts.ui.camera

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.opendarts.geometry.Point
import com.opendarts.vision.ml.ColorFrame
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Collects real photos from the player's own board and phone, to retrain the network on what it really sees.
 * Photos land in Pictures/OpenDarts/Training (visible in the Gallery and the Files app) as plain JPEGs. The board's
 * four calibration points and the darts the network found, in pixels, travel inside each JPEG as a comment, so one
 * file is all there is to copy. `training/label_photos.py` and `training/from_captures.py` turn them into YOLO data.
 */
class TrainingCollector(private val context: Context) {
    private val io = Executors.newSingleThreadExecutor()
    private val prefs = context.getSharedPreferences("training", Context.MODE_PRIVATE)

    internal fun sequences(mode: String) = SequenceRecorder.create(context, mode)

    internal fun videoModel() = VideoShaftNet(context)

    internal val diagnostics = Auto3Diagnostics(context, io) { name, bytes ->
        write(name, bytes)
        prefs.edit().putInt(COUNT, count() + 1).apply()
    }

    @Volatile private var released = false
    @Volatile var enabled = isOn(context)
        set(value) { field = value; setOn(context, value) }

    init {
        // Photos deleted in the Gallery must free their place, or the counter stays "full" and nothing is saved again.
        io.execute {
            runCatching { actualCount() }.getOrNull()?.let { prefs.edit().putInt(COUNT, it).apply() }
        }
    }

    fun count(): Int = prefs.getInt(COUNT, 0)

    private fun actualCount(): Int {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            context.contentResolver.query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI, arrayOf(MediaStore.Images.Media._ID),
                "${MediaStore.Images.Media.RELATIVE_PATH} LIKE ?", arrayOf("${Environment.DIRECTORY_PICTURES}/$FOLDER%"), null,
            )?.use { return it.count }
            error("no cursor")
        }
        return folder().listFiles()?.size ?: 0
    }

    /**
     * Saves [frame] with its labels; [onSaved] gets the number of photos now stored (or -1 on failure).
     * A [fix] is a dart the player corrected: what the player said is stored with the photo.
     */
    fun save(frame: ColorFrame, corners: List<Point>, darts: List<Point>, note: String, fix: JSONObject? = null, timing: String? = null, sequenceSession: String? = null, sequenceFrame: Long? = null, onSaved: (Int) -> Unit) {
        if (released || corners.size != 4) return
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.US).format(Date()) + if (fix != null) "-fix" else ""
        io.execute {
            val saved = runCatching {
                val json = JSONObject()
                    .put("width", frame.width)
                    .put("height", frame.height)
                    .put("corners", points(corners))
                    .put("darts", points(darts))
                    .put("note", note)
                if (sequenceSession != null) json.put("sequenceSession", sequenceSession).put("sequenceFrame", sequenceFrame)
                if (fix != null) json.put("fix", fix)
                if (timing != null) json.put("timing", timing)
                write("$stamp.jpg", withComment(jpeg(frame), json.toString()))
                prefs.edit().putInt(COUNT, count() + 1).apply()
            }.isSuccess
            onSaved(if (saved) count() else -1)
        }
    }

    fun clear(onDone: () -> Unit) {
        io.execute {
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    context.contentResolver.delete(
                        MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                        "${MediaStore.Images.Media.RELATIVE_PATH} LIKE ?", arrayOf("${Environment.DIRECTORY_PICTURES}/$FOLDER%"),
                    )
                } else {
                    folder().listFiles()?.forEach { it.delete() }
                }
            }
            prefs.edit().putInt(COUNT, 0).apply()
            onDone()
        }
    }

    fun release() {
        if (released) return
        released = true
        diagnostics.close()
        io.shutdown()
    }

    private fun write(name: String, bytes: ByteArray) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, name)
                put(MediaStore.Images.Media.MIME_TYPE, if (name.endsWith(".png")) "image/png" else "image/jpeg")
                put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/" + FOLDER)
            }
            val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: error("no uri")
            context.contentResolver.openOutputStream(uri)?.use { it.write(bytes) } ?: error("no stream")
        } else {
            File(folder().apply { mkdirs() }, name).writeBytes(bytes)
        }
    }

    private fun folder() = File(context.getExternalFilesDir(Environment.DIRECTORY_PICTURES), FOLDER)

    private fun points(list: List<Point>) = JSONArray().apply { list.forEach { put(JSONArray().put(it.x).put(it.y)) } }

    private fun jpeg(frame: ColorFrame): ByteArray {
        val pixels = IntArray(frame.width * frame.height) {
            Color.rgb(frame.rgb[it * 3].toInt() and 0xFF, frame.rgb[it * 3 + 1].toInt() and 0xFF, frame.rgb[it * 3 + 2].toInt() and 0xFF)
        }
        val out = ByteArrayOutputStream()
        Bitmap.createBitmap(pixels, frame.width, frame.height, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.JPEG, 93, out)
        return out.toByteArray()
    }

    companion object {
        const val FOLDER = "OpenDarts/Training"
        private const val ENABLED = "enabled"
        private const val COUNT = "count"

        /** Photos of a player's room are only saved when they choose so; developer (debuggable) builds collect by default. */
        fun isOn(context: Context): Boolean {
            val debuggable = context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0
            return context.getSharedPreferences("training", Context.MODE_PRIVATE).getBoolean(ENABLED, debuggable)
        }

        fun setOn(context: Context, on: Boolean) {
            context.getSharedPreferences("training", Context.MODE_PRIVATE).edit().putBoolean(ENABLED, on).apply()
        }

        /** The note stored with a corrected dart: what the camera scored ([was], null if it saw nothing) and what the player says it is ([now], null if there was none). */
        fun fixNote(was: String?, now: String?) = "fix-${was ?: "missed"}-${now ?: "removed"}"

        /** Puts [text] into a JPEG comment segment right after the start-of-image marker. */
        fun withComment(jpeg: ByteArray, text: String): ByteArray {
            val body = text.toByteArray(Charsets.UTF_8)
            require(body.size <= 65533) { "comment too long" }
            val length = body.size + 2
            val out = ByteArrayOutputStream(jpeg.size + body.size + 4)
            out.write(jpeg, 0, 2)
            out.write(0xFF); out.write(0xFE); out.write(length shr 8); out.write(length and 0xFF)
            out.write(body)
            out.write(jpeg, 2, jpeg.size - 2)
            return out.toByteArray()
        }
    }
}