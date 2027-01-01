package com.opendarts.vision.ml

import com.opendarts.game.model.DartHit
import com.opendarts.geometry.BoardGeometry
import com.opendarts.geometry.Homography
import com.opendarts.geometry.Point
import com.opendarts.vision.TrackerEvent
import kotlin.test.*

class MissRecheckTest {
    private val d4 = BoardGeometry.centreOf(DartHit.double(4))
    private fun radial(r: Double) = Point(d4.x * r / 166, d4.y * r / 166)
    private val miss = radial(171.0)
    private val reference = BoardGeometry.MODEL_CALIBRATION_POINTS
    private val fit = Homography.fromFourPoints(reference, reference)
    private val frame = ColorFrame(2, 2, ByteArray(12))
    private val watch = ScoreRecheck()
    private var known = listOf(RememberedDart(miss, false))
    private val landed = TrackerEvent.DartLanded(DartHit.MISS, miss, miss, 8900)

    private fun look(ms: Long, points: List<Point> = listOf(d4), score: Float = .91f,
                     events: List<TrackerEvent> = emptyList(), active: Boolean = false,
                     steady: Boolean = true, pending: Boolean = false, fresh: Boolean = true,
                     uncertainty: Double = .5, held: List<Point> = emptyList()): ScoreReview? {
        val found = FrameDetections(reference, points, List(points.size) { score },
            fresh = fresh, aligned = frame, heldDarts = held)
        return watch.observe(10000 + ms, events, known, found, fit, steady, active, pending, uncertainty) { _, _ -> 3 }
    }

    private fun start() = assertNull(look(0, listOf(miss), events = listOf(landed)))

    @Test fun delayedD4NeedsRepeatedIndependentEvidence() {
        start()
        assertNull(look(350, listOf(miss)))
        assertNull(look(700))
        assertNull(look(710))
        assertNull(look(1000))
        val hint = assertNotNull(look(1300))
        assertFalse(hint.automatic)
        val fix = assertNotNull(look(1600))
        assertTrue(fix.automatic)
        assertEquals(8900L, fix.firstSeenMillis)
        assertEquals(DartHit.double(4), fix.hit)
        assertEquals(miss, fix.from)
        assertNull(look(1800, listOf(miss)))
        assertNull(look(2000))
    }

    @Test fun touchCameraSwingOrLostSightRequiresATapEvenAfterSettling() {
        for (reason in 0..4) {
            start()
            assertNull(look(300))
            assertNull(look(600, points = if (reason == 0) emptyList() else listOf(d4),
                active = reason == 1, steady = reason != 2, fresh = reason != 3,
                held = if (reason == 4) listOf(miss) else emptyList()))
            val offers = (1..5).mapNotNull { look(600 + it * 300L) }
            assertTrue(offers.isNotEmpty())
            assertTrue(offers.none { it.automatic })
        }
    }

    @Test fun noVotesFromWeakUnstableAmbiguousOrCachedReadings() {
        start()
        repeat(5) { assertNull(look(200L * (it + 1), fresh = false)) }
        repeat(5) { assertNull(look(1200L + it * 200, score = .74f)) }
        repeat(5) { assertNull(look(2200L + it * 200, uncertainty = 5.0)) }
        repeat(5) { assertNull(look(3200L + it * 200, points = listOf(radial(169.5)))) }
        repeat(5) { assertNull(look(4200L + it * 200, points = listOf(miss, d4))) }
        repeat(5) { assertNull(look(5200L + it * 200, points = listOf(radial(if (it % 2 == 0) 165.0 else 168.0)))) }
        repeat(5) { assertNull(look(7100L + it * 250)) }
    }

    @Test fun pendingThrowRemovalOrNewScoreEndsTheOpportunity() {
        for (reason in 0..3) {
            start()
            assertNull(look(300))
            assertNull(look(600))
            when (reason) {
                0 -> look(900, pending = true)
                1 -> look(900, events = listOf(TrackerEvent.DartsRemoved(0)))
                2 -> look(900, events = listOf(landed.copy(hit = DartHit.double(4), board = d4)))
                else -> watch.reset()
            }
            repeat(5) { assertNull(look(1200L + it * 300)) }
        }
    }

    @Test fun priorDartsMustStayVisibleAndSeparated() {
        val other = Point(0.0, 60.0)
        known = listOf(RememberedDart(other, false), RememberedDart(miss, false))
        start()
        repeat(4) { assertNull(look(300L + it * 300)) }
        val manual = (1..4).mapNotNull { look(1200L + it * 300, listOf(d4, other)) }
        assertTrue(manual.isNotEmpty() && manual.none { it.automatic })
        known = listOf(RememberedDart(radial(151.0), false), RememberedDart(miss, false))
        start()
        repeat(5) { assertNull(look(300L + it * 300, listOf(d4, radial(151.0)))) }
    }

    @Test fun justInsideTheDoubleIsOnlyOfferedForConfirmation() {
        start()
        val offers = (1..5).mapNotNull { look(it * 300L, listOf(radial(168.7))) }
        assertTrue(offers.isNotEmpty())
        assertTrue(offers.none { it.automatic })
    }

    @Test fun noAutomaticCorrectionAfterTheShortWindow() {
        start()
        val late = (1..10).mapNotNull { look(it * 500L, if (it <= 6) listOf(miss) else listOf(d4)) }
        assertTrue(late.isNotEmpty() && late.none { it.automatic })
    }
}
