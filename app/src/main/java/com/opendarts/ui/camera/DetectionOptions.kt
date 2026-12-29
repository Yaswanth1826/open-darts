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

    fun preciseGpu(context: Context) =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean("precise_gpu", false)
    fun setPreciseGpu(context: Context, on: Boolean) = set(context, "precise_gpu", on)

    fun candidatePresent(context: Context) =
        (context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0 &&
            TfliteDartNet.CANDIDATE in context.assets.list("").orEmpty()

    enum class DetectorMode(val label: String, val description: String) {
        STANDARD("Standard", "Use the regular detector."),
        PERSONAL("Personal", "Score with the detector trained on your own darts photos."),
        AUTO("Auto 2", "Stable baseline. Personal follows camera movement and adjusts to the camera side."),
        AUTO3("Auto 3", "Test faster calibration and intermittent tip recovery. For speed, leave extra passes off. With training collection on, selected board crops are saved as PNGs for replay."),
        AUTO4("Auto 4", "Experimental video tracking with independent shaft detection. Use GPU and leave extra passes off."),
        AUTO5("Auto 5", "Video tracking with Personal and shaft scoring. Leave extra passes off for faster scoring."),
        AUTO6("Auto 6", "Search for unseen darts using local motion and both views of the shaft. Leave extra passes off."),
        AUTO7("Auto 7", "Recheck faint contacts with local motion and a second shaft view. Keep extra passes off."),
        COMPARE("Compare", "Run both on the same frames. Standard scores. Check Camera report after a visit. Running both slows the camera."),
    }

    /** Keep the archived Auto 2 through 4 model available for direct comparison. */
    fun personalAsset(context: Context, mode: DetectorMode): String {
        val trial = when (mode) {
            DetectorMode.PERSONAL, DetectorMode.COMPARE, DetectorMode.AUTO5,
            DetectorMode.AUTO6, DetectorMode.AUTO7 -> true
            else -> false
        }
        return if (trial && candidatePresent(context) &&
            TfliteDartNet.RGB_CANDIDATE in context.assets.list("").orEmpty()) TfliteDartNet.RGB_CANDIDATE
        else TfliteDartNet.CANDIDATE
    }

    fun detectorMode(context: Context): DetectorMode {
        if (!candidatePresent(context)) return DetectorMode.STANDARD
        val prefs = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        val mode = prefs.getString("detector_mode", null)
        return DetectorMode.entries.firstOrNull { it.name == mode }
            ?: if (prefs.getBoolean("compare_models", false)) DetectorMode.COMPARE else DetectorMode.STANDARD
    }

    fun setDetectorMode(context: Context, mode: DetectorMode) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putString("detector_mode", mode.name).apply()
    }

    private fun flag(context: Context, key: String) = context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean(key, true)
    private fun set(context: Context, key: String, on: Boolean) = context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putBoolean(key, on).apply()
}
