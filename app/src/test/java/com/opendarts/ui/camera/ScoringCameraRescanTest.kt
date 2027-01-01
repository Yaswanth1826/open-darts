package com.opendarts.ui.camera

import android.os.Looper
import com.opendarts.geometry.BoardGeometry
import com.opendarts.geometry.Point
import com.opendarts.vision.TrackerEvent
import com.opendarts.vision.ml.ColorFrame
import com.opendarts.vision.ml.DartNet
import com.opendarts.vision.ml.Detection
import com.opendarts.vision.ml.TwoPassDetector
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ScoringCameraRescanTest {
    @Test fun correctionsAndDeletionsReachTheDebugLogWithoutPhotoCollection() {
        val messages = mutableListOf<String>()
        val camera = ScoringCamera(
            CalibrationStore(RuntimeEnvironment.getApplication()), {}, {},
            net = Board(), trackerLog = { messages.add(it) },
        )
        try {
            val at = Point(-14.3, 74.3)
            val five = BoardGeometry.hitInPicture(at)
            val twelve = BoardGeometry.hitInPicture(Point(-78.4, 137.2))
            camera.saveCorrection(five, twelve, at)
            camera.saveCorrection(five, null, at)
            val fixes = messages.filter { it.startsWith("auto5 correction at=") }
            assertEquals(listOf("S5 now=S12 x=-14.3 y=74.3", "S5 now=- x=-14.3 y=74.3"),
                fixes.map { it.substringAfter("was=") })
        } finally {
            camera.release()
        }
    }

    private class Board : DartNet {
        override val inputSize = 128
        var runs = 0
        var second = false
        override fun run(image: ColorFrame): List<Detection> {
            runs++
            val scale = TwoPassDetector.FLAT_SCALE
            val corners = BoardGeometry.MODEL_CALIBRATION_POINTS.mapIndexed { i, p ->
                Detection(i + 1, 0.96f, 0.5 + p.x * scale, 0.5 - p.y * scale)
            }
            val first = Detection(0, 0.97f, 0.5, 0.3)
            return if (second) corners + first + Detection(0, 0.95f, 0.7, 0.5) else corners + first
        }
    }

    @Test
    fun replacingCameraCannotInheritAScoreStillQueuedForDelivery() {
        val events = mutableListOf<TrackerEvent>()
        val main = shadowOf(Looper.getMainLooper())
        fun camera() = ScoringCamera(
            CalibrationStore(RuntimeEnvironment.getApplication()), events::add, {},
            net = Board(), experimentalTracker = true, zoomPass = false, farPass = false,
        )
        fun confirm(camera: ScoringCamera) {
            fun frame() = camera.onFrame(CameraFrame({ error("AI only") }, {
                ColorFrame(128, 128, ByteArray(128 * 128 * 3))
            }))
            frame()
            Thread.sleep(225)
            frame()
        }
        val old = camera()
        confirm(old)
        val memory = old.memory()
        old.release()
        main.idle()
        assertEquals(0, events.size)
        assertEquals(0, memory?.darts.orEmpty().size)
        val replacement = camera()
        try {
            replacement.resume(memory, 0)
            confirm(replacement)
            main.idle()
            assertEquals(1, events.filterIsInstance<TrackerEvent.DartLanded>().size)
            assertEquals(1, replacement.memory()!!.darts.size)
        } finally {
            replacement.release()
        }
    }

    @Test
    fun confirmedBullOffClearDropsQueuedDotsAndAcceptsTheSameTargetAgain() {
        val events = mutableListOf<TrackerEvent>()
        val main = shadowOf(Looper.getMainLooper())
        val board = Board().apply { second = true }
        val camera = ScoringCamera(
            CalibrationStore(RuntimeEnvironment.getApplication()), events::add, {},
            net = board, experimentalTracker = true, zoomPass = false, farPass = false,
        )
        camera.bullOff = true
        fun frame() {
            camera.onFrame(CameraFrame({ error("AI only") }, { ColorFrame(128, 128, ByteArray(128 * 128 * 3)) }))
        }
        try {
            frame()
            Thread.sleep(225)
            frame()
            camera.confirmBullOffClear()
            main.idle()
            assertEquals(0, events.size)
            assertEquals(0, camera.memory()?.darts.orEmpty().size)
            repeat(2) {
                Thread.sleep(225)
                frame()
                Thread.sleep(225)
                frame()
                main.idle()
                assertEquals(it + 1, events.filterIsInstance<TrackerEvent.DartLanded>().size)
                assertEquals(1, camera.memory()!!.darts.size)
                camera.confirmBullOffClear()
            }
        } finally {
            camera.release()
        }
    }

    @Test
    fun rescanRechecksUnchangedImageAndKeepsBothTrackersInTheSameVisit() {
        val primary = Board()
        val shadow = Board()
        val events = mutableListOf<TrackerEvent>()
        val comparisons = mutableListOf<ComparisonLook>()
        val camera = ScoringCamera(
            CalibrationStore(RuntimeEnvironment.getApplication()), events::add, {},
            net = primary, candidateNet = shadow, experimentalTracker = true,
            zoomPass = false, farPass = false, onComparison = { comparisons += requireNotNull(it) },
        )
        fun frame() {
            camera.onFrame(CameraFrame({ error("AI only") }, { ColorFrame(128, 128, ByteArray(128 * 128 * 3)) }))
            shadowOf(Looper.getMainLooper()).idle()
        }
        fun confirm() {
            frame()
            Thread.sleep(225) // Allow the 200 ms analyzer interval to elapse.
            frame()
        }
        try {
            confirm()
            assertEquals(1, events.size)
            val runs = primary.runs
            camera.findBoardAgain()
            confirm()
            assertEquals(runs + 2, primary.runs) // Whole board + flat, even though the image is identical.
            assertEquals(1, events.size)
            assertEquals(1, camera.memory()!!.darts.size)
            primary.second = true
            shadow.second = true
            camera.findBoardAgain()
            confirm()
            assertEquals(2, events.filterIsInstance<TrackerEvent.DartLanded>().size)
            assertEquals(2, camera.memory()!!.darts.size)
            assertEquals(2, comparisons.sumOf { it.candidate.size })
            assertEquals(primary.runs, shadow.runs)
        } finally {
            camera.release()
        }
    }
}
