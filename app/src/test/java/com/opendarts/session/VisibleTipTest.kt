package com.opendarts.session

import com.opendarts.game.model.DartHit
import com.opendarts.game.x01.X01Game
import com.opendarts.geometry.BoardGeometry
import com.opendarts.geometry.Point
import com.opendarts.session.GameSession.CameraDecision.*
import com.opendarts.vision.TrackerEvent
import com.opendarts.vision.ml.*
import org.junit.Assert.*
import org.junit.Test

class VisibleTipTest {
    private val front = Point(0.0, 101.0)
    private val back = Point(0.0, 111.0)
    private val other = Point(100.0, 0.0)
    private fun hit(p: Point) = BoardGeometry.hitInPicture(p)
    private fun play() = GameSession().also {
        it.start(GameSetup(playerNames = listOf("Ann", "Bo"), input = InputMode.CAMERA))
    }

    @Test fun exposedPairReachesTheSamePlayerOnceThenAllowsThirdAndHandover() {
        val s = play()
        val g = s.game as X01Game
        val still = ColorFrame(640, 640, ByteArray(640 * 640 * 3))
        fun pixel(p: Point) = Point(320 + p.x * 1.4, 320 - p.y * 1.4)
        val corners = BoardGeometry.MODEL_CALIBRATION_POINTS.map(::pixel)
        var tips = listOf(front)
        val tracker = MlDartTracker({ view, _ ->
            FrameDetections(corners, tips.map(::pixel), tips.map { .93f }, aligned = view)
        }, MlTrackerConfig.VERIFIED)
        var now = 0L
        fun look() {
            now += 300
            for (event in tracker.process(still, now)) {
                assertTrue(event is TrackerEvent.DartLanded)
                event as TrackerEvent.DartLanded
                assertEquals(SCORED, s.acceptAutoTip(event.hit, event.board, event.firstSeenMillis))
            }
        }
        repeat(5) { look() }
        tips = listOf(back, front)
        repeat(3) { look() }
        assertEquals(listOf(hit(front), hit(back)), g.turnHits)
        tips = listOf(back)
        repeat(8) { look() }
        tips = listOf(front, back, other)
        repeat(5) { look() }
        assertEquals(listOf(hit(front), hit(back), hit(other)), g.turnHits)
        assertEquals(0, g.currentPlayerIndex)
        assertEquals(REJECTED, s.acceptAutoTip(hit(other), other, now))
        s.dartsPulled()
        assertEquals(1, g.currentPlayerIndex)
        assertEquals(3, g.gameState.players.first().totalDarts)
    }

    private fun behind(): GameSession = play().also {
        assertEquals(SCORED, it.acceptAutoTip(hit(front), front, 100))
        it.dartBehind(1, 0)
    }

    @Test fun onlyAnIndependentlyVerifiedFirstThrowMayRepeatASpotRightAfterAPull() {
        for (proof in listOf(false, true)) {
            val s = play()
            assertEquals(SCORED, s.acceptAutoTip(hit(front), front, 100))
            s.dartsPulled()
            assertEquals(1, s.game!!.currentPlayerIndex)
            assertEquals(if (proof) SCORED else REJECTED, s.acceptAutoTip(hit(front), front, 600, proof))
            assertEquals(if (proof) 1 else 0, s.game!!.turnHits.size)
            if (proof) assertEquals(REJECTED, s.acceptAutoTip(hit(front), front, 800, true))
        }
    }

    @Test fun explicitlyHiddenDartGetsItsOwnSpotWithoutConsumingTheThirdSlot() {
        val s = behind()
        assertNotEquals(hit(front), hit(back))
        assertEquals(REVEALED, s.acceptAutoTip(hit(back), back, 500))
        assertEquals(listOf(hit(front), hit(front)), s.game!!.turnHits)
        assertEquals(back, s.spotOf(1))
        val proposal = s.revealedDart!!
        assertTrue(s.resolveReveal(proposal, false))
        assertFalse(s.resolveReveal(proposal, true))
        assertEquals(SCORED, s.acceptAutoTip(hit(other), other, 900))
        assertEquals(listOf(hit(front), hit(back), hit(other)), s.game!!.turnHits)
        val forgotten = mutableListOf<Point>()
        s.onForget = { forgotten += it }
        s.editDart(0, null)
        assertEquals(listOf(front), forgotten)
        assertEquals(back, s.spotOf(0))
    }

    @Test fun userMayIdentifySeparateThirdDartAndKeepHiddenScore() {
        val s = behind()
        assertEquals(REVEALED, s.acceptAutoTip(hit(back), back, 500))
        assertTrue(s.resolveReveal(s.revealedDart!!, true))
        assertEquals(listOf(hit(front), hit(front), hit(back)), s.game!!.turnHits)
        assertNull(s.spotOf(1))
        assertEquals(back, s.spotOf(2))
    }

    @Test fun farThrowAndLateRevealInAFullVisitCannotAdvancePlayer() {
        val s = behind()
        assertEquals(SCORED, s.acceptAutoTip(hit(other), other, 600))
        assertEquals(REVEALED, s.acceptAutoTip(hit(back), back, 800))
        val proposal = s.revealedDart!!
        assertFalse(s.resolveReveal(proposal, true))
        assertEquals(0, s.game!!.currentPlayerIndex)
        s.dartsPulled()
        assertFalse(s.resolveReveal(proposal, false))
        assertEquals(1, s.game!!.currentPlayerIndex)
    }

    @Test fun manualEditOrPauseInvalidatesStaleProposals() {
        for (pause in listOf(false, true)) {
            val s = behind()
            s.acceptAutoTip(hit(back), back, 500)
            val proposal = s.revealedDart!!
            if (pause) s.dismissReveal() else s.editDart(1, DartHit.MISS)
            assertFalse(s.resolveReveal(proposal, false))
            assertFalse(s.resolveReveal(proposal, true))
        }
    }
}
