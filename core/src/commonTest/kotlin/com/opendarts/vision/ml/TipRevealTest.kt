package com.opendarts.vision.ml

import com.opendarts.geometry.BoardGeometry
import com.opendarts.geometry.Point
import com.opendarts.vision.TrackerEvent
import kotlin.test.*

class TipRevealTest {
    private val front = Point(0.0, 101.0)
    private val back = Point(0.0, 111.0)
    private fun pixel(p: Point) = Point(320 + p.x * 1.4, 320 - p.y * 1.4)
    private val corners = BoardGeometry.MODEL_CALIBRATION_POINTS.map(::pixel)
    private val still = ColorFrame(640, 640, ByteArray(640 * 640 * 3))
    private val hand = ColorFrame(640, 640, still.rgb.copyOf().apply { fill(120, 0, size / 3) })

    private inner class Visit(val original: RememberedDart = RememberedDart(front, false)) {
        var time = 0L
        var found = FrameDetections.NOTHING
        val tracker = MlDartTracker({ _, _ -> found }, MlTrackerConfig.VERIFIED)
        fun look(vararg tips: Point, frame: ColorFrame = still, fresh: Boolean = true,
                 strength: Float = .94f, gap: Long = 250, mirror: Boolean = false): List<TrackerEvent> {
            time += gap
            found = FrameDetections(corners, tips.map(::pixel), tips.map { strength },
                fresh = fresh, aligned = frame, reflected = mirror)
            return tracker.process(frame, time)
        }
        init {
            tracker.remember(listOf(original))
            repeat(5) { assertTrue(look(original.board).isEmpty()) }
        }
    }

    @Test fun closeDoublesWithBothTipsVisibleScoreTwiceAndStayAtTwo() {
        for (mirror in listOf(false, true)) for (other in listOf(Point(4.0, 166.0), Point(4.8, 163.3))) {
            val v = Visit()
            val first = Point(0.0, 166.0)
            v.tracker.markBoardEmpty()
            repeat(4) { v.look(mirror = mirror) }
            val hits = List(4) { v.look(first, mirror = mirror) }.flatten().toMutableList()
            assertEquals(1, hits.size)
            assertTrue(v.look(first, other, mirror = mirror).isEmpty())
            assertTrue(v.look(other, first, mirror = mirror).isEmpty())
            hits += v.look(first, other, mirror = mirror)
            assertEquals(listOf("D20", "D20"), hits.map { (it as TrackerEvent.DartLanded).hit.toString() })
            assertEquals(2, v.tracker.darts)
            repeat(12) {
                assertTrue(v.look(other, first, mirror = mirror).isEmpty())
                assertTrue(v.look(other, mirror = mirror).isEmpty())
            }
        }
    }

    @Test fun closePairInTheSameSingleCanResolveWithSmallAnchorJitter() {
        val v = Visit(RememberedDart(Point(31.94, -3.71), false))
        val events = List(3) { v.look(Point(32.57, -3.64), Point(35.94, .10), strength = .89f) }.flatten()
        assertEquals("S6", (events.single() as TrackerEvent.DartLanded).hit.toString())
        assertEquals(2, v.tracker.darts)
    }

    @Test fun aDriftingDoubleOrUncertainSplitCannotProveTwoTips() {
        val first = Point(0.0, 166.0)
        val other = Point(4.5, 166.0)
        val one = Visit(RememberedDart(first, false))
        repeat(15) { assertTrue(one.look(if (it % 2 == 0) first else other).isEmpty()) }
        for ((tip, strength) in listOf(Point(3.2, 166.0) to .91f, Point(4.1, 162.3) to .92f,
            Point(0.0, 160.7) to .91f, other to .76f)) {
            val v = Visit(RememberedDart(first, false))
            repeat(5) { assertTrue(v.look(first, tip, strength = strength).isEmpty()) }
        }
        val v = Visit(RememberedDart(first, false))
        repeat(2) { assertTrue(v.look(first, other).isEmpty()) }
        repeat(5) { assertTrue(v.look(first, other, fresh = false).isEmpty()) }
        repeat(2) { assertTrue(v.look(first, other).isEmpty()) }
        assertEquals(1, v.tracker.darts)
    }

