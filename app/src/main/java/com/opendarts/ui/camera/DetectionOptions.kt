package com.opendarts.ui.camera

import android.content.Context

/** Performance controls shared by the camera and settings screen. */
object DetectionOptions {
    private const val FILE = "detection_options"

    /** Runs the detector on the graphics chip when the phone supports it (otherwise, or if it fails, on the processor). Proven in real games: about 1.5x faster. */
    fun gpu(context: Context) = context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean("gpu", true)
    fun setGpu(context: Context, on: Boolean) = set(context, "gpu", on)
    fun setZoomPass(context: Context, on: Boolean) = set(context, "zoom", on)
    fun setFarPass(context: Context, on: Boolean) = set(context, "far", on)
    /** Processor threads for the network. The phone's fast cores are few, so fewer threads can be quicker than more. */
    fun threads(context: Context) = context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getInt("threads", 4)
    fun setThreads(context: Context, n: Int) = context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putInt("threads", n).apply()
    fun preciseGpu(context: Context) =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean("precise_gpu", false)
    fun setPreciseGpu(context: Context, on: Boolean) = set(context, "precise_gpu", on)

    fun modelsPresent(context: Context): Boolean {
        val assets = context.assets.list("").orEmpty()
        return listOf(TfliteDartNet.ASSET, TfliteBoardNet.ASSET, VideoShaftNet.FULL, VideoShaftNet.CROP)
            .all { it in assets }
    }

    data class Settings(
        val zoom: Boolean, val far: Boolean, val gpu: Boolean, val preciseGpu: Boolean, val threads: Int,
    ) {
        val recommended get() = gpu && !preciseGpu && !zoom && !far
    }

    fun settings(context: Context): Settings {
        val prefs = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        return Settings(prefs.getBoolean("zoom", false), prefs.getBoolean("far", false),
            gpu(context), preciseGpu(context), threads(context))
    }

    /** Only change detection. Keep capture consent, CPU threads, game and calibration preferences. */
    fun useRecommended(context: Context) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
            .putBoolean("gpu", true).putBoolean("precise_gpu", false)
            .putBoolean("zoom", false).putBoolean("far", false)
            .apply()
    }

    private fun set(context: Context, key: String, on: Boolean) = context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putBoolean(key, on).apply()
}
