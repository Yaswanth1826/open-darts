package com.opendarts.vision.ml

import com.opendarts.game.model.DartHit
import com.opendarts.game.model.Multiplier
import com.opendarts.geometry.BoardGeometry
import com.opendarts.geometry.Homography
import com.opendarts.geometry.Point
import com.opendarts.testing.assertEquals
import com.opendarts.testing.assertTrue
import com.opendarts.vision.TrackerEvent
import com.opendarts.vision.TrackerState
import kotlin.math.hypot
import kotlin.test.Test

/** Pipeline changes 1 and 3: repeated (cached) detections are no new evidence, and a score is the median of several independent sightings. */
class IndependentLooksTest {
    private val frame = ColorFrame(640, 480, ByteArray(640 * 480 * 3))
    private val corners = listOf(Point(268.0, 66.0), Point(384.0, 421.0), Point(112.0, 296.0), Point(525.0, 190.0))
    private val boardToPixel = Homography.fromFourPoints(BoardGeometry.MODEL_CALIBRATION_POINTS, corners)
    private val hit = DartHit(20, Multiplier.TRIPLE)
    private val centre = boardToPixel.apply(BoardGeometry.centreOf(hit))

    private var dart: Point? = null
    private var fresh = true
    private var badCorners = false
    private fun tracker(config: MlTrackerConfig) = MlDartTracker({ _, _ ->
        val pixels = listOfNotNull(dart)
        val c = BoardGeometry.MODEL_CALIBRATION_POINTS.map { boardToPixel.apply(it) }
        FrameDetections(if (badCorners) listOf(c[0], null, null, null) else c, pixels, pixels.map { 0.9f }, fresh)
    }, config)

    private fun landings(tracker: MlDartTracker, looks: Int, isFresh: Boolean): List<TrackerEvent.DartLanded> {
        fresh = isFresh
        return (0 until looks).flatMap { tracker.process(frame).filterIsInstance<TrackerEvent.DartLanded>() }
    }

    @Test
    fun autoCanBridgeOneMissingLookAtAVisibleImpactButCannotScoreTheGap() {
        val board = Point(20.8, 164.0)
        val pixel = boardToPixel.apply(board)
        val changed = ColorFrame(frame.width, frame.height, frame.rgb.copyOf().also { rgb ->
            for (y in pixel.y.toInt() - 10..pixel.y.toInt() + 10) {
                val start = (frame.width * y + pixel.x.toInt() - 12) * 3
                rgb.fill(120, start, start + 72)
            }
        })
        fun run(gaps: Int = 1, visible: Boolean = true, auto: Boolean = true,
                offset: Double = 0.1, interval: Long = 400, cached: Boolean = false): Int {
            var reading: Point? = null
            var real = true
            val tracker = MlDartTracker({ image, _ ->
                FrameDetections(corners, listOfNotNull(reading), listOf(0.43f), fresh = real,
                    aligned = image.takeIf { auto })
            }, MlTrackerConfig.EXPERIMENTAL)
            repeat(3) { tracker.process(frame, it * 400L) }
            val image = if (visible) changed else frame
            reading = pixel
            assertTrue(tracker.process(image, 1200).isEmpty())
            reading = null
            repeat(gaps) { assertTrue(tracker.process(image, 1200 + interval * (it + 1)).isEmpty()) }
            reading = boardToPixel.apply(board.x + offset, board.y)
            real = !cached
            return tracker.process(image, 1200 + interval * (gaps + 1)).filterIsInstance<TrackerEvent.DartLanded>().size
        }
        assertEquals(1, run())
        assertEquals(0, run(visible = false))
        assertEquals(0, run(auto = false))
        assertEquals(0, run(offset = 5.0))
        assertEquals(0, run(interval = 700))
        assertEquals(0, run(cached = true))
        assertEquals(0, run(gaps = 2))
    }

    @Test
    fun repeatedDetectionsConfirmADartInTheLegacyTrackerButNotInTheIndependentOne() {
        dart = centre
        assertEquals(1, landings(tracker(MlTrackerConfig.LEGACY), 3, false).size)
        val independent = tracker(MlTrackerConfig.LEGACY.copy(independentLooks = true))
        assertTrue(landings(independent, 6, false).isEmpty())
        assertEquals(1, landings(independent, 3, true).size)
    }

    @Test
    fun neitherCameraModeCanConfirmFromARepeatedFrame() {
        dart = centre
        for (mode in listOf(MlTrackerConfig.EXPERIMENTAL, MlTrackerConfig.ACCURACY_FIRST)) {
            val tracker = tracker(mode)
            assertTrue(landings(tracker, 1, true).isEmpty())
            assertTrue(landings(tracker, 8, false).isEmpty())
            assertTrue(tracker.wantsFreshLook)
            assertEquals(1, landings(tracker, 6, true).size)
        }
    }

    @Test
    fun repeatedDetectionsDoNotRemoveADart() {
        dart = centre
        val independent = tracker(MlTrackerConfig.LEGACY.copy(independentLooks = true))
        assertEquals(1, landings(independent, 4, true).size)
        dart = null
        landings(independent, 30, false)
        assertEquals(1, independent.darts)
        landings(independent, 30, true)
        assertEquals(0, independent.darts)
    }

