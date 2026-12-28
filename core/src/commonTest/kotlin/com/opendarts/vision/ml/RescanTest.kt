package com.opendarts.vision.ml

import com.opendarts.geometry.BoardGeometry
import com.opendarts.geometry.Point
import com.opendarts.vision.TrackerEvent
import com.opendarts.vision.TrackerState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RescanTest {
    private val frame = ColorFrame(480, 480, ByteArray(480 * 480 * 3))
    private val first = Point(0.0, 130.0)
    private val neighbour = Point(10.0, 130.0)
    private val other = Point(60.0, -70.0)
    private var offset = 210.0
    private var visible = listOf(first)
    private var hint: List<Point>? = null

    private fun pixel(p: Point) = Point(offset + p.x, 240.0 - p.y)
    private fun tracker(config: MlTrackerConfig) = MlDartTracker({ _, previous ->
        hint = previous
        FrameDetections(BoardGeometry.MODEL_CALIBRATION_POINTS.map(::pixel), visible.map(::pixel))
    }, config)

    private fun looks(t: MlDartTracker, n: Int = 6) = (1..n).flatMap { t.process(frame) }

    @Test
    fun rescanReacquiresWithoutScoringAgainEvenWhenCameraMoved() {
        for (mode in listOf(MlTrackerConfig.EXPERIMENTAL, MlTrackerConfig.ACCURACY_FIRST)) {
            offset = 210.0
            visible = listOf(first)
            val t = tracker(mode)
            assertEquals(1, looks(t).filterIsInstance<TrackerEvent.DartLanded>().size)
            t.rescan()
            assertEquals(1, t.darts)
            assertEquals(TrackerState.WAITING_FOR_BOARD, t.state)
            assertNull(t.cornerPixels)
            assertNull(t.referenceFit)
            assertNull(t.referenceFrame)
            offset = 270.0
            assertTrue(looks(t, 1).isEmpty())
            assertNull(hint)
            assertTrue(looks(t).isEmpty())
            assertEquals(TrackerState.READY, t.state)
            assertEquals(pixel(first).x, t.dartPixels.single().x, 0.001)

            // A second real dart in the same segment still counts, even on the first new fit.
            t.rescan()
            visible = listOf(first, neighbour)
            assertEquals(1, looks(t, 12).filterIsInstance<TrackerEvent.DartLanded>().size)
            assertEquals(2, t.darts)
            t.rescan()
            assertTrue(looks(t).isEmpty())
            visible = emptyList()
            assertEquals(0, looks(t, 20).filterIsInstance<TrackerEvent.DartsRemoved>().single().remaining)
            visible = listOf(first)
            assertEquals(1, looks(t).filterIsInstance<TrackerEvent.DartLanded>().size)
        }
    }

    @Test
    fun rescanPreservesIgnoredMarksAndRestartsPendingEvidence() {
        val t = tracker(MlTrackerConfig.ACCURACY_FIRST)
        looks(t)
        assertTrue(t.ignoreAt(first))
        visible = listOf(first, other)
        looks(t, 2)
        assertTrue(t.hasPendingDart)
        t.rescan()
        assertFalse(t.hasPendingDart)
        assertTrue(looks(t, 2).isEmpty())
        assertEquals(1, looks(t).filterIsInstance<TrackerEvent.DartLanded>().size)
        assertEquals(1, t.darts)
        assertEquals(1, t.remembered().count { it.ignored })
        t.markBoardEmpty()
        assertTrue(t.remembered().isEmpty())
    }
}
