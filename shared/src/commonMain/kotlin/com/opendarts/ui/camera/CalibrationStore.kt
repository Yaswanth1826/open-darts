package com.opendarts.ui.camera

import com.opendarts.geometry.Point
import com.opendarts.platform.KeyValueStore

/** Remembers where the four calibration targets were tapped, as fractions of the frame, per orientation. */
class CalibrationStore(private val prefs: KeyValueStore) {
    private fun key(portrait: Boolean) = if (portrait) "portrait" else "landscape"

    fun load(portrait: Boolean): List<Point>? {
        val raw = prefs.getString(key(portrait)) ?: return null
        val points = raw.split(';').mapNotNull {
            val parts = it.split(',')
            if (parts.size == 2) parts[0].toDoubleOrNull()?.let { x -> parts[1].toDoubleOrNull()?.let { y -> Point(x, y) } } else null
        }
        return points.takeIf { it.size == 4 }
    }

    fun save(portrait: Boolean, points: List<Point>) {
        require(points.size == 4)
        prefs.putString(key(portrait), points.joinToString(";") { "${it.x},${it.y}" })
    }

    fun clear() = prefs.clear()

    fun hasAny() = load(true) != null || load(false) != null

    companion object {
        const val FILE = "camera_calibration"
    }
}