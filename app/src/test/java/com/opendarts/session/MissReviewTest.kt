package com.opendarts.session

import com.opendarts.game.model.DartHit
import com.opendarts.game.x01.InOut
import com.opendarts.game.x01.X01Config
import com.opendarts.game.x01.X01Game
import com.opendarts.geometry.BoardGeometry
import com.opendarts.geometry.Point
import com.opendarts.geometry.Homography
import com.opendarts.vision.TrackerEvent
import com.opendarts.vision.ml.ColorFrame
import com.opendarts.vision.ml.FrameDetections
import com.opendarts.vision.ml.ScoreRecheck
import com.opendarts.vision.ml.ScoreReview
import com.opendarts.vision.ml.MlDartTracker
import com.opendarts.vision.ml.MlTrackerConfig
import org.junit.Assert.*
import org.junit.Test

class MissReviewTest {
    private val d4 = DartHit.double(4)
    private val spot = BoardGeometry.centreOf(d4)
    private val miss = Point(spot.x * 171 / 166, spot.y * 171 / 166)
    private val proposal = ScoreReview(100L, miss, spot, 1900, automatic = true, videoFrames = 12)
    private fun session(config: X01Config = X01Config()) = GameSession().also {
        it.start(GameSetup(input = InputMode.CAMERA, x01 = config))
    }
    private fun GameSession.cameraMiss() =
        throwDart(DartHit.MISS, fromCamera = true, spot = miss, firstSeenMillis = 100L)

    @Test fun thirdDartCorrectionUpdatesTotalAndVisitBandWithoutAnotherThrow() {
        val s = session()
        val from = Point(0.0, 161.0)
        val to = Point(0.0, 165.0)
        val correction = ScoreReview(900, from, to, 2100, automatic = true, videoFrames = 14)
        val g = s.game as X01Game
        repeat(2) { s.throwDart(DartHit.single(15)) }
        assertEquals(GameSession.CameraDecision.SCORED, s.acceptAutoTip(DartHit.single(20), from, 900))
        assertTrue(g.turnOver)
        assertEquals(451, g.gameState.players.first().remaining)
        assertTrue(s.applyScoreReview(correction, true, 2200))
        val updated = g.gameState.players.first()
        assertEquals(431, updated.remaining)
        assertEquals(3, updated.totalDarts)
        assertEquals(1, updated.sixtyPlus)
        assertEquals(1, s.cameraReport.totals().changed)
        assertEquals(to, s.spotOf(2))
        assertTrue(s.restoreScore(correction))
        assertEquals(451, g.gameState.players.first().remaining)
        assertEquals(0, g.gameState.players.first().sixtyPlus)
        assertEquals(from, s.spotOf(2))
        assertFalse(s.applyScoreReview(correction, true, 2300))
    }

    @Test fun correctionUsesPreThrowBalanceAndCannotChangeTheOutcome() {
        val from = Point(0.0, 161.0)
        val correction = ScoreReview(900, from, Point(0.0, 165.0), 2100, true, 12)
        for (start in listOf(18, 38, 40, 41, 42)) {
            val s = session(X01Config(startingScore = start))
            s.acceptAutoTip(DartHit.single(20), from, 900)
            assertEquals(start == 42, s.applyScoreReview(correction, true, 2200))
        }
    }

    @Test fun aLaterThrowOrPlayerEditPermanentlyCancelsAutomaticReview() {
        val from = Point(120.0, -20.0)
        val review = ScoreReview(900, from, Point(120.0, -16.0), 2100, true, 12)
        for (i in 0..3) {
            val s = session()
            s.acceptAutoTip(DartHit.single(10), from, 900)
            assertTrue(s.canReviewScore(review, true, 2150))
            when (i) {
                0 -> { s.editDart(0, DartHit.single(2)); s.editDart(0, DartHit.single(10)) }
                1 -> s.throwDart(DartHit.single(5))
                2 -> s.undo()
                3 -> s.dartsPulled()
            }
            assertFalse(s.applyScoreReview(review, true, 2200))
        }
    }

