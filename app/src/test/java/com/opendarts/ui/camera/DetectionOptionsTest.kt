package com.opendarts.ui.camera

import android.content.pm.ApplicationInfo
import com.opendarts.ui.camera.DetectionOptions.DetectorMode
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DetectionOptionsTest {
    @Test
    fun rgbExportIsLimitedToOptInModesAndCannotReplaceTheRollback() {
        val app = RuntimeEnvironment.getApplication()
        val flags = app.applicationInfo.flags
        try {
            app.applicationInfo.flags = flags or ApplicationInfo.FLAG_DEBUGGABLE
            val assets = app.assets.list("").orEmpty()
            val rgb = when {
                TfliteDartNet.CANDIDATE !in assets -> TfliteDartNet.CANDIDATE
                "personal_rgb_v2.tflite" in assets -> "personal_rgb_v2.tflite"
                "personal_rgb.tflite" in assets -> "personal_rgb.tflite"
                else -> TfliteDartNet.CANDIDATE
            }
            assertEquals("Personal RGB v2", TfliteDartNet.label("personal_rgb_v2.tflite"))
            for (mode in DetectorMode.entries) {
                val trial = mode in listOf(DetectorMode.AUTO5,
                    DetectorMode.PERSONAL, DetectorMode.COMPARE)
                assertEquals(if (trial) rgb else TfliteDartNet.CANDIDATE,
                    DetectionOptions.personalAsset(app, mode))
            }
            app.applicationInfo.flags = flags and ApplicationInfo.FLAG_DEBUGGABLE.inv()
            assertEquals(TfliteDartNet.CANDIDATE, DetectionOptions.personalAsset(app, DetectorMode.AUTO5))
        } finally {
            app.applicationInfo.flags = flags
        }
    }

    @Test
    fun personalAndComparisonAreOptInAndRequireADebugAsset() {
        val app = RuntimeEnvironment.getApplication()
        assertEquals(DetectorMode.STANDARD, DetectionOptions.detectorMode(app))
        val flags = app.applicationInfo.flags
        try {
            app.applicationInfo.flags = flags or ApplicationInfo.FLAG_DEBUGGABLE
            val packaged = TfliteDartNet.CANDIDATE in app.assets.list("").orEmpty()
            for (mode in DetectorMode.entries) {
                DetectionOptions.setDetectorMode(app, mode)
                val needsBoard = mode == DetectorMode.AUTO5 || mode == DetectorMode.AUTO
                val supported = packaged && (!needsBoard || TfliteBoardNet.present(app))
                assertEquals(if (supported) mode else DetectorMode.STANDARD, DetectionOptions.detectorMode(app))
            }
            app.applicationInfo.flags = flags and ApplicationInfo.FLAG_DEBUGGABLE.inv()
            assertEquals(DetectorMode.STANDARD, DetectionOptions.detectorMode(app))
        } finally {
            app.applicationInfo.flags = flags
            DetectionOptions.setDetectorMode(app, DetectorMode.STANDARD)
        }
    }

    @Test
    fun retiredTrialsRouteToAuto5ButKeepTheirStoredKeysForOlderBuilds() {
        for (old in listOf("AUTO3", "AUTO4", "AUTO6", "AUTO7")) {
            assertEquals(DetectorMode.AUTO5, DetectionOptions.resolveMode(old, false, true, true))
            assertEquals(DetectorMode.STANDARD, DetectionOptions.resolveMode(old, false, true, false))
            assertEquals(DetectorMode.STANDARD, DetectionOptions.resolveMode(old, false, false, true))
        }
        assertEquals(DetectorMode.AUTO, DetectionOptions.resolveMode("AUTO", false, true, true))
        assertEquals(DetectorMode.COMPARE, DetectionOptions.resolveMode(null, true, true, true))
        assertEquals(DetectorMode.STANDARD, DetectionOptions.resolveMode("invalid", true, true, true))
        assertEquals(DetectorMode.STANDARD, DetectionOptions.resolveMode("AUTO5", false, true, false))
        assertEquals(DetectorMode.STANDARD, DetectionOptions.resolveMode("AUTO", false, true, false))
    }

    @Test
    fun recommendedSettingsAreExplicitAndDoNotChangeCaptureOrProcessorChoices() {
        val app = RuntimeEnvironment.getApplication()
        val flags = app.applicationInfo.flags
        val prefs = app.getSharedPreferences("detection_options", 0)
        try {
            app.applicationInfo.flags = flags or ApplicationInfo.FLAG_DEBUGGABLE
            val auto = DetectionOptions.candidatePresent(app) && TfliteBoardNet.present(app)
            prefs.edit().clear().putString("detector_mode", "AUTO7").apply()
            assertEquals(auto, DetectionOptions.settings(app).recommended)
            assertEquals("AUTO7", prefs.getString("detector_mode", null))
            DetectionOptions.setDetectorMode(app, DetectorMode.AUTO)
            assertEquals(true, DetectionOptions.settings(app).zoom)
            assertEquals(true, DetectionOptions.settings(app).far)
            DetectionOptions.setDetectorMode(app, DetectorMode.AUTO5)
            assertEquals(auto, DetectionOptions.settings(app).recommended)
            DetectionOptions.setZoomPass(app, true)
            DetectionOptions.setFarPass(app, true)
            DetectionOptions.setGpu(app, false)
            DetectionOptions.setPreciseGpu(app, true)
            DetectionOptions.setAccuracyFirstTracker(app, true)
            DetectionOptions.setThreads(app, 2)
            assertEquals(false, DetectionOptions.settings(app).recommended)
            val photos = TrainingCollector.isOn(app)
            val clips = SequenceRecorder.enabled(app)
            DetectionOptions.useRecommended(app)
            assertEquals(auto, DetectionOptions.settings(app).recommended)
            assertEquals(2, DetectionOptions.threads(app))
            assertEquals(photos, TrainingCollector.isOn(app))
            assertEquals(clips, SequenceRecorder.enabled(app))
            app.applicationInfo.flags = flags and ApplicationInfo.FLAG_DEBUGGABLE.inv()
            prefs.edit().clear().apply()
            DetectionOptions.useRecommended(app)
            assertEquals(DetectorMode.STANDARD, DetectionOptions.settings(app).mode)
            assertEquals(true, prefs.all.isEmpty())
        } finally {
            app.applicationInfo.flags = flags
            prefs.edit().clear().apply()
        }
    }
}
