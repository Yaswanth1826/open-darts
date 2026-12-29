package com.opendarts.vision.ml

import com.opendarts.geometry.BoardGeometry
import com.opendarts.geometry.Point
import com.opendarts.vision.TrackerEvent
import kotlin.test.*

class VerifiedPullTest {
    private val spots = listOf(Point(60.0, -120.0), Point(-40.0, 140.0), Point(5.0, -120.0))
    private fun pixel(p: Point) = Point(320 + p.x * 1.4, 320 - p.y * 1.4)
    private fun picture(darts: List<Point>, exposure: Int = 0, hand: Boolean = false): ColorFrame {
        val bytes = ByteArray(640 * 640 * 3) { exposure.toByte() }
        for (dart in darts) {
            val p = pixel(dart)
            for (y in p.y.toInt()-5..p.y.toInt()+5) {
                val at = (640*y + p.x.toInt()) * 3
                bytes.fill((125 + exposure).toByte(), at, at + 42*3)
            }
        }
        if (hand) bytes.fill(110, 0, 640*200*3)
        return ColorFrame(640, 640, bytes)
    }

    private inner class Visit(val darts: List<Point> = spots) {
        var marks = darts
        var valid = true
        var fresh = true
        var shift = 0.0
        val occupied = picture(darts)
        var time = 0L
        val tracker = MlDartTracker({ view, _ ->
            if (!valid) FrameDetections.NOTHING else
                FrameDetections(corners().map { Point(it.x + shift, it.y) },
                    marks.map(::pixel).map { Point(it.x + shift, it.y) }, fresh = fresh, aligned = view)
        }, MlTrackerConfig.VERIFIED)
        fun look(frame: ColorFrame = occupied): List<TrackerEvent> {
            time += 250
            return tracker.process(frame, time)
        }
        init {
            tracker.remember(darts.map { RememberedDart(it, false) })
            repeat(4) { look() }
            marks = emptyList()
        }
    }

    @Test fun interruptionThenRepeatedMissesCannotEndAVisit() {
        for (n in 1..3) {
            val v = Visit(spots.take(n))
            v.tracker.interruptVideo()
            repeat(22) { assertTrue(v.look().isEmpty(), "lost $n on look $it") }
            v.marks = v.darts
            assertTrue(v.look().isEmpty())
            assertEquals(n, v.tracker.darts)
        }
    }

    @Test fun handAndExposureChangeWithoutPullCannotAdvance() {
        val v = Visit()
        v.look(picture(spots, hand = true))
        v.valid = false
        v.look()
        v.valid = true
        val light = picture(spots, exposure = 45)
        repeat(18) { assertTrue(v.look(light).isEmpty()) }
        assertEquals(3, v.tracker.darts)
    }

    @Test fun partlyPulledVisitWithUndetectedRemainingDartStaysOpen() {
        val v = Visit()
        v.tracker.interruptVideo()
        val partial = picture(spots.take(1))
        repeat(18) {
            assertFalse(v.look(partial).any { it is TrackerEvent.DartsRemoved && it.remaining == 0 })
        }
        assertTrue(v.tracker.darts > 0)
        val empty = picture(emptyList())
        val clears = List(3) { v.look(empty) }.flatten().filterIsInstance<TrackerEvent.DartsRemoved>()
        assertEquals(listOf(0), clears.map { it.remaining })
    }

    @Test fun actualPullNeedsTwoFreshLooksAndClearsOnce() {
        val v = Visit()
        v.tracker.interruptVideo()
        val empty = picture(emptyList())
        assertTrue(v.look(empty).isEmpty())
        v.fresh = false
        repeat(4) { assertTrue(v.look(empty).isEmpty()) }
        v.fresh = true
        assertTrue(v.look(empty).isEmpty())
        assertEquals(0, v.look(empty).filterIsInstance<TrackerEvent.DartsRemoved>().single().remaining)
        assertTrue(v.look(empty).isEmpty())
    }