    @Test fun trackerAndScorecardCountTheCorrectedDartOnceAndAcceptTheNextThrow() {
        val s = session()
        val check = ScoreRecheck()
        val corners = listOf(Point(268.0, 66.0), Point(384.0, 421.0), Point(112.0, 296.0), Point(525.0, 190.0))
        val board = Homography.fromFourPoints(BoardGeometry.MODEL_CALIBRATION_POINTS, corners)
        val pixels = ByteArray(640 * 480 * 3)
        var detections = FrameDetections.NOTHING
        val tracker = MlDartTracker({ _, _ -> detections }, MlTrackerConfig.EXPERIMENTAL.copy(
            auto3 = true, videoRecovery = true, fusion = true, verifyPulls = true))
        val landed = mutableListOf<DartHit>()
        var time = 10000L
        fun impact(point: Point) {
            val p = board.apply(point)
            for (row in p.y.toInt()-12..p.y.toInt()+12) {
                val at = (640 * row + p.x.toInt() - 12) * 3
                pixels.fill(110, at, at + 72)
            }
        }
        fun look(vararg tips: Point) {
            time += 400L
            val frame = ColorFrame(640, 480, pixels.copyOf())
            detections = FrameDetections(corners, tips.map { board.apply(it) }, List(tips.size) { .91f }, aligned = frame)
            val events = tracker.process(frame, time)
            val review = check.observe(time, events, tracker.remembered(), detections, tracker.boardToPixel,
                !tracker.cameraMoved && !tracker.handInWay, false, tracker.hasPendingDart, tracker.cornerUncertaintyMm) { _, _ -> 4 }
            for (event in events) {
                assertTrue(event is TrackerEvent.DartLanded)
                event as TrackerEvent.DartLanded
                landed += event.hit
                s.throwDart(event.hit, fromCamera = true, spot = event.board, firstSeenMillis = event.firstSeenMillis)
            }
            if (review?.automatic == true) {
                assertTrue(s.applyScoreReview(review, true, time))
                assertTrue(tracker.moveReviewedTip(review.from, review.to))
                assertFalse(tracker.moveReviewedTip(review.from, review.to))
                assertEquals(review.to, tracker.remembered().last().board)
            }
        }
        repeat(3) { look() }
        impact(miss)
        repeat(3) { look(miss) }
        assertEquals(listOf(DartHit.MISS), s.game!!.turnHits)
        repeat(5) { look(spot) }
        assertEquals(listOf(d4), s.game!!.turnHits)
        assertEquals(493, (s.game as X01Game).gameState.players.first().remaining)
        assertEquals(1, tracker.darts)
        val next = BoardGeometry.centreOf(DartHit.single(20))
        impact(next)
        repeat(3) { look(spot, next) }
        assertEquals(listOf(DartHit.MISS, DartHit.single(20)), landed)
        assertEquals(listOf(d4, DartHit.single(20)), s.game!!.turnHits)
        assertEquals(2, tracker.darts)
        assertNull(s.reversibleReview)
    }

    @Test fun replacesOnlyTheOriginalCameraThrowOnce() {
        val s = session()
        s.cameraMiss()
        assertTrue(s.applyScoreReview(proposal, true, 2200))
        assertEquals(listOf(d4), s.game!!.turnHits)
        assertEquals(spot, s.spotOf(0))
        val player = (s.game as X01Game).gameState.players.first()
        assertEquals(493, player.remaining)
        assertEquals(1, player.totalDarts)
        assertFalse(s.applyScoreReview(proposal, false, 2200))
        assertTrue(s.editDart(0, DartHit.MISS))
        assertFalse(s.applyScoreReview(proposal, true, 2200))
    }

    @Test fun revertKeepsOneThrowAndCannotCrossAnotherThrow() {
        val s = session()
        s.cameraMiss()
        assertTrue(s.applyScoreReview(proposal, true, 2200))
        assertTrue(s.restoreScore(proposal))
        assertEquals(listOf(DartHit.MISS), s.game!!.turnHits)
        assertEquals(501, (s.game as X01Game).gameState.players.first().remaining)
        assertEquals(miss, s.spotOf(0))
        assertFalse(s.applyScoreReview(proposal, true, 2300))
        val next = session()
        next.cameraMiss()
        assertTrue(next.applyScoreReview(proposal, true, 2200))
        next.throwDart(DartHit.single(20))
        assertFalse(next.restoreScore(proposal))
    }

    @Test fun abortAfterAnEditUndoNextThrowOrSwitchEvenIfTheSpotIsReused() {
        for (action in 0..5) {
            val s = session()
            s.cameraMiss()
            when (action) {
                0 -> s.editDart(0, DartHit.MISS)
                1 -> s.cancelScoreReview()
                2 -> s.undo()
                3 -> s.throwDart(DartHit.single(1))
                4 -> s.dartsPulled()
                5 -> { s.editDart(0, d4); s.editDart(0, DartHit.MISS) }
            }
            assertFalse(s.applyScoreReview(proposal, true, 2000))
            assertFalse(s.applyScoreReview(proposal, false, 2000))
        }
    }

    @Test fun rejectStaleDifferentOrManualThrows() {
        val s = session()
        s.throwDart(DartHit.MISS, spot = miss)
        assertFalse(s.applyScoreReview(proposal, true, 2000))
        s.cameraMiss()
        assertFalse(s.applyScoreReview(proposal.copy(firstSeenMillis = 120), false, 2000))
        assertFalse(s.applyScoreReview(proposal.copy(from = Point(0.0, 180.0)), true, 2000))
        assertFalse(s.applyScoreReview(proposal, false, 4000))
        assertFalse(s.applyScoreReview(proposal.copy(automatic = false), true, 2000))
        assertTrue(s.applyScoreReview(proposal.copy(automatic = false), false, 2000))
    }

    @Test fun checkoutBustDoubleInAndIncompleteVideoRequireExplicitApproval() {
        for (score in listOf(6, 8, 9)) {
            val s = session(X01Config(startingScore = score))
            s.cameraMiss()
            assertFalse(s.applyScoreReview(proposal, true, 2100))
            assertTrue(s.applyScoreReview(proposal, false, 2100))
        }
        val opening = session(X01Config(inMode = InOut.DOUBLE))
        opening.cameraMiss()
        assertFalse(opening.applyScoreReview(proposal, true, 2100))
        val last = session()
        repeat(2) { last.throwDart(DartHit.single(1)) }
        last.cameraMiss()
        assertFalse(last.applyScoreReview(proposal.copy(videoFrames = 0), true, 2100))
        assertTrue(last.applyScoreReview(proposal, false, 2100))
        assertEquals(3, last.game!!.turnHits.size)
    }
}
