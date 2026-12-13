package com.opendarts.ui.camera

import com.opendarts.geometry.Point
import com.opendarts.vision.ml.ColorFrame

/**
 * Collects real photos from the player's own board and phone, to retrain the network on what it really sees (a developer
 * feature). On Android they land in Pictures/OpenDarts/Training as plain JPEGs; the board's four calibration points and the
 * darts the network found travel inside each JPEG as a comment, so one file is all there is to copy.
 */
interface TrainingCollector {
    var enabled: Boolean

    /** The number of photos stored. */
    fun count(): Int

    /**
     * Saves [frame] with its labels; [onSaved] gets the number of photos now stored (or -1 on failure).
     * A [fix] is a dart the player corrected: what the camera scored and what the player said it is.
     */
    fun save(frame: ColorFrame, corners: List<Point>, darts: List<Point>, note: String, fix: DartFix? = null, timing: String? = null, onSaved: (Int) -> Unit)

    fun clear(onDone: () -> Unit)

    fun release()

    companion object {
        /** The note stored with a corrected dart: what the camera scored ([was], null if it saw nothing) and what the player says it is ([now], null if there was none). */
        fun fixNote(was: String?, now: String?) = "fix-${was ?: "missed"}-${now ?: "removed"}"

        /** Puts [text] into a JPEG comment segment right after the start-of-image marker. */
        fun withComment(jpeg: ByteArray, text: String): ByteArray {
            val body = text.encodeToByteArray()
            require(body.size <= 65533) { "comment too long" }
            val length = body.size + 2
            val out = ByteArray(jpeg.size + body.size + 4)
            jpeg.copyInto(out, 0, 0, 2)
            out[2] = 0xFF.toByte(); out[3] = 0xFE.toByte(); out[4] = (length shr 8).toByte(); out[5] = (length and 0xFF).toByte()
            body.copyInto(out, 6)
            jpeg.copyInto(out, 6 + body.size, 2, jpeg.size)
            return out
        }
    }
}

/** A dart the player corrected: [was] is what the camera scored (empty if it saw nothing), [now] what the player says it is; the pixels are where each was in the picture. */
data class DartFix(val was: String, val now: String, val wasPixel: Point? = null, val nowPixel: Point? = null)
