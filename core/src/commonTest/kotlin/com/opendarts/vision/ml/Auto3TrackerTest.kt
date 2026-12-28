package com.opendarts.vision.ml

import com.opendarts.geometry.BoardGeometry
import com.opendarts.geometry.Homography
import com.opendarts.geometry.Point
import com.opendarts.vision.TrackerEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Auto3TrackerTest {
    private val blank = ColorFrame(640, 480, ByteArray(640 * 480 * 3))
    private val corners = listOf(Point(268.0, 66.0), Point(384.0, 421.0), Point(112.0, 296.0), Point(525.0, 190.0))
    private val fit = Homography.fromFourPoints(BoardGeometry.MODEL_CALIBRATION_POINTS, corners)
    private val fourteen = Point(-34.3, 15.0)

    @Test
    fun isolatedImpactNeedsFreshConsistentEvidence() {
        val history = ImpactHistory()
        fun see(time: Long, changed: Boolean = false, x: Double = -34.3) =
            history.observe(Point(x, 15.0), .58f, time, changed) != null
        for (t in 1L..4L) assertFalse(see(t * 400))
        assertFalse(see(2000, true))
        assertFalse(see(2050))
        assertFalse(see(2200, x = -37.5))
        assertFalse(see(3200))
        assertTrue(see(4500))
        history.forget(fourteen)
        assertFalse(see(4800))
        assertFalse(see(5000, true))
        assertFalse(see(6600))
        assertFalse(see(8100))
    }

    private class Input(var marks: List<Pair<Point, Float>> = emptyList(), var fresh: Boolean = true) {
        var landed = emptyList<TrackerEvent.DartLanded>()
    }

    private fun run(auto3: Boolean, play: (Input, (Long) -> Int) -> Unit) {
        val input = Input()
        val tracker = MlDartTracker({ frame, _ ->
            FrameDetections(corners, input.marks.map { fit.apply(it.first) }, input.marks.map { it.second },
                fresh = input.fresh, aligned = frame)
        }, MlTrackerConfig.EXPERIMENTAL.copy(auto3 = auto3))
        repeat(3) { tracker.process(blank, it * 400L) }
        val changed = blank.rgb.copyOf()
        play(input) { ms ->
            for ((p, _) in input.marks) {
                val xy = fit.apply(p)
                for (y in xy.y.toInt()-12..xy.y.toInt()+12) {
                    val offset = (640*y + xy.x.toInt() - 12) * 3
                    changed.fill(110, offset, offset + 72)
                }
            }
            input.landed = tracker.process(ColorFrame(640, 480, changed.copyOf()), ms)
                .filterIsInstance<TrackerEvent.DartLanded>()
            input.landed.size
        }
    }

    @Test
    fun isolatedFlickerSurvivesTwoMissingFramesOnlyInAuto3() {
        for (enabled in listOf(false, true)) run(enabled) { input, look ->
            input.marks = listOf(fourteen to .58f)
            assertEquals(0, look(1200))
            input.marks = emptyList()
            assertEquals(0, look(1600))
            assertEquals(0, look(2000))
            input.marks = listOf(fourteen to .41f)
            assertEquals(0, look(2400))
            input.fresh = false
            assertEquals(0, look(2600))
            input.fresh = true
            input.marks = emptyList()
            assertEquals(0, look(2800))
            assertEquals(0, look(3200))
            input.marks = listOf(fourteen to .50f)
            assertEquals(if (enabled) 1 else 0, look(3600))
            assertEquals(0, look(4000))
        }
    }

    @Test
    fun intermittentFourteenPrecedesTheNewFiveAndRetainsFirstSeenTime() {
        // Phone readings at 17:31:22 and 17:31:24. Missing frames and pixels are simulated.
        run(true) { input, look ->
            input.marks = listOf(fourteen to .58f)
            assertEquals(0, look(1200))
            input.marks = emptyList()
            repeat(3) { assertEquals(0, look(1600L + it * 400)) }
            input.marks = listOf(Point(-24.6, 60.8) to .57f, Point(-34.4, 14.9) to .41f)
            assertEquals(0, look(3000))
            input.marks = listOf(Point(-24.5, 60.9) to .79f, Point(-34.4, 14.9) to .50f)
            assertEquals(2, look(3586))
            assertEquals(listOf("S14", "S5"), input.landed.map { it.hit.toString() })
            assertEquals(listOf(1200L, 3000L), input.landed.map { it.firstSeenMillis })
        }
    }

    @Test
    fun nearWireGetsAnotherLookWithoutSlowingClearSingles() {
        run(true) { input, look ->
            input.marks = listOf(Point(106.8, 53.9) to .82f)
            assertEquals(0, look(1200))
            assertEquals(1, look(1600))
            input.marks += Point(0.0, 55.0) to .86f
            assertEquals(1, look(2000))
        }
    }

    @Test
    fun oscillatingWeakNeighbourDoesNotBecomeADoubleByWaiting() {
        run(true) { input, look ->
            val first = Point(24.5, 169.8) to .84f
            input.marks = listOf(first)
            look(1200)
            assertEquals(1, look(1600))
            repeat(10) { i ->
                input.marks = listOf(first, if (i % 2 == 0) Point(33.2, 160.2) to .47f
                    else Point(28.6, 164.5) to .16f)
                assertEquals(0, look(2000L + i * 400))
            }
        }
    }

    @Test
    fun closeSimultaneousMarksCanStillBecomeTwoDarts() {
        run(true) { input, look ->
            input.marks = listOf(Point(-25.1, 52.7) to .80f, Point(-34.7, 65.4) to .73f)
            assertEquals(1, look(1200))
            assertEquals(0, look(1600))
            assertEquals(1, look(2000))
        }
    }
}
