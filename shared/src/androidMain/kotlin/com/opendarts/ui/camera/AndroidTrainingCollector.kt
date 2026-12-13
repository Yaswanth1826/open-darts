package com.opendarts.ui.camera

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.opendarts.geometry.Point
import com.opendarts.platform.Platform
import com.opendarts.vision.ml.ColorFrame
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/** The training photos on Android: JPEGs in Pictures/OpenDarts/Training (visible in the Gallery and the Files app). `training/label_photos.py` and `training/from_captures.py` turn them into YOLO data. */
class AndroidTrainingCollector(private val context: Context, private val platform: Platform) : TrainingCollector {
    private val io = Executors.newSingleThreadExecutor()
    private val prefs = platform.store("training")

    @Volatile private var released = false
    @Volatile override var enabled = platform.trainingPhotos
        set(value) { field = value; platform.trainingPhotos = value }

    init {
        // Photos deleted in the Gallery must free their place, or the counter stays "full" and nothing is saved again.
        io.execute {
            runCatching { actualCount() }.getOrNull()?.let { prefs.putInt(COUNT, it) }
        }
    }

    override fun count(): Int = prefs.getInt(COUNT, 0)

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

    override fun save(frame: ColorFrame, corners: List<Point>, darts: List<Point>, note: String, fix: DartFix?, timing: String?, onSaved: (Int) -> Unit) {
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
                if (fix != null) json.put("fix", JSONObject().put("was", fix.was).put("now", fix.now).also { o ->
                    fix.wasPixel?.let { o.put("wasPixel", JSONArray().put(it.x).put(it.y)) }
                    fix.nowPixel?.let { o.put("nowPixel", JSONArray().put(it.x).put(it.y)) }
                })
                if (timing != null) json.put("timing", timing)
                write("$stamp.jpg", TrainingCollector.withComment(jpeg(frame), json.toString()))
                prefs.putInt(COUNT, count() + 1)
            }.isSuccess
            onSaved(if (saved) count() else -1)
        }
    }

    override fun clear(onDone: () -> Unit) {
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
            prefs.putInt(COUNT, 0)
            onDone()
        }
    }

    override fun release() {
        released = true
        io.shutdown()
    }

    private fun write(name: String, bytes: ByteArray) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, name)
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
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
        private const val COUNT = "count"
    }
}