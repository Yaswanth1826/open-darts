package com.opendarts.ui.camera

import com.opendarts.platform.KeyValueStore

/** Test-build switches for the extra detector passes, so their speed cost can be compared on the phone. Read when a camera game starts. */
class DetectionOptions(private val prefs: KeyValueStore) {
    fun zoomPass() = prefs.getBoolean("zoom", true)
    fun farPass() = prefs.getBoolean("far", true)
    /** Runs the detector on the graphics chip when the phone supports it (otherwise, or if it fails, on the processor). Proven in real games: about 1.5x faster. */
    fun gpu() = prefs.getBoolean("gpu", true)
    fun setGpu(on: Boolean) = prefs.putBoolean("gpu", on)
    fun setZoomPass(on: Boolean) = prefs.putBoolean("zoom", on)
    fun setFarPass(on: Boolean) = prefs.putBoolean("far", on)
    /** Processor threads for the network. The phone's fast cores are few, so fewer threads can be quicker than more. */
    fun threads() = prefs.getInt("threads", 4)
    fun setThreads(n: Int) = prefs.putInt("threads", n)

    companion object {
        const val FILE = "detection_options"
    }
}