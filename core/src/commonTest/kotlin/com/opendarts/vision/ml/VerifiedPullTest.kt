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

    private val highMiss = Point(43.3, 199.2)
    private val faceDarts = listOf(Point(0.0, 92.5), Point(2.3, 73.1))

    @Test fun aDistantMissAtTheCameraEdgeMustStopMovingBeforeScoring() {
        val miss = Point(-38.2, -209.3)
        val frame = picture(listOf(miss))
        var marks = emptyList<Point>()
        var fresh = true
        var time = 0L
        fun camera(p: Point) = pixel(p).let { Point(it.x, it.y + 24) }
        val tracker = MlDartTracker({ view, _ ->
            FrameDetections(BoardGeometry.MODEL_CALIBRATION_POINTS.map(::camera),
                marks.map(::camera), fresh = fresh, aligned = view)
        }, MlTrackerConfig.VERIFIED)
        fun look(p: Point?, ms: Long = 300): List<TrackerEvent> {
            time += ms
            marks = listOfNotNull(p)
            return tracker.process(if (p == null) picture(emptyList()) else frame, time)
        }
        repeat(4) { assertTrue(look(null).isEmpty()) }
        // A hand carries the shaft out of view after two similar readings.
        repeat(2) { assertTrue(look(miss).isEmpty()) }
        assertTrue(look(Point(-58.3, -204.8)).isEmpty())
        repeat(3) { assertTrue(look(null).isEmpty()) }
        assertEquals(0, tracker.darts)
        assertTrue(look(miss).isEmpty())
        assertTrue(look(miss, 120).isEmpty())
        assertTrue(look(miss, 120).isEmpty())
        fresh = false
        assertTrue(look(miss).isEmpty())
        fresh = true
        assertTrue(look(miss).single() is TrackerEvent.DartLanded)
        repeat(5) { assertTrue(look(miss).isEmpty()) }
        assertEquals(1, tracker.darts)
    }

    private fun cropped(visible: List<Point> = emptyList()): ColorFrame =
        picture(visible).also { it.rgb.fill(114, 0, 640*64*3) }

    @Test fun onlyACompleteVisitCanRetireOneFarMissWhenTheOriginalCropReturns() {
        fun view(image: ColorFrame, shift: Double = 0.0) =
            FrameDetections(corners().map { Point(it.x, it.y + shift) }, emptyList(), aligned = image)
        val proof = VisitProof()
        val all = faceDarts + highMiss
        val empty = view(cropped())
        val full = view(picture(all), 75.0)
        proof.landed(full)
        assertFalse(proof.check(empty, all).accepted)
        proof.baseline(empty)
        proof.landed(view(picture(all)))
        assertFalse(proof.check(empty, all).accepted)
        proof.landed(full)
        for (one in faceDarts) {
            assertFalse(proof.check(view(cropped(listOf(one))), all).accepted)
            assertFalse(proof.check(empty, listOf(one, highMiss)).accepted)
        }
        assertFalse(proof.check(view(cropped(listOf(spots.first()))), all).accepted)
        assertFalse(proof.check(view(cropped(), 30.0), all).accepted)
        assertFalse(proof.check(empty, faceDarts + Point(0.0, 187.0)).accepted)
        assertFalse(proof.check(empty, listOf(faceDarts.first(), Point(1.0, 91.0), highMiss)).accepted)
        assertFalse(proof.check(empty, listOf(faceDarts.first(), Point(80.0, -50.0), highMiss)).accepted)
        val result = proof.check(empty, all)
        assertTrue(result.accepted)
        assertEquals(VisitProof.Method.CROPPED_MISS, result.method)
        assertEquals(highMiss, result.retainedMiss?.board)
        assertFalse(proof.check(empty, all, allowCroppedMiss = false).accepted)
    }

    @Test fun aCroppedMissCannotScoreAgainAfterRestartUntilTheSpotIsVisibleAndEmpty() {
        val v = Visit(faceDarts + highMiss)
        v.tracker.markBoardEmpty()
        val blank = cropped()
        repeat(5) { v.look(blank) }
        v.marks = faceDarts
        val pair = cropped(faceDarts)
        repeat(8) { v.look(pair) }
        assertEquals(2, v.tracker.darts)
        v.shift = 75.0
        v.marks = v.darts
        repeat(12) { v.look() }
        assertEquals(3, v.tracker.darts)
        v.shift = 0.0
        v.marks = emptyList()
        val partial = cropped(faceDarts.take(1))
        repeat(15) { assertTrue(v.look(partial).isEmpty()) }
        repeat(2) { assertTrue(v.look(blank).isEmpty()) }
        v.tracker.interruptVideo()
        repeat(2) { assertTrue(v.look(blank).isEmpty()) }
        assertEquals(0, v.look(blank).filterIsInstance<TrackerEvent.DartsRemoved>().single().remaining)
        repeat(18) { assertTrue(v.look(blank).isEmpty()) }
        val memory = v.tracker.memory()
        assertNotNull(memory.croppedMiss)
        val next = Visit()
        next.tracker.restore(memory)
        next.marks = spots.take(1)
        val nextDart = cropped(next.marks)
        assertEquals(1, List(6) { next.look(nextDart) }.flatten().filterIsInstance<TrackerEvent.DartLanded>().size)
        assertEquals(1, next.tracker.darts)

        val resumed = Visit()
        resumed.tracker.restore(memory)
        resumed.marks = listOf(highMiss)
        val returned = picture(resumed.marks)
        repeat(12) { assertTrue(resumed.look(returned).isEmpty()) }
        resumed.marks = emptyList()
        repeat(5) { assertTrue(resumed.look(returned).isEmpty()) }
        assertNotNull(resumed.tracker.memory().croppedMiss)
        val clear = picture(emptyList())
        assertTrue(resumed.look(clear).isEmpty())
        resumed.tracker.interruptVideo()
        assertTrue(resumed.look(clear).isEmpty())
        assertNotNull(resumed.tracker.memory().croppedMiss)
        assertTrue(resumed.look(clear).isEmpty())
        assertNull(resumed.tracker.memory().croppedMiss)
        resumed.marks = listOf(highMiss)
        assertTrue(List(8) { resumed.look(returned) }.flatten().single() is TrackerEvent.DartLanded)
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

    @Test fun repeatedRejectedBlanksRequestNewMeasurementsWithoutAdvancing() {
        val v = Visit()
        assertTrue(v.look().isEmpty())
        assertFalse(v.tracker.remeasureBoard)
        assertTrue(v.look().isEmpty())
        assertTrue(v.tracker.remeasureBoard)
        repeat(9) {
            assertTrue(v.look().isEmpty())
            assertFalse(v.tracker.remeasureBoard)
        }
        assertTrue(v.look().isEmpty())
        assertTrue(v.tracker.remeasureBoard)
        assertEquals(3, v.tracker.darts)
        v.marks = spots
        v.look()
        assertFalse(v.tracker.remeasureBoard)
        v.marks = emptyList()
        repeat(2) { v.look() }
        assertTrue(v.tracker.remeasureBoard)
        val empty = picture(emptyList())
        assertTrue(v.look(empty).isEmpty())
        assertFalse(v.tracker.remeasureBoard)
        assertEquals(0, v.look(empty).filterIsInstance<TrackerEvent.DartsRemoved>().single().remaining)
    }

    @Test fun recreatedCameraCanVerifyAPullDuringPauseButMustStartFreshChecks() {
        val before = Visit()
        val empty = picture(emptyList())
        before.tracker.markBoardEmpty()
        repeat(4) { before.look(empty) }
        before.marks = spots
        repeat(5) { before.look() }
        before.marks = emptyList()
        assertTrue(before.look(empty).isEmpty())
        val memory = before.tracker.memory()
        before.tracker.markBoardEmpty()

        for (partial in listOf(false, true)) {
            val after = Visit()
            after.tracker.restore(memory)
            if (partial) {
                val retained = picture(spots.take(1))
                repeat(10) { assertTrue(after.look(retained).isEmpty()) }
            }
            assertEquals(3, after.tracker.darts)
            assertTrue(after.look(empty).isEmpty())
            val events = List(6) { after.look(empty) }.flatten()
            assertEquals(0, events.filterIsInstance<TrackerEvent.DartsRemoved>().single().remaining)
            after.marks = spots.take(1)
            val next = picture(after.marks)
            assertEquals(1, List(6) { after.look(next) }.flatten().filterIsInstance<TrackerEvent.DartLanded>().size)
        }
        val retired = Visit()
        retired.tracker.restore(memory.retired())
        assertEquals(0, retired.tracker.darts)
        retired.marks = spots
        repeat(4) { assertTrue(retired.look().isEmpty()) }
    }

    @Test fun nextDoesNotCarryScoresAcrossPlayersOrRescoreTheSameDarts() {
        val v = Visit(spots.take(2))
        repeat(2) { v.look() }
        assertTrue(v.tracker.remeasureBoard)
        v.tracker.manualHandover()
        assertFalse(v.tracker.remeasureBoard)
        assertEquals(0, v.tracker.darts)
        assertTrue(v.tracker.remembered().all { it.ignored })
        v.marks = v.darts
        repeat(4) { assertTrue(v.look().isEmpty()) }
        v.marks = spots.takeLast(1)
        val next = picture(v.marks)
        val events = List(6) { v.look(next) }.flatten()
        assertEquals(1, events.filterIsInstance<TrackerEvent.DartLanded>().size)
        assertEquals(1, v.tracker.darts)
        v.marks = emptyList()
        val blank = picture(emptyList())
        val clears = List(5) { v.look(blank) }.flatten()
        assertEquals(0, clears.filterIsInstance<TrackerEvent.DartsRemoved>().single().remaining)
    }

    @Test fun verifiedPullAfterNextReleasesTheSameTargetWithoutAnotherPlayerChange() {
        val old = spots.take(1)
        val v = Visit(old)
        v.tracker.manualHandover()
        repeat(5) { assertTrue(v.look().isEmpty()) }
        assertTrue(v.tracker.remembered().single().ignored)
        val empty = picture(emptyList())
        repeat(3) { assertTrue(v.look(empty).isEmpty()) }
        assertTrue(v.tracker.remembered().isEmpty())
        v.marks = old
        val next = List(5) { v.look() }.flatten()
        assertTrue(next.single() is TrackerEvent.DartLanded)
        assertEquals(1, v.tracker.darts)
    }

    @Test fun anEditAndBriefBoardLossKeepTheEmptyImageForTheSameViewOnly() {
        val proof = VisitProof()
        fun view(image: ColorFrame, dx: Double = 0.0) =
            FrameDetections(corners().map { Point(it.x + dx, it.y) }, emptyList(), aligned = image)
        val blank = picture(emptyList())
        for (shift in listOf(0.0, 100.0)) {
            proof.reset()
            proof.baseline(view(blank))
            proof.landed(view(picture(spots.take(1))))
            proof.lostView()
            proof.landed(view(picture(spots), shift))
            val check = proof.check(view(blank, shift), spots)
            assertEquals(shift == 0.0, check.remaining != null)
            assertFalse(proof.check(view(picture(spots.take(1)), shift), spots).accepted)
        }
    }

    // At 320x320 each thin rim dart contributes only six pixels to the broad check.
    private fun thin(darts: List<Point>): ColorFrame {
        val frame = picture(emptyList())
        for (p in darts) {
            val centre = pixel(p)
            val x = centre.x.toInt() / 2 * 2
            val y = centre.y.toInt() / 2 * 2
            for (row in y until y+4) {
                val i = (row * 640 + x) * 3
                frame.rgb.fill(125, i, i+18)
            }
        }
        return frame
    }

    @Test fun thinRimPullNeedsThreeIndependentChecksAndEveryContactMustDisappear() {
        val misses = listOf(Point(0.0, 177.0), Point(178.0, 0.0), Point(-177.0, 0.0))
        val v = Visit(misses)
        v.tracker.markBoardEmpty()
        val empty = picture(emptyList())
        repeat(4) { v.look(empty) }
        v.marks = misses
        val full = thin(misses)
        repeat(10) { v.look(full) }
        assertEquals(3, v.tracker.darts)
        v.marks = emptyList()
        val retained = thin(misses.take(1))
        repeat(10) { assertTrue(v.look(retained).isEmpty()) }
        assertTrue(v.look(empty).isEmpty())
        assertFalse(v.tracker.remeasureBoard)
        v.fresh = false
        assertTrue(v.look(empty).isEmpty())
        v.fresh = true
        repeat(2) { assertTrue(v.look(empty).isEmpty()) }
        v.tracker.interruptVideo()
        repeat(2) { assertTrue(v.look(empty).isEmpty()) }
        assertEquals(0, v.look(empty).filterIsInstance<TrackerEvent.DartsRemoved>().single().remaining)
        assertTrue(v.look(empty).isEmpty())
    }

    @Test fun alternatingThinAndOrdinaryEvidenceRequiresThreeFreshViews() {
        val rim = listOf(Point(0.0, 177.0))
        val v = Visit(rim)
        val empty = thin(emptyList())
        val full = thin(rim)
        val dim = thin(emptyList())
        // Four faint samples near the shaft fluctuate across the broad threshold.
        for (frame in listOf(full, dim)) for (row in 80 until 84) {
            val i = (row * 640 + 320) * 3
            frame.rgb.fill(38, i, i+12)
        }
        fun view(image: ColorFrame) = FrameDetections(corners(), emptyList(), aligned = image)
        val proof = VisitProof()
        proof.baseline(view(empty))
        proof.landed(view(full))
        assertEquals(VisitProof.Method.BOARD, proof.check(view(empty), rim).method)
        assertEquals(VisitProof.Method.CONTACT, proof.check(view(dim), rim).method)
        v.tracker.markBoardEmpty()
        repeat(4) { v.look(empty) }
        v.marks = rim
        repeat(10) { v.look(full) }
        v.marks = emptyList()
        assertTrue(v.look(empty).isEmpty())
        assertTrue(v.look(dim).isEmpty())
        assertEquals(0, v.look(empty).filterIsInstance<TrackerEvent.DartsRemoved>().single().remaining)
    }

    @Test fun noContactRecoveryOnClippingMotionUnrelatedChangesOrMissingReference() {
        val p = Point(-23.8, 173.8)
        val proof = VisitProof()
        fun view(frame: ColorFrame, dx: Double = 0.0) =
            FrameDetections(corners().map { Point(it.x + dx, it.y) }, emptyList(), aligned = frame)
        val blank = view(thin(emptyList()))
        val full = view(thin(listOf(p)))
        proof.landed(full)
        assertFalse(proof.check(blank, listOf(p)).accepted)
        proof.baseline(blank)
        proof.landed(full)
        assertFalse(proof.check(full, listOf(p)).accepted)
        assertFalse(proof.check(view(thin(emptyList()), 30.0), listOf(p)).accepted)
        assertFalse(proof.check(blank, listOf(Point(100.0, 150.0))).accepted)
        val clipped = thin(emptyList())
        val tip = pixel(p)
        for (y in tip.y.toInt()-10..tip.y.toInt()+10) {
            val i = (y*640 + tip.x.toInt()-10)*3
            clipped.rgb.fill(114, i, i+60)
        }
        assertFalse(proof.check(view(clipped), listOf(p)).accepted)
        assertEquals(VisitProof.Method.CONTACT, proof.check(blank, listOf(p)).method)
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

    @Test fun newlyVisibleNumbersAfterANudgeCannotHideADartOrAChangedRim() {
        fun view(image: ColorFrame, shift: Double) =
            FrameDetections(corners().map { Point(it.x, it.y + shift) }, emptyList(), aligned = image)
        fun scene(darts: List<Point>, shade: Int, top: Int = 48): ColorFrame {
            val image = picture(darts)
            for (y in top until top+12) image.rgb.fill(shade.toByte(), (640*y + 300)*3, (640*y + 340)*3)
            return image
        }
        val proof = VisitProof()
        val baseline = picture(emptyList())
        for (y in 0 until 68) baseline.rgb.fill(114, (640*y + 280)*3, (640*y + 360)*3)
        proof.baseline(view(baseline, 0.0))
        proof.landed(view(scene(spots, 200), 30.0))
        val clear = view(scene(emptyList(), 200), 32.0)
        assertFalse(proof.check(view(scene(spots.take(1), 200), 32.0), spots).accepted)
        assertFalse(proof.check(view(scene(emptyList(), 40), 32.0), spots).accepted)
        assertFalse(proof.check(view(scene(emptyList(), 200, 74), 32.0), spots).accepted)
        assertFalse(proof.check(view(scene(emptyList(), 200), 45.0), spots).accepted)
        assertFalse(proof.check(clear, spots + Point(-60.0, -50.0)).accepted)
        assertFalse(proof.check(clear, spots + Point(0.0, 177.0)).accepted)
        val result = proof.check(clear, spots)
        assertTrue(result.accepted)
        assertEquals(VisitProof.Method.RELOCATED, result.method)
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
        assertEquals(VisitProof.Method.RELOCATED, clear.method)
        assertTrue(clear.accepted)
        proof.cleared()
        proof.landed(view(rim(spots), 160.0))
        val next = proof.check(view(empty, 160.0), spots)
        assertTrue(next.accepted)
        assertEquals(VisitProof.Method.BOARD, next.method)
    }

    @Test fun bullOffKeepsOneContactUntilVerifiedPullThenRestoresNormalVisits() {
        var seen = emptyList<Point>()
        val tracker = MlDartTracker({ view, _ ->
            FrameDetections(corners(), seen.map(::pixel), seen.map { if (it == spots[0]) .85f else .94f }, aligned = view)
        }, MlTrackerConfig.VERIFIED)
        tracker.bullOff = true
        var now = 0L
        fun run(visible: List<Point>, reported: List<Point> = visible, frames: Int = 6): List<TrackerEvent> {
            seen = reported
            val frame = picture(visible)
            return List(frames) { now += 250; tracker.process(frame, now) }.flatten()
        }
        run(emptyList())
        val first = run(spots.take(2)).filterIsInstance<TrackerEvent.DartLanded>().single()
        assertTrue(first.board.x < 0)
        assertTrue(run(spots).isEmpty())
        assertTrue(run(spots.take(1), emptyList()).isEmpty())
        assertEquals(1, tracker.darts)
        assertEquals(0, run(emptyList()).filterIsInstance<TrackerEvent.DartsRemoved>().single().remaining)
        tracker.bullOff = false
        assertEquals(3, run(spots).filterIsInstance<TrackerEvent.DartLanded>().size)
    }

    @Test fun bullOffWithoutEmptyReferenceNeedsThreeClearViewsAndRestartsAfterInterruption() {
        val v = Visit(spots.take(1))
        v.tracker.bullOff = true
        val blank = picture(emptyList())
        repeat(5) { assertTrue(v.look().isEmpty()) }
        repeat(2) { assertTrue(v.look(blank).isEmpty()) }
        v.tracker.interruptVideo()
        repeat(2) { assertTrue(v.look(blank).isEmpty()) }
        assertEquals(0, v.look(blank).filterIsInstance<TrackerEvent.DartsRemoved>().single().remaining)
    }

    @Test fun bullOffCanUseThinTipByAWireOnlyWithLocalLossAndNoNewObject() {
        val proof = VisitProof()
        val p = Point(0.0, 0.0)
        fun view(image: ColorFrame, shift: Double = 0.0) =
            FrameDetections(corners().map { Point(it.x + shift, it.y) }, emptyList(), aligned = image)
        fun frame(dart: Boolean, extra: Boolean = false): ColorFrame {
            val f = picture(if (extra) spots.take(1) else emptyList())
            for (row in 308..332) {
                val i = (row * 640 + 320) * 3
                f.rgb.fill(125, i + 12, i + 15) // wire, two samples away from the narrow tip
                if (dart) f.rgb.fill(125, i, i + 3)
                if (dart) f.rgb.fill(125, i + 120, i + 174) // flight
            }
            return f
        }
        val occupied = frame(true)
        proof.landed(view(occupied), bullOff = true)
        fun cleared(image: ColorFrame, shift: Double = 0.0, point: Point = p) =
            proof.check(view(image, shift), listOf(point), allowCroppedMiss = false, bullOff = true).accepted
        val empty = frame(false)
        assertFalse(proof.check(view(empty), listOf(p)).accepted)
        assertTrue(cleared(empty))
        assertFalse(cleared(occupied))
        assertFalse(cleared(empty, shift = 50.0))
        assertFalse(cleared(empty, point = spots[1]))
        assertFalse(cleared(frame(false, extra = true)))
        assertFalse(cleared(picture(emptyList(), hand = true)))
    }

    @Test fun smallNudgeBeforeBullOffDartPreservesCalibratedEmptyView() {
        val proof = VisitProof()
        fun view(frame: ColorFrame, shift: Double) =
            FrameDetections(corners().map { Point(it.x + shift, it.y) }, emptyList(), aligned = frame)
        val empty = picture(emptyList())
        for (shift in listOf(9.0, 80.0)) {
            proof.reset()
            proof.baseline(view(empty, 0.0))
            proof.lostView()
            proof.landed(view(picture(spots.take(1)), shift), bullOff = true)
            assertEquals(shift == 9.0, proof.snapshot().empty != null)
        }
    }

    private fun corners() = BoardGeometry.MODEL_CALIBRATION_POINTS.map(::pixel)
}