    @Test fun exposedPairScoresExactlyOnceEvenWhenTheShaftWasAlreadyVisible() {
        for (mirror in listOf(false, true)) {
            val v = Visit()
            val first = v.time + 250
            assertTrue(v.look(front, back, mirror = mirror).isEmpty())
            assertTrue(v.look(back, front, mirror = mirror).isEmpty())
            val hit = v.look(front, back, mirror = mirror).single() as TrackerEvent.DartLanded
            assertEquals(BoardGeometry.hitInPicture(back), hit.hit)
            assertEquals(first, hit.firstSeenMillis)
            repeat(15) { assertTrue(v.look(back, mirror = mirror).isEmpty()) }
            repeat(6) { assertTrue(v.look(front, back, mirror = mirror).isEmpty()) }
            assertEquals(2, v.tracker.darts)
        }
    }

    @Test fun aSingleAmbiguousReadingCannotMoveTheFrontAnchor() {
        val v = Visit()
        repeat(5) { assertTrue(v.look(back).isEmpty()) }
        assertEquals(front, v.tracker.remembered().single().board)
        val events = List(4) { v.look(back, front) }.flatten()
        assertEquals(BoardGeometry.hitInPicture(back), (events.single() as TrackerEvent.DartLanded).hit)
    }

    @Test fun nearWireAndSplitShaftReadingsWaitForBetterEvidence() {
        val split = Visit()
        val wire = Visit()
        val besideTreble = Point(4.5, 95.5)
        assertTrue(BoardGeometry.wireMarginMm(besideTreble) in 1.0..2.0)
        repeat(4) {
            assertTrue(split.look(Point(0.0, 114.0), Point(0.0, 119.0)).isEmpty())
            assertTrue(wire.look(front, besideTreble).isEmpty())
        }
        assertEquals(front, split.tracker.remembered().single().board)
    }

    @Test fun weakStaticWireMarkNeedsNewEvidenceButAnImpactOrClearerTipCanScore() {
        val wire = Point(18.2, 115.0)
        assertTrue(BoardGeometry.wireMarginMm(wire) < .8)
        val v = Visit()
        repeat(15) { assertTrue(v.look(front, wire, strength = .68f).isEmpty()) }
        assertEquals(1, v.tracker.darts)
        assertFalse(v.tracker.hasPendingDart)
        val stronger = List(4) { v.look(front, wire) }.flatten()
        assertTrue(stronger.single() is TrackerEvent.DartLanded)
        val hit = Visit()
        val marked = ColorFrame(640, 640, still.rgb.copyOf())
        val point = pixel(wire)
        for (y in point.y.toInt()-8..point.y.toInt()+8) {
            val i = (640*y + point.x.toInt()) * 3
            marked.rgb.fill(125, i, i+120)
        }
        val landed = List(4) { hit.look(front, wire, strength = .68f, frame = marked) }.flatten()
        assertTrue(landed.single() is TrackerEvent.DartLanded)
    }

    @Test fun repeatedMovingHandCannotScoreAFalseTip() {
        val v = Visit()
        repeat(4) { i ->
            val moving = ColorFrame(640, 640, still.rgb.copyOf().apply {
                fill(120, i * size / 5, (i+1) * size / 5)
            })
            assertTrue(v.look(front, Point(90.0, 20.0), frame = moving, gap = 400).isEmpty())
        }
        repeat(5) { assertTrue(v.look(front).isEmpty()) }
        assertEquals(1, v.tracker.darts)
    }

