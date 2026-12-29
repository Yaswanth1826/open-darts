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
            val both = TfliteDartNet.CANDIDATE in assets && TfliteDartNet.RGB_CANDIDATE in assets
            for (mode in DetectorMode.entries) {
                val trial = mode in listOf(DetectorMode.AUTO5, DetectorMode.AUTO6, DetectorMode.AUTO7,
                    DetectorMode.PERSONAL, DetectorMode.COMPARE)
                assertEquals(if (both && trial) TfliteDartNet.RGB_CANDIDATE else TfliteDartNet.CANDIDATE,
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
            for (mode in listOf(DetectorMode.AUTO5, DetectorMode.AUTO4, DetectorMode.AUTO3, DetectorMode.AUTO, DetectorMode.COMPARE, DetectorMode.PERSONAL)) {
                DetectionOptions.setDetectorMode(app, mode)
                assertEquals(if (packaged) mode else DetectorMode.STANDARD, DetectionOptions.detectorMode(app))
            }
            app.applicationInfo.flags = flags and ApplicationInfo.FLAG_DEBUGGABLE.inv()
            assertEquals(DetectorMode.STANDARD, DetectionOptions.detectorMode(app))
        } finally {
            app.applicationInfo.flags = flags
            DetectionOptions.setDetectorMode(app, DetectorMode.STANDARD)
        }
    }
}
