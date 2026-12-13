package com.opendarts.ui.camera

import com.opendarts.platform.KeyValueStore

/** The camera zoom the player chose, kept between games so the same view is used next time. */
object CameraZoom {
    const val FILE = "camera"
    private const val KEY = "zoom"

    fun load(store: KeyValueStore): Float = store.getFloat(KEY, 1f)

    fun save(store: KeyValueStore, zoom: Float) {
        store.putFloat(KEY, zoom)
    }

    /** The zoom steps offered as buttons, limited to what the camera can do. */
    fun steps(min: Float, max: Float): List<Float> =
        (listOfNotNull(if (min < 0.95f) kotlin.math.ceil(min * 10f - 0.01f) / 10f else null) + listOf(1f, 2f, 3f, 5f)).filter { it >= min - 0.01f && it <= max + 0.01f }
}