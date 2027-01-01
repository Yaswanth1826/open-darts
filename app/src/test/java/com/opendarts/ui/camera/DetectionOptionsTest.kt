package com.opendarts.ui.camera

import android.content.pm.ApplicationInfo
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
    fun onlyActiveCameraModelsCanBePackaged() {
        val app = RuntimeEnvironment.getApplication()
        val assets = app.assets.list("").orEmpty().filter { it.endsWith(".tflite") }.toSet()
        val expected = setOf("boardnet.tflite", "personal_rgb_v2.tflite", "shaft_auto3.tflite", "shaft_auto4.tflite")
        assertEquals(emptySet<String>(), assets - expected)
        assertEquals(assets == expected, DetectionOptions.modelsPresent(app))
        assertEquals("personal_rgb_v2.tflite", TfliteDartNet.ASSET)
    }

    @Test
    fun retiredPreferencesCannotDisableVideoOrSelectAnotherDetector() {
        val app = RuntimeEnvironment.getApplication()
        val prefs = app.getSharedPreferences("detection_options", 0)
        try {
            for (name in listOf("COMPARE", "PERSONAL", "AUTO", "STANDARD", "AUTO5", "AUTO7")) {
                prefs.edit().clear().putString("detector_mode", name)
                    .putBoolean("accuracy_first_tracker", true).putBoolean("compare_models", true).apply()
                assertEquals(true, DetectionOptions.settings(app).recommended)
            }
        } finally {
            prefs.edit().clear().apply()
        }
    }

    @Test
    fun recommendedSettingsAreExplicitAndDoNotChangeCaptureOrProcessorChoices() {
        val app = RuntimeEnvironment.getApplication()
        val flags = app.applicationInfo.flags
        val prefs = app.getSharedPreferences("detection_options", 0)
        try {
            app.applicationInfo.flags = flags or ApplicationInfo.FLAG_DEBUGGABLE
            prefs.edit().clear().apply()
            DetectionOptions.setZoomPass(app, true)
            DetectionOptions.setFarPass(app, true)
            DetectionOptions.setGpu(app, false)
            DetectionOptions.setPreciseGpu(app, true)
            DetectionOptions.setThreads(app, 2)
            assertEquals(false, DetectionOptions.settings(app).recommended)
            val photos = TrainingCollector.isOn(app)
            val clips = SequenceRecorder.enabled(app)
            DetectionOptions.useRecommended(app)
            assertEquals(true, DetectionOptions.settings(app).recommended)
            assertEquals(2, DetectionOptions.threads(app))
            assertEquals(photos, TrainingCollector.isOn(app))
            assertEquals(clips, SequenceRecorder.enabled(app))
            app.applicationInfo.flags = flags and ApplicationInfo.FLAG_DEBUGGABLE.inv()
            prefs.edit().clear().apply()
            DetectionOptions.useRecommended(app)
            assertEquals(true, DetectionOptions.settings(app).recommended)
        } finally {
            app.applicationInfo.flags = flags
            prefs.edit().clear().apply()
        }
    }
}
