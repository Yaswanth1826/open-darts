package com.opendarts.ui.camera

import android.content.Context

/** Test-build switches for the extra detector passes, so their speed cost can be compared on the phone. Read when a camera game starts. */
object DetectionOptions {
    private const val FILE = "detection_options"

    fun zoomPass(context: Context) = flag(context, "zoom")
    fun farPass(context: Context) = flag(context, "far")
    /** Runs the detector on the graphics chip when the phone supports it (otherwise, or if it fails, on the processor). Proven in real games: about 1.5x faster. */
    fun gpu(context: Context) = context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean("gpu", true)
    fun setGpu(context: Context, on: Boolean) = set(context, "gpu", on)
    fun setZoomPass(context: Context, on: Boolean) = set(context, "zoom", on)
    fun setFarPass(context: Context, on: Boolean) = set(context, "far", on)
    /** Processor threads for the network. The phone's fast cores are few, so fewer threads can be quicker than more. */
    fun threads(context: Context) = context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getInt("threads", 4)
    fun setThreads(context: Context, n: Int) = context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putInt("threads", n).apply()
    /** The experimental tracker (fresh-look confirmation, score-gated commit); off until live-validated. */
    fun experimentalTracker(context: Context) = context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean("experimental_tracker", false)
    fun setExperimentalTracker(context: Context, on: Boolean) = set(context, "experimental_tracker", on)

    /** The accuracy-first tracker (several fresh, settled sightings before any score); opt-in for debug games. */
    fun accuracyFirstTracker(context: Context) =
        (context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0 &&
            context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean("accuracy_first_tracker", false)
    fun setAccuracyFirstTracker(context: Context, on: Boolean) = set(context, "accuracy_first_tracker", on)

    private fun flag(context: Context, key: String) = context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean(key, true)
    private fun set(context: Context, key: String, on: Boolean) = context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putBoolean(key, on).apply()
}
