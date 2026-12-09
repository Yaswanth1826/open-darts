package com.opendarts.ui.camera

import android.content.Context

/** Test-build switches for the extra detector passes, so their speed cost can be compared on the phone. Read when a camera game starts. */
object DetectionOptions {
    private const val FILE = "detection_options"

    fun zoomPass(context: Context) = flag(context, "zoom")
    fun farPass(context: Context) = flag(context, "far")
    /** Runs the detector on the graphics chip. Off by default: some phones give wrong results, so it is switched on by hand and compared. */
    // Test builds try the GPU unless it was switched off; release builds stay on the CPU until it is proven in real games.
    fun gpu(context: Context) = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        .getBoolean("gpu", (context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0)
    fun setGpu(context: Context, on: Boolean) = set(context, "gpu", on)
    fun setZoomPass(context: Context, on: Boolean) = set(context, "zoom", on)
    fun setFarPass(context: Context, on: Boolean) = set(context, "far", on)
    /** Processor threads for the network. The phone's fast cores are few, so fewer threads can be quicker than more. */
    fun threads(context: Context) = context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getInt("threads", 4)
    fun setThreads(context: Context, n: Int) = context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putInt("threads", n).apply()

    private fun flag(context: Context, key: String) = context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean(key, true)
    private fun set(context: Context, key: String, on: Boolean) = context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putBoolean(key, on).apply()
}
