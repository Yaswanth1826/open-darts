package com.opendarts.ui.camera

import android.content.Context

/** Test-build switches for the extra detector passes, so their speed cost can be compared on the phone. Read when a camera game starts. */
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
        AUTO5("Auto 5", "Recommended for play. Follows the board on video and checks for dart removal before switching players."),
        AUTO("Auto 2", "Fallback with the original Personal model. Adjusts to either camera side."),
        STANDARD("Standard", "Uses the original general detector."),
        PERSONAL("Personal", "Tests the Personal detector without Auto tracking."),
        COMPARE("Compare", "Standard scores while Personal runs alongside it. This slows scoring. See Camera report after a visit."),
    }

    /** Saved enum names are also used by earlier APKs. Resolve retired trials without rewriting their preferences. */
    internal fun resolveMode(saved: String?, legacyCompare: Boolean, personal: Boolean, board: Boolean): DetectorMode {
        if (!personal) return DetectorMode.STANDARD
        val mode = when (saved) {
            "AUTO3", "AUTO4", "AUTO6", "AUTO7" -> DetectorMode.AUTO5
            else -> DetectorMode.entries.firstOrNull { it.name == saved }
                ?: if (saved == null && legacyCompare) DetectorMode.COMPARE else DetectorMode.STANDARD
        }
        if (!board && (mode == DetectorMode.AUTO5 || mode == DetectorMode.AUTO)) return DetectorMode.STANDARD
        return mode
    }

    fun personalAsset(context: Context, mode: DetectorMode): String {
        val rgb = mode == DetectorMode.PERSONAL || mode == DetectorMode.COMPARE || mode == DetectorMode.AUTO5
        if (!rgb || !candidatePresent(context)) return TfliteDartNet.CANDIDATE
        val assets = context.assets.list("").orEmpty()
        return when {
            TfliteDartNet.RGB_CANDIDATE in assets -> TfliteDartNet.RGB_CANDIDATE
            TfliteDartNet.LEGACY_RGB in assets -> TfliteDartNet.LEGACY_RGB
            else -> TfliteDartNet.CANDIDATE
        }
    }

    fun detectorMode(context: Context): DetectorMode {
        val prefs = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        val personal = candidatePresent(context)
        return resolveMode(prefs.getString("detector_mode", null), prefs.getBoolean("compare_models", false),
            personal, personal && TfliteBoardNet.present(context))
    }

    fun setDetectorMode(context: Context, mode: DetectorMode) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putString("detector_mode", mode.name).apply()
    }

    data class Settings(
        val mode: DetectorMode, val zoom: Boolean, val far: Boolean, val accuracyFirst: Boolean,
        val gpu: Boolean, val preciseGpu: Boolean, val threads: Int,
    ) {
        val recommended get() = mode == DetectorMode.AUTO5 && gpu && !preciseGpu && !accuracyFirst && !zoom && !far
    }

    /** Read one set of options for both the settings summary and camera startup. */
    fun settings(context: Context): Settings {
        val mode = detectorMode(context)
        val prefs = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        val extraPasses = mode != DetectorMode.AUTO5
        return Settings(mode, prefs.getBoolean("zoom", extraPasses), prefs.getBoolean("far", extraPasses),
            accuracyFirstTracker(context), gpu(context), preciseGpu(context), threads(context))
    }

    /** Only change detection. Keep capture consent, CPU threads, game and calibration preferences. */
    fun useRecommended(context: Context) {
        if (!candidatePresent(context) || !TfliteBoardNet.present(context)) return
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
            .putString("detector_mode", DetectorMode.AUTO5.name)
            .putBoolean("gpu", true).putBoolean("precise_gpu", false)
            .putBoolean("accuracy_first_tracker", false)
            .putBoolean("zoom", false).putBoolean("far", false)
            .apply()
    }

    private fun set(context: Context, key: String, on: Boolean) = context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putBoolean(key, on).apply()
}
