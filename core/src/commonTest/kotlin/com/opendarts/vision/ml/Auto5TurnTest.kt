package com.opendarts.vision.ml

import com.opendarts.geometry.BoardGeometry
import com.opendarts.geometry.Point
import com.opendarts.vision.TrackerEvent
import kotlin.test.*

class Auto5TurnTest {
    private val three = listOf(Point(62.5, -130.4), Point(40.9, 172.8), Point(19.8, -128.7))
    private fun pixel(p: Point) = Point(320 + p.x*1.4, 320 - p.y*1.4)
    private val corners = BoardGeometry.MODEL_CALIBRATION_POINTS.map(::pixel)
    private val frame = ColorFrame(640, 640, ByteArray(640*640*3))

    private inner class Visit {
        var marks = three
        var now = 0L
        var strength = 1f
        var fresh = true
        var valid = true
        val tracker = MlDartTracker({ view, _ ->
            if (valid) FrameDetections(corners, marks.map(::pixel), marks.map { strength }, fresh = fresh, aligned = view)
            else FrameDetections.NOTHING
        }, MlTrackerConfig.AUTO5)
        fun look(view: ColorFrame = frame): List<TrackerEvent> {
            now += 300
            return tracker.process(view, now)
        }
        init {
            tracker.remember(three.map { RememberedDart(it, false) })
            repeat(4) { look() }
        }
    }

    @Test fun threeFreshEmptyViewsAfterInterruptedPullDoNotWaitForSixteenMisses() {
        val v = Visit()
        v.tracker.interruptVideo()
        v.marks = emptyList()
        assertTrue(v.look().isEmpty())
        assertTrue(v.tracker.checkingRemoval)
        v.tracker.interruptVideo()
        assertTrue(v.look().isEmpty())
        assertEquals(0, v.look().filterIsInstance<TrackerEvent.DartsRemoved>().single().remaining)
        assertFalse(v.tracker.checkingRemoval)
        assertTrue(v.look().isEmpty())
    }

    @Test fun oneMissingDartCachedLooksAndLossOfCalibrationCannotPassTheTurn() {
        val v = Visit()
        v.tracker.interruptVideo()
        v.marks = three.drop(1)
        repeat(5) { assertTrue(v.look().isEmpty()) }
        v.marks = emptyList()
        v.fresh = false
        repeat(5) { assertTrue(v.look().isEmpty()) }
        v.fresh = true
        v.valid = false
        repeat(5) { assertTrue(v.look().isEmpty()) }
        v.valid = true
        repeat(2) { assertTrue(v.look().isEmpty()) }
        v.marks = three
        assertTrue(v.look().isEmpty())
        assertEquals(3, v.tracker.darts)
    }

    @Test fun interruptedFullVisitClearsBeforeFreshDartAfterTwoBlanks() {
        val v = Visit()
        v.tracker.interruptVideo()
        v.marks = emptyList()
        repeat(2) { assertTrue(v.look().isEmpty()) }
        v.marks = listOf(Point(0.0, 55.0))
        val rgb = frame.rgb.copyOf()
        for (y in 230..256) rgb.fill(100, (y*640+306)*3, (y*640+334)*3)
        val events = v.look(ColorFrame(640,640,rgb))
        assertEquals(2, events.size)
        assertEquals(0, assertIs<TrackerEvent.DartsRemoved>(events[0]).remaining)
        assertEquals("S20", assertIs<TrackerEvent.DartLanded>(events[1]).hit.toString())
    }

    @Test fun pendingFirstDartOfNextVisitPreservesTwoBlanksUntilConfirmed() {
        val v = Visit()
        v.tracker.interruptVideo()
        v.marks = emptyList()
        repeat(2) { assertTrue(v.look().isEmpty()) }
        v.marks = listOf(Point(0.0, 55.0))
        v.strength = .65f
        val rgb = frame.rgb.copyOf()
        for (y in 230..256) rgb.fill(100, (y*640+306)*3, (y*640+334)*3)
        val view = ColorFrame(640, 640, rgb)
        assertTrue(v.look(view).isEmpty())
        val events = v.look(view)
        assertEquals(2, events.size)
        assertEquals(0, assertIs<TrackerEvent.DartsRemoved>(events[0]).remaining)
        assertEquals("S20", assertIs<TrackerEvent.DartLanded>(events[1]).hit.toString())
    }

    @Test fun oldPlayerClearsBeforeNewDartInTheSameFrame() {
        val v = Visit()
        // A single old tip can reach its normal removal timeout concurrently
        // with a new arrival. The game must get a zero count first.
        val old = three.first()
        v.tracker.remember(listOf(RememberedDart(old, false)))
        v.marks = listOf(old)
        repeat(4) { v.look() }
        v.marks = emptyList()
        repeat(15) { assertTrue(v.look().isEmpty()) }
        v.marks = listOf(Point(0.0, 55.0))
        val rgb = frame.rgb.copyOf()
        for (y in 230..256) rgb.fill(100, (y*640+306)*3, (y*640+334)*3)
        val events = v.look(ColorFrame(640,640,rgb))
        assertEquals(2, events.size)
        assertEquals(0, assertIs<TrackerEvent.DartsRemoved>(events[0]).remaining)
        assertEquals("S20", assertIs<TrackerEvent.DartLanded>(events[1]).hit.toString())
    }
}