    @Test
    fun theScoreIsTheMedianOfTheSightingsNotTheFirstPrediction() {
        val config = MlTrackerConfig.LEGACY.copy(independentLooks = true, commitSightings = 3)
        val tracker = tracker(config)
        val first = Point(centre.x + 6.0, centre.y)
        val readings = listOf(first, centre, Point(centre.x - 0.5, centre.y), Point(centre.x + 0.4, centre.y), centre)
        val landed = ArrayList<TrackerEvent.DartLanded>()
        fresh = true
        for (reading in readings) {
            dart = reading
            landed += tracker.process(frame).filterIsInstance<TrackerEvent.DartLanded>()
        }
        assertEquals(1, landed.size)
        val truth = BoardGeometry.centreOf(hit)
        assertTrue(hypot(landed[0].board.x - truth.x, landed[0].board.y - truth.y) < 2.0)
    }

    @Test
    fun aSureMarkIsTrustedFromItsFirstLookButAWeakOneWaitsForASecond() {
        val gated = MlTrackerConfig.LEGACY.copy(independentLooks = true, commitSightings = 3, commitScore = 0.7f)
        fun counts(score: Float): List<Int> {
            val tracker = MlDartTracker({ _, _ ->
                FrameDetections(BoardGeometry.MODEL_CALIBRATION_POINTS.map { boardToPixel.apply(it) }, listOf(centre), listOf(score))
            }, gated)
            return (0 until 3).map { tracker.process(frame).filterIsInstance<TrackerEvent.DartLanded>().size }
        }
        assertEquals(listOf(0, 1, 0), counts(0.9f))
        assertEquals(listOf(0, 0, 1), counts(0.65f))
    }

    @Test
    fun aMissNeedsTwoSightingsButADartOnTheBoardDoesNot() {
        fun counts(at: Point): List<Int> {
            val tracker = MlDartTracker({ _, _ ->
                FrameDetections(BoardGeometry.MODEL_CALIBRATION_POINTS.map { boardToPixel.apply(it) }, listOf(boardToPixel.apply(at.x, at.y)), listOf(0.9f))
            }, MlTrackerConfig.EXPERIMENTAL.copy(missSightings = 3))
            return (0 until 3).map { tracker.process(frame).filterIsInstance<TrackerEvent.DartLanded>().size }
        }
        assertEquals(listOf(0, 0, 1), counts(Point(0.0, 190.0)))
        assertEquals(listOf(0, 1, 0), counts(BoardGeometry.centreOf(hit)))
    }

    @Test
    fun aSteadyDartIsReportedAfterTheCommitSightings() {
        val tracker = tracker(MlTrackerConfig.LEGACY.copy(independentLooks = true, commitSightings = 3))
        dart = centre
        fresh = true
        val counts = (0 until 4).map { tracker.process(frame).filterIsInstance<TrackerEvent.DartLanded>().size }
        assertEquals(listOf(0, 0, 1, 0), counts)
    }

    @Test
    fun aFreshRunIsWantedOnlyWhileANewDartIsPendingAndOnlyWhenSwitchedOn() {
        dart = centre
        fresh = true
        val on = tracker(MlTrackerConfig.EXPERIMENTAL.copy(commitScore = 1.1f))
        val off = tracker(MlTrackerConfig.LEGACY)
        assertTrue(!on.wantsFreshLook)
        on.process(frame)
        off.process(frame)
        assertTrue(on.wantsFreshLook)
        assertTrue(!off.wantsFreshLook)
        repeat(3) { on.process(frame) }
        assertTrue(!on.wantsFreshLook)
    }

    @Test
    fun theDefaultConfigIsTheLegacyTrackerAndTheExperimentalOneIsOptIn() {
        assertEquals(MlTrackerConfig.LEGACY, MlTrackerConfig())
        assertTrue(!MlTrackerConfig().independentLooks)
        assertTrue(!MlTrackerConfig.EXPERIMENTAL.independentLooks)
        assertEquals(0.75f, MlTrackerConfig.EXPERIMENTAL.commitScore)
        assertEquals(2, MlTrackerConfig.EXPERIMENTAL.commitSightings)
        assertTrue(MlTrackerConfig.EXPERIMENTAL.freshWhilePending && MlTrackerConfig.EXPERIMENTAL.followMissingCorner)
    }

    @Test
    fun confirmationsLogTheirFreshAndCachedSightings() {
        dart = centre
        val lines = ArrayList<String>()
        val t = tracker(MlTrackerConfig.EXPERIMENTAL).also { it.log = { l -> lines += l } }
        landings(t, 4, true)
        assertTrue(lines.any { it.startsWith("confirm ") && it.contains("fresh=") && it.contains("cached=") && it.contains("delay=") })
    }

    @Test
    fun aCalibrationLossIsLoggedScoringResumesAndKnownDartsAreKept() {
        dart = centre
        val lines = ArrayList<String>()
        val t = tracker(MlTrackerConfig.EXPERIMENTAL).also { it.log = { l -> lines += l } }
        assertEquals(1, landings(t, 4, true).size)
        badCorners = true
        landings(t, 20, true)
        assertTrue(lines.any { it.startsWith("calibration lock failed") })
        assertEquals(TrackerState.WAITING_FOR_BOARD, t.state)
        assertEquals(1, t.darts)
        badCorners = false
        landings(t, 3, true)
        assertEquals(TrackerState.READY, t.state)
        assertEquals(1, t.darts)
        assertTrue(lines.any { it.startsWith("calibration restored") })
    }
}