    @Test fun clearCannotBeInferredOnTheFrameAnotherDartLands() {
        val old = spots.first()
        val second = spots[1]
        val v = Visit(listOf(old))
        v.marks = listOf(second)
        val both = picture(listOf(old, second))
        val events = List(5) { v.look(both) }.flatten()
        assertTrue(events.none { it is TrackerEvent.DartsRemoved })
        assertEquals(1, events.filterIsInstance<TrackerEvent.DartLanded>().size)
        assertEquals(2, v.tracker.darts)
    }

    @Test fun stableBlankThenLossOfCalibrationMustRestartTheCheck() {
        val v = Visit()
        val empty = picture(emptyList())
        assertTrue(v.look(empty).isEmpty())
        v.valid = false
        repeat(3) { assertTrue(v.look(empty).isEmpty()) }
        v.valid = true
        assertTrue(v.look(empty).isEmpty())
        assertEquals(0, v.look(empty).filterIsInstance<TrackerEvent.DartsRemoved>().single().remaining)
    }

    @Test fun reacquiringVideoBetweenTwoClearLooksRequiresFreshConfirmation() {
        val v = Visit()
        val empty = picture(emptyList())
        assertTrue(v.look(empty).isEmpty())
        v.tracker.interruptVideo()
        assertTrue(v.look(empty).isEmpty())
        assertEquals(0, v.look(empty).filterIsInstance<TrackerEvent.DartsRemoved>().single().remaining)
    }

    @Test fun oneRetainedDartBlocksEvenAfterARealPullOfTheOtherTwo() {
        val v = Visit()
        v.tracker.markBoardEmpty()
        val empty = picture(emptyList())
        repeat(4) { v.look(empty) }
        v.marks = spots
        repeat(5) { v.look() }
        assertEquals(3, v.tracker.darts)
        v.marks = emptyList()
        val partial = picture(spots.take(1))
        repeat(18) { assertTrue(v.look(partial).isEmpty()) }
        assertTrue(v.look(empty).isEmpty())
        assertEquals(0, v.look(empty).filterIsInstance<TrackerEvent.DartsRemoved>().single().remaining)
    }

    @Test fun mirroredBorrowedBufferDoesNotOverwriteTheBaseline() {
        val view = picture(emptyList())
        val proof = VisitProof()
        val original = FrameDetections(corners = corners(), darts = emptyList(), aligned = view)
        proof.baseline(original)
        val reflected = FrameDetections(corners(), emptyList(), aligned = view, reflected = true)
        val occupied = picture(spots)
        for (y in 0 until 640) for (x in 0 until 640) {
            val src = (y*640 + x)*3
            occupied.rgb.copyInto(view.rgb, (y*640 + 639-x)*3, src, src+3)
        }
        proof.landed(reflected)
        assertFalse(proof.check(reflected, spots).accepted)
        occupied.rgb.copyInto(view.rgb)
        assertFalse(proof.check(original, spots).accepted)
        view.rgb.fill(0)
        assertTrue(proof.check(original, spots).accepted)
    }

    @Test fun viewClippedAtKnownDartCannotProveRemoval() {
        val proof = VisitProof()
        fun view(image: ColorFrame) = FrameDetections(corners(), emptyList(), aligned = image)
        proof.baseline(view(picture(emptyList())))
        proof.landed(view(picture(spots)))
        val clipped = picture(emptyList())
        val p = pixel(spots[0])
        for (y in p.y.toInt()-15..p.y.toInt()+15) {
            val at = (640*y + p.x.toInt() - 15) * 3
            clipped.rgb.fill(114, at, at+90)
        }
        assertFalse(proof.check(view(clipped), spots).accepted)
    }

