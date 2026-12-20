package com.opendarts.vision.ml

import com.opendarts.game.model.DartHit
import com.opendarts.geometry.BoardGeometry
import com.opendarts.geometry.Point
import com.opendarts.testing.assertEquals
import com.opendarts.testing.assertTrue
import com.opendarts.util.toRadians
import kotlin.test.Test

class SectionReadTest {
    @Test fun classesMapToTheSameHitsAsGeometry() {
        assertEquals(DartHit.MISS, SectionRead.hitOf(0))
        assertEquals(DartHit.INNER_BULL, SectionRead.hitOf(1))
        assertEquals(DartHit.OUTER_BULL, SectionRead.hitOf(2))
        assertEquals(DartHit.single(20), SectionRead.hitOf(3))
        assertEquals(DartHit.treble(20), SectionRead.hitOf(4))
        assertEquals(DartHit.single(20), SectionRead.hitOf(5))
        assertEquals(DartHit.double(20), SectionRead.hitOf(6))
        assertEquals(DartHit.single(1), SectionRead.hitOf(7))
        assertEquals(DartHit.double(5), SectionRead.hitOf(3 + 4 * 19 + 3))
        for (n in 0 until 20) {
            assertEquals(BoardGeometry.SEGMENT_ORDER[n], SectionRead.hitOf(3 + 4 * n).base)
        }
    }

    @Test fun wireDistanceIsSmallNextToWiresAndLargeInTheMiddleOfAnArea() {
        assertEquals(0.0, SectionRead.wireDistanceMm(Point(0.0, BoardGeometry.SEEN_TREBLE_INNER_RADIUS)), 1e-6)
        assertEquals(2.0, SectionRead.wireDistanceMm(Point(0.0, BoardGeometry.SEEN_TREBLE_INNER_RADIUS + 2.0)), 1e-6)
        assertTrue(SectionRead.wireDistanceMm(Point(0.0, 66.0)) > 9.0)
        val onWire = Point(100.0 * kotlin.math.sin(toRadians(9.0)), 100.0 * kotlin.math.cos(toRadians(9.0)))
        assertEquals(0.0, SectionRead.wireDistanceMm(onWire), 1e-6)
    }

    @Test fun theHybridChangesOnlyWhatTheTipIsCloseTo() {
        val nearTrebleEdge = Point(0.0, BoardGeometry.SEEN_TREBLE_INNER_RADIUS + 1.0)
        assertEquals(DartHit.single(20), SectionRead.hybrid(DartHit.treble(20), DartHit.single(20), nearTrebleEdge, 3.0))
        assertEquals(DartHit.treble(20), SectionRead.hybrid(DartHit.treble(20), DartHit.single(20), Point(0.0, 66.0), 3.0))
        // 1.2 mm inside the double edge and 2.9 mm from the wire to the 10: with a 2 mm margin only the ring is the read's to decide.
        val dartD6 = Point(167.2, -23.0)
        assertEquals(DartHit.double(6), SectionRead.hybrid(DartHit.double(6), DartHit.double(10), dartD6, 2.0))
        assertEquals(DartHit.single(6), SectionRead.hybrid(DartHit.double(6), DartHit.single(10), dartD6, 2.0))
        val onWire = Point(100.0 * kotlin.math.sin(toRadians(9.0)), 100.0 * kotlin.math.cos(toRadians(9.0)))
        assertEquals(DartHit.single(1), SectionRead.hybrid(DartHit.single(20), DartHit.single(1), onWire, 3.0))
        assertEquals(DartHit.single(20), SectionRead.hybrid(DartHit.MISS, DartHit.single(20), Point(0.0, 182.0), 3.0))
        val near = Point(-8.8, -45.1)
        assertEquals(DartHit.single(19), SectionRead.hybrid(DartHit.single(19), DartHit.single(5), near, 2.0))
    }

    @Test fun theMarginFollowsTheCornerError() {
        assertEquals(0.0, SectionRead.marginFor(0.0), 1e-9)
        assertEquals(3.9, SectionRead.marginFor(3.0), 1e-9)
        assertEquals(6.0, SectionRead.marginFor(10.0), 1e-9)
    }
}

class SectionConfirmerTest {
    private fun peak(x: Double, y: Double, read: DartHit = DartHit.treble(20)) = SectionPeak(Point(x, y), 0.9, read)

    @Test fun aDartCountsOnlyAfterTwoLooksAtTheSamePlace() {
        val c = SectionConfirmer()
        assertEquals(0, c.update(listOf(peak(0.0, 100.0))).size)
        val two = c.update(listOf(peak(1.0, 100.5)))
        assertEquals(1, two.size)
        assertEquals(DartHit.treble(20), two[0].read)
    }

    @Test fun aPhantomThatMovesNeverCounts() {
        val c = SectionConfirmer()
        c.update(listOf(peak(0.0, 100.0)))
        assertEquals(0, c.update(listOf(peak(60.0, -40.0))).size)
        assertEquals(0, c.update(listOf(peak(-80.0, 20.0))).size)
    }

    @Test fun aConfirmedDartSurvivesAMissedLookAndTheMostVotedReadWins() {
        val c = SectionConfirmer()
        c.update(listOf(peak(0.0, 100.0, DartHit.treble(20))))
        c.update(listOf(peak(0.0, 100.0, DartHit.treble(20))))
        assertEquals(1, c.update(emptyList()).size)
        val after = c.update(listOf(peak(0.0, 100.0, DartHit.single(20))))
        assertEquals(DartHit.treble(20), after[0].read)
    }

    @Test fun twoDartsAreTrackedSeparately() {
        val c = SectionConfirmer()
        val looks = listOf(peak(0.0, 100.0), peak(-80.0, 0.0, DartHit.single(11)))
        c.update(looks)
        assertEquals(2, c.update(looks).size)
    }
}
