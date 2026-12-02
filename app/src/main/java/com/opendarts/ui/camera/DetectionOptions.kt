package com.opendarts.ui.camera

import android.content.Context

/** Test-build switches for the extra detector passes, so their speed cost can be compared on the phone. Read when a camera game starts. */
object DetectionOptions {
    private const val FILE = "detection_options"

    fun zoomPass(context: Context) = flag(context, "zoom")
    fun farPass(context: Context) = flag(context, "far")
    fun setZoomPass(context: Context, on: Boolean) = set(context, "zoom", on)
    fun setFarPass(context: Context, on: Boolean) = set(context, "far", on)

    private fun flag(context: Context, key: String) = context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean(key, true)
    private fun set(context: Context, key: String, on: Boolean) = context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putBoolean(key, on).apply()
}