    @Test fun anOlderCleanReferenceCanResolveContaminationNearTheRim() {
        val proof = VisitProof()
        fun view(image: ColorFrame) = FrameDetections(corners(), emptyList(), aligned = image)
        val empty = view(picture(emptyList()))
        proof.baseline(empty)
        proof.landed(view(picture(spots)))
        val edge = picture(emptyList())
        // A low contrast strip near the bottom edge is accepted in this direction
        // but the reference must not then permanently lock out the next clear.
        for (y in 548..569) edge.rgb.fill(114, (640*y + 300)*3, (640*y + 340)*3)
        assertTrue(proof.check(view(edge), spots).accepted)
        proof.cleared()
        proof.landed(view(picture(spots)))
        assertTrue(proof.check(empty, spots).accepted)
        assertFalse(proof.check(view(picture(spots.take(1))), spots).accepted)
    }

    @Test fun repeatedRejectedBlanksOfferHelpWithoutAdvancing() {
        val v = Visit()
        repeat(10) { assertTrue(v.look().isEmpty()) }
        assertTrue(v.tracker.needsClearHelp)
        assertEquals(3, v.tracker.darts)
        v.marks = spots
        v.look()
        assertFalse(v.tracker.needsClearHelp)
        v.marks = emptyList()
        repeat(8) { v.look() }
        assertTrue(v.tracker.needsClearHelp)
        v.tracker.markBoardEmpty()
        assertFalse(v.tracker.needsClearHelp)
    }

    @Test fun movedCameraNeedsThreeFreshLooksAndTheNextVisitCanScore() {
        val v = Visit(spots.take(2))
        v.tracker.markBoardEmpty()
        val empty = picture(emptyList())
        repeat(5) { v.look(empty) }
        v.marks = v.darts
        repeat(6) { v.look() }
        assertEquals(2, v.tracker.darts)
        v.shift = 160.0
        v.marks = emptyList()
        v.tracker.rescan()
        for (y in 305..330) empty.rgb.fill(125, (640*y + 582)*3, (640*y + 592)*3)
        for (i in 1..16) {
            assertTrue(v.look(empty).isEmpty())
            if (v.tracker.checkingRemoval) break
        }
        assertTrue(v.tracker.checkingRemoval)
        assertTrue(v.look(empty).isEmpty())
        v.tracker.interruptVideo()
        assertTrue(v.look(empty).isEmpty())
        assertTrue(v.look(empty).isEmpty())
        assertEquals(0, v.look(empty).filterIsInstance<TrackerEvent.DartsRemoved>().single().remaining)
        assertEquals(0, v.tracker.darts)
        v.marks = spots.takeLast(1)
        val next = picture(v.marks)
        val events = List(6) { v.look(next) }.flatten()
        assertEquals(1, events.filterIsInstance<TrackerEvent.DartLanded>().size)
        assertEquals(1, v.tracker.darts)
    }

    @Test fun shiftedRimRequiresARealMoveAndLocalRemovalOfEveryContact() {
        val proof = VisitProof()
        fun view(image: ColorFrame, dx: Double = 0.0) =
            FrameDetections(corners().map { Point(it.x + dx, it.y) }, emptyList(), aligned = image)
        proof.baseline(view(picture(emptyList())))
        proof.landed(view(picture(spots)))
        fun rim(visible: List<Point>): ColorFrame {
            val scene = picture(visible)
            for (y in 305..330) scene.rgb.fill(125, (640*y + 582)*3, (640*y + 592)*3)
            return scene
        }
        val empty = rim(emptyList())
        assertFalse(proof.check(view(empty), spots).accepted)
        assertFalse(proof.check(view(rim(spots.take(1)), 160.0), spots).accepted)
        assertFalse(proof.check(view(empty, 160.0), spots + Point(-60.0, -50.0)).accepted)
        assertFalse(proof.check(view(empty, 160.0), spots + Point(0.0, -179.0)).accepted)
        val clear = proof.check(view(empty, 160.0), spots)
        assertTrue(clear.relocated)
        assertTrue(clear.accepted)
        proof.cleared()
        proof.landed(view(rim(spots), 160.0))
        val next = proof.check(view(empty, 160.0), spots)
        assertTrue(next.accepted)
        assertFalse(next.relocated)
    }

    private fun corners() = BoardGeometry.MODEL_CALIBRATION_POINTS.map(::pixel)
}
