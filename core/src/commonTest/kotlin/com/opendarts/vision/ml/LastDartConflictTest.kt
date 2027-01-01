package com.opendarts.vision.ml

import com.opendarts.geometry.BoardGeometry
import com.opendarts.geometry.Point
import com.opendarts.vision.TrackerEvent
import kotlin.test.*

class LastDartConflictTest {
    private val first = Point(-55.2, 59.6)
    private val second = Point(-30.3, 113.1)
    private val front = listOf(first to .89f, second to .92f)
    private val five = Point(-14.3, 74.3)
    private val twenty = Point(1.1, 111.6)
    private val revealed = Point(-78.4, 137.2)
    private fun pixel(p: Point) = Point(320 + p.x*1.4, 320 - p.y*1.4)
    private val corners = BoardGeometry.MODEL_CALIBRATION_POINTS.map(::pixel)
    private val board = ColorFrame(640, 640, ByteArray(640*640*3))

    private inner class Visit {
        var time = 0L
        var reading = FrameDetections.NOTHING
        val tracker = MlDartTracker({ _, _ -> reading }, MlTrackerConfig.VERIFIED)
        val hits = mutableListOf<String>()

        init {
            tracker.remember(front.map { RememberedDart(it.first, false) })
            repeat(5) { look(front) }
        }

        fun look(marks: List<Pair<Point, Float>>, fresh: Boolean = true, shaft: Point? = null) {
            time += 332L
            reading = FrameDetections(corners, marks.map { pixel(it.first) }, marks.map { it.second },
                fresh = fresh, aligned = board, temporal = shaft?.let { TemporalArrival(it, time-332) })
            hits += tracker.process(board, time).filterIsInstance<TrackerEvent.DartLanded>().map { it.hit.toString() }
        }

        // Two primary peaks compete for the last slot. The preceding weak
        // shaft estimate never qualified and cannot be ground truth.
        fun conflict() {
            look(front + listOf(Point(-14.5, 74.3) to .65f, twenty to .64f))
            look(front + listOf(Point(-14.1, 74.4) to .69f, Point(.9, 111.7) to .40f))
            assertTrue(hits.isEmpty())
        }
    }

    @Test fun weakFiveAndTwentyDoNotWinByRepetitionOrDuringThePull() {
        val v = Visit()
        v.conflict()
        repeat(5) { v.look(front + (twenty to .68f)) }
        v.look(front, shaft = five)
        v.tracker.interruptVideo()
        repeat(4) { v.look(listOf(front.first(), twenty to .83f)) }
        assertTrue(v.hits.isEmpty())
        assertEquals(2, v.tracker.darts)
        repeat(3) { v.look(listOf(revealed to .89f)) }
        assertEquals(listOf("S12"), v.hits)
    }

    @Test fun strongIsolatedTipCanResolveTheDisputeButCachedOrWeakLooksCannot() {
        val v = Visit()
        v.conflict()
        v.look(front + (five to .90f))
        repeat(3) { v.look(front + (five to .90f), fresh = false) }
        v.look(front + (five to .60f))
        assertTrue(v.hits.isEmpty())
        repeat(3) { v.look(front + (five to .90f)) }
        assertEquals(listOf("S5"), v.hits)
    }

    @Test fun resolvingDoesNotLeakAcrossBoardClearsOrBlockAnIndependentShaftElsewhere() {
        val v = Visit()
        v.conflict()
        v.tracker.markBoardEmpty()
        v.tracker.remember(front.map { RememberedDart(it.first, false) })
        repeat(5) { v.look(front) }
        v.look(front, shaft = five)
        assertEquals(listOf("S5"), v.hits)
    }

    @Test fun isolatedWeakMarkAndStrongTipWithWeakNoiseStillScore() {
        for (weak in listOf(true, false)) {
            val v = Visit()
            val marks = if (weak) listOf(five to .69f) else listOf(five to .90f, twenty to .41f)
            repeat(3) { v.look(front + marks) }
            assertEquals(listOf("S5"), v.hits)
        }
    }
}
