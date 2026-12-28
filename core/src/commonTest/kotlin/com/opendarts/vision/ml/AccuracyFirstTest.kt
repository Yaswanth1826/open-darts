package com.opendarts.vision.ml

import com.opendarts.geometry.BoardGeometry
import com.opendarts.geometry.Homography
import com.opendarts.geometry.Point
import com.opendarts.testing.assertEquals
import com.opendarts.testing.assertTrue
import com.opendarts.vision.TrackerEvent
import kotlin.test.Test

/** Accuracy-first tracker: nothing is scored on a first sighting, cached looks are no evidence, a dart in flight is not scored, and a dart near a wire waits longer. */
class AccuracyFirstTest {
    private val frame = ColorFrame(640, 480, ByteArray(640 * 480 * 3))
    private val corners = listOf(Point(268.0, 66.0), Point(384.0, 421.0), Point(112.0, 296.0), Point(525.0, 190.0))
    private val boardToPixel = Homography.fromFourPoints(BoardGeometry.MODEL_CALIBRATION_POINTS, corners)
    private val config = MlTrackerConfig.ACCURACY_FIRST

    private var reading: Point? = null
    private var fresh = true
    private fun tracker(profile: MlTrackerConfig = config) = MlDartTracker({ _, _ ->
        val pixels = listOfNotNull(reading?.let { boardToPixel.apply(it) })
        FrameDetections(BoardGeometry.MODEL_CALIBRATION_POINTS.map { boardToPixel.apply(it) }, pixels, pixels.map { 0.95f }, fresh)
    }, profile)

    private var clock = 0L
    private fun look(tracker: MlDartTracker, board: Point? = reading, gapMs: Long = 600): List<TrackerEvent.DartLanded> {
        reading = board
        clock += gapMs
        return tracker.process(frame, clock).filterIsInstance<TrackerEvent.DartLanded>()
    }

    /** The number of looks until the dart is reported (0 = never within [max]). */
    private fun looksToScore(board: Point, max: Int = 14): Int {
        val tracker = tracker()
        for (i in 1..max) if (look(tracker, board).isNotEmpty()) return i
        return 0
    }

    @Test
    fun autoStillRequiresFreshSettledEvidenceAndWaitsForNearWireCalls() {
        for ((tip, count) in listOf(mid to 2, nearWire to 3)) {
            val tracker = tracker(MlTrackerConfig.AUTO_ACCURACY)
            assertTrue(look(tracker, tip).isEmpty())
            fresh = false
            repeat(3) { assertTrue(look(tracker, tip).isEmpty()) }
            fresh = true
            repeat(count - 2) { assertTrue(look(tracker, tip).isEmpty()) }
            assertEquals(1, look(tracker, tip).size)
        }
    }

    @Test
    fun liveCameraSwingKeepsDartsAndScoresANewOneOnceInBoardCoordinates() {
        var dx = 0.0
        var tips = listOf(Point(0.0, 130.0))
        val tracker = MlDartTracker({ _, _ ->
            fun pixel(p: Point) = boardToPixel.apply(p).let { Point(it.x + dx, it.y) }
            FrameDetections(BoardGeometry.MODEL_CALIBRATION_POINTS.map(::pixel), tips.map(::pixel), aligned = frame)
        }, MlTrackerConfig.AUTO_ACCURACY)
        fun swing(shift: Double): Int {
            dx = shift
            val events = look(tracker)
            assertEquals(boardToPixel.apply(0.0, 0.0).x + dx, tracker.boardToPixel!!.apply(0.0, 0.0).x, 1e-5)
            return events.size
        }
        assertEquals(0, swing(0.0))
        assertEquals(1, swing(60.0))
        tips = emptyList()
        repeat(5) { assertEquals(0, swing(if (it % 2 == 0) -50.0 else 40.0)) }
        assertEquals(1, tracker.darts)
        tips = listOf(Point(0.0, 130.0), Point(130.0, 0.0))
        assertEquals(0, swing(50.0))
        assertEquals(1, swing(-50.0))
        assertEquals(0, swing(40.0))
        assertEquals(2, tracker.darts)
    }

    @Test
    fun persistentMotionCannotTimeOutIntoAScore() {
        val tracker = tracker()
        repeat(config.maxSightings * 3) {
            assertTrue(look(tracker, Point(if (it % 2 == 0) -3.5 else 3.5, 130.0)).isEmpty())
            assertTrue(tracker.wantsFreshLook)
        }
        assertEquals(1, (1..6).sumOf { look(tracker, mid).size })
    }

    @Test
    fun cachedFramesDoNotAdvancePendingScoreOrResetStartTime() {
        val tracker = tracker()
        assertTrue(look(tracker, mid).isEmpty())
        val first = clock
        fresh = false
        repeat(5) {
            assertTrue(tracker.wantsFreshLook)
            assertTrue(look(tracker, mid).isEmpty())
        }
        fresh = true
        assertTrue(look(tracker, mid).isEmpty())
        assertEquals(first, look(tracker, mid).single().firstSeenMillis)
        assertTrue(!tracker.wantsFreshLook)
    }

    @Test
    fun nearbyDartsStayDistinctWhenOneIsBrieflyHidden() {
        var marks = listOf(mid)
        val tracker = MlDartTracker({ _, _ ->
            FrameDetections(corners, marks.map { boardToPixel.apply(it) }, marks.map { 0.95f })
        }, config)
        fun collect(count: Int) = (1..count).sumOf { look(tracker).size }
        assertEquals(1, collect(6))
        val neighbour = Point(6.0, 130.0)
        marks = listOf(mid, neighbour)
        assertEquals(1, collect(12))
        marks = listOf(neighbour)
        assertEquals(0, collect(2))
        marks = listOf(neighbour, mid)
        assertEquals(0, collect(6))
        assertEquals(2, tracker.darts)
    }

    private val mid = Point(0.0, 130.0)
    private val nearWire = Point(20.3, 130.0)

    @Test
    fun aFirstSightingNeverScoresHoweverSureItIs() {
        assertTrue(looksToScore(mid) >= 3)
    }

    @Test
    fun cachedLooksAreNoEvidence() {
        val tracker = tracker()
        fresh = false
        repeat(12) { assertTrue(look(tracker, mid).isEmpty()) }
        fresh = true
        assertEquals(3, (1..6).first { look(tracker, mid).isNotEmpty() })
    }

    @Test
    fun looksTooCloseTogetherAreOneFrame() {
        val tracker = tracker()
        repeat(10) { assertTrue("look $it", look(tracker, mid, gapMs = 50).isEmpty()) }
    }

    @Test
    fun theWireMarginIsSmallNearAWireAndLargeInTheMiddleOfASegment() {
        assertTrue("mid", BoardGeometry.wireMarginMm(mid) > 10.0)
        assertTrue("wire", BoardGeometry.wireMarginMm(nearWire) < 2.0)
    }

    @Test
    fun aDartStillInFlightIsNotScored() {
        val tracker = tracker()
        var landed = 0
        for (i in 0 until 5) landed += look(tracker, Point(0.0, 160.0 - i * 12.0)).size
        assertEquals(0, landed)
    }

    @Test
    fun aDartNearAWireTakesMoreSightingsThanOneInTheMiddleOfASegment() {
        val easy = looksToScore(mid)
        val hard = looksToScore(nearWire)
        assertTrue("near-wire $hard vs mid-segment $easy", hard > easy)
        assertTrue("a near-wire dart is still reported, at the cap: $hard", hard in 1..config.maxSightings)
    }
}
