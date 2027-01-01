package com.opendarts.ui.camera

import com.opendarts.game.model.DartHit
import com.opendarts.geometry.BoardGeometry
import com.opendarts.geometry.Homography
import com.opendarts.geometry.Point
import com.opendarts.vision.GrayFrame
import com.opendarts.vision.TrackerEvent
import com.opendarts.vision.ml.*
import org.junit.Assert.*
import org.junit.Test

class ScoreSequenceTest {
    private val reference = BoardGeometry.MODEL_CALIBRATION_POINTS
    private fun pixel(p: Point) = Point(240 + p.x, 240 - p.y)
    private val corners = reference.map(::pixel)
    private val fit = Homography.fromFourPoints(reference, corners)
    private val grey = GrayFrame(240, 240, ByteArray(240*240))
    private val rgb = ColorFrame(480, 480, ByteArray(480*480*3))
    private val single = Point(0.0, 161.0)
    private val double = Point(0.0, 165.5)

    // Four RGB checks, with three grey frames between adjacent checks.
    private fun watch(from: Point = single, to: Point = double, score: Float = .91f,
                      replace: (Int) -> Point = { to }, breakAt: Int = -1, moveAt: Int = -1,
                      neighbour: Point? = null, onset: Int = -1, uncertainty: Double = .3,
                      mirrored: Boolean = false): List<ScoreReview> {
        val history = TipSequence()
        val check = ScoreRecheck()
        val reviewed = mutableListOf<ScoreReview>()
        val original = BoardGeometry.hitInPicture(from)
        val known = listOfNotNull(neighbour, from).map { RememberedDart(it, false) }
        for (i in 0..16) {
            val t = 5000L + i*75L
            val frame = if (i == moveAt) GrayFrame(240, 240, ByteArray(240*240) { 115 }) else grey
            history.append(t, frame, i == breakAt)
            if (i % 4 != 0) continue
            val p = if (i == 0) from else replace(i)
            val marks = listOfNotNull(neighbour, p).map(::pixel)
            val seen = FrameDetections(corners, marks, List(marks.size) { score }, aligned = rgb, reflected = mirrored)
            val events = if (i == 0) listOf(TrackerEvent.DartLanded(original, from, pixel(from), 4900)) else emptyList()
            val result = check.observe(t, events, known, seen, fit, true, i == onset, false, uncertainty) { last, at ->
                history.stableFrames(last, t, at)
            }
            if (result != null) reviewed += result
        }
        return reviewed
    }

    @Test fun singleDoubleTrebleAndNeighbouringSectorsNeedStrongVideoAgreement() {
        for ((from, to) in listOf(single to double, Point(0.0, 163.0) to Point(0.0, 158.5),
            Point(0.0, 106.0) to Point(0.0, 101.5), Point(120.0, -20.0) to Point(120.0, -16.0),
            Point(0.0, 7.0) to Point(0.0, 3.0))) {
            for (mirror in listOf(true, false)) {
                val votes = watch(from, to, mirrored = mirror)
                assertFalse(votes.first().automatic)
                val result = votes.single { it.automatic }
                assertEquals(BoardGeometry.hitInPicture(to), result.hit)
                assertEquals(BoardGeometry.hitInPicture(from), result.original)
                assertEquals(16, result.videoFrames)
                assertEquals(4900L, result.firstSeenMillis)
            }
        }
    }

    @Test fun betweenFrameMovementOrResetBlocksAutomaticEditsEvenWhenAllRgbLooksAgree() {
        for (votes in listOf(watch(moveAt = 6), watch(breakAt = 9), watch(score = .79f))) {
            assertTrue(votes.isNotEmpty())
            assertFalse(votes.any { it.automatic })
        }
        assertFalse(watch(onset = 8).any { it.automatic })
        assertTrue(watch(uncertainty = 5.0).isEmpty())
    }

    @Test fun oneWobbleNearbyDartDistantJumpAndSameScoreCannotAutoEdit() {
        assertTrue(watch(replace = { if (it == 8) single else double }).isEmpty())
        assertTrue(watch(neighbour = Point(5.0, 165.0)).isEmpty())
        assertTrue(watch(to = Point(-50.0, 132.0)).isEmpty())
        assertTrue(watch(to = Point(1.0, 160.0)).isEmpty())
        assertTrue(watch(from = Point(0.0, 145.0)).isEmpty())
        assertTrue(watch(neighbour = Point(-50.0, 71.0)).last().automatic)
    }

    @Test fun historyRejectsGapsAndDoesNotCountFutureFramesTwice() {
        val history = TipSequence()
        for (t in 1L..8L) history.append(t*100, grey, false)
        val tip = pixel(double)
        assertEquals(3, history.stableFrames(100, 400, tip))
        assertEquals(4, history.stableFrames(400, 800, tip))
        history.append(1200, grey, false)
        assertEquals(0, history.stableFrames(800, 1200, tip))
    }
}