    @Test fun revealVotesNeedIndependentStableFrames() {
        val v = Visit()
        repeat(2) { assertTrue(v.look(front, back).isEmpty()) }
        repeat(4) { assertTrue(v.look(front, back, fresh = false).isEmpty()) }
        assertTrue(v.look(front, back, gap = 2000).isEmpty())
        v.tracker.interruptVideo()
        repeat(2) { assertTrue(v.look(front, back).isEmpty()) }
        assertTrue(v.look(front, back, frame = hand).isEmpty())
        repeat(4) { assertTrue(v.look(front).isEmpty()) }
        repeat(6) { assertTrue(v.look(front, back, strength = .46f).isEmpty()) }
        assertEquals(1, v.tracker.darts)
    }

    @Test fun rawAndCorrectedReadingsOfOneDartAreNotTwoThrows() {
        val v = Visit(RememberedDart(front, false, back))
        repeat(15) { assertTrue(v.look(front, back).isEmpty()) }
        assertEquals(1, v.tracker.darts)
    }

    @Test fun pullingFrontRevealsNextTipAndOnlyARealClearAdvances() {
        fun painted(vararg points: Point): ColorFrame {
            val bytes = still.rgb.copyOf()
            for (p in points) {
                val q = pixel(p)
                for (y in q.y.toInt()-7..q.y.toInt()+7) {
                    val start = (y*640 + q.x.toInt())*3
                    bytes.fill(125, start, start + 40*3)
                }
            }
            return ColorFrame(640, 640, bytes)
        }
        val v = Visit()
        v.tracker.markBoardEmpty()
        repeat(4) { v.look() }
        val occupied = painted(front)
        val single = painted(back)
        val firstThrow = List(4) { v.look(front, frame = occupied) }.flatten().single() as TrackerEvent.DartLanded
        assertFalse(firstThrow.newImpactAfterClear)
        assertTrue(v.look(front, frame = hand, gap = 400).isEmpty())
        assertTrue(v.look(back, frame = single, gap = 400).isEmpty())
        assertTrue(v.look(back, frame = single, gap = 400).isEmpty())
        val events = List(6) { v.look(back, frame = single) }.flatten()
        assertEquals(BoardGeometry.hitInPicture(back), (events.single() as TrackerEvent.DartLanded).hit)
        assertEquals(2, v.tracker.darts)
        assertTrue(v.look().isEmpty())
        assertEquals(0, (v.look().single() as TrackerEvent.DartsRemoved).remaining)
        assertTrue(v.look().isEmpty())
        assertTrue(v.look(front, frame = occupied).isEmpty())
        val again = List(3) { v.look(front, frame = occupied) }.flatten().single() as TrackerEvent.DartLanded
        assertTrue(again.newImpactAfterClear)
    }

    @Test fun anOldSpotAloneCannotProveANewImpact() {
        for (interrupt in listOf(false, true)) {
            val v = Visit()
            val occupied = ColorFrame(640, 640, still.rgb.copyOf().apply {
                for (y in 171..186) fill(125, (y*640 + 313)*3, (y*640 + 353)*3)
            })
            v.tracker.markBoardEmpty()
            repeat(4) { v.look() }
            repeat(4) { v.look(front, frame = occupied) }
            assertEquals(1, List(3) { v.look() }.flatten().filterIsInstance<TrackerEvent.DartsRemoved>().size)
            if (interrupt) v.tracker.interruptVideo()
            val echoes = List(12) { v.look(front, frame = if (interrupt) occupied else still) }.flatten()
            assertFalse(echoes.filterIsInstance<TrackerEvent.DartLanded>().single().newImpactAfterClear)
        }
    }

    @Test fun ignoredAndOscillatingMarksCannotUseTheShortcut() {
        val ignored = Visit(RememberedDart(front, true))
        val noisy = Visit()
        repeat(6) { i ->
            assertTrue(ignored.look(front, back).isEmpty())
            assertTrue(noisy.look(front, if (i%2 == 0) back else Point(4.0, 111.0)).isEmpty())
        }
    }
}
