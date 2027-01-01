package com.opendarts.session

import com.opendarts.game.model.DartHit
import com.opendarts.game.model.Multiplier
import com.opendarts.geometry.Point
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraBullOffTest {
    private val bull = DartHit(25, Multiplier.DOUBLE)
    private val setup = GameSetup(playerNames = listOf("Ann", "Bo"), input = InputMode.CAMERA)

    private fun session(): GameSession = GameSession().also { check(it.start(setup)); it.beginBullOff() }

    private fun GameSession.throwAt(x: Double, y: Double) { throwDart(bull, fromCamera = true, spot = Point(x, y)) }

    @Test fun eachDartIsTakenOutBeforeTheNextPlayerThrowsAndTheClosestStarts() {
        val s = session()
        s.throwAt(9.0, 0.0)
        assertTrue(s.bullOffWait)
        s.dartsPulled()
        assertFalse(s.bullOffWait)
        s.throwAt(2.0, 1.0)
        assertEquals(1, s.bullOff!!.winner)
        assertNotNull(s.bullOff)
        s.dartsPulled()
        assertNull(s.bullOff)
        assertEquals("Bo", s.game!!.currentPlayer.name)
    }

    @Test fun aDartThrownWhileTheLastOneIsStillInTheBoardIsNotCounted() {
        val s = session()
        s.throwAt(9.0, 0.0)
        s.throwAt(2.0, 1.0)
        assertEquals(setOf(0), s.bullOff!!.tosses.keys)
        s.dartsPulled()
        s.throwAt(2.0, 1.0)
        assertEquals(setOf(0, 1), s.bullOff!!.tosses.keys)
    }

    @Test fun theGameDoesNotStartUntilTheLastDartIsOut() {
        val s = session()
        s.throwAt(9.0, 0.0)
        s.dartsPulled()
        s.throwAt(2.0, 0.0)
        assertEquals(1, s.bullOff!!.winner)
        assertNotNull(s.bullOff)
    }

    @Test fun theDartOutButtonWorksWhenTheCameraMissedTheRemoval() {
        val s = session()
        s.throwAt(9.0, 0.0)
        s.bullOffDartOut()
        assertFalse(s.bullOffWait)
        s.throwAt(2.0, 0.0)
        s.bullOffDartOut()
        assertNull(s.bullOff)
        assertEquals("Bo", s.game!!.currentPlayer.name)
    }

    @Test fun keyedDartsAndTurnButtonsDoNothingDuringTheBullOff() {
        val s = session()
        s.throwDart(bull)
        s.nextPlayer()
        s.undo()
        assertEquals(0, s.bullOff!!.tosses.size)
        assertEquals("Ann", s.game!!.currentPlayer.name)
    }

    @Test fun startingTheGameMakesTheCameraForgetADartStillInTheBoard() {
        val s = session()
        val forgotten = mutableListOf<Point>()
        s.onForget = { forgotten += it }
        s.throwAt(9.0, 0.0)
        s.dartsPulled()
        s.throwAt(2.0, 1.0)
        s.bullOffStart(forget = true)
        assertEquals(2, forgotten.size)
        assertNull(s.bullOff)
        assertEquals("Bo", s.game!!.currentPlayer.name)
    }

    @Test fun takingBackTheDartLetsThePlayerThrowAgain() {
        val s = session()
        s.throwAt(9.0, 0.0)
        s.bullOffUndo()
        assertFalse(s.bullOffWait)
        s.throwAt(3.0, 0.0)
        assertEquals(1, s.bullOff!!.tosses.size)
    }

    @Test fun onlyAnAcceptedTossGetsAMarkerAndDistance() {
        val s = session()
        val first = Point(-78.89, 46.72)
        val second = Point(-53.39, 28.59)
        assertEquals(GameSession.CameraDecision.BULL_OFF, s.acceptAutoTip(bull, first, 100))
        assertEquals(GameSession.CameraDecision.REJECTED, s.acceptAutoTip(bull, second, 200))
        assertEquals(first, s.bullOffSpot)
        assertEquals(91.68, s.bullOff!!.tosses.getValue(0).distance!!, .02)
        assertEquals(1, s.bullOff!!.next)
        assertTrue(s.game!!.turnHits.isEmpty())
        s.dartsPulled()
        assertNull(s.bullOffSpot)
        assertEquals(GameSession.CameraDecision.BULL_OFF, s.acceptAutoTip(bull, second, 300))
        assertEquals(60.56, s.bullOff!!.tosses.getValue(1).distance!!, .02)
        assertEquals(GameSession.CameraDecision.REJECTED, s.acceptAutoTip(bull, first, 400))
        assertEquals(second, s.bullOffSpot)
        s.dartsPulled()
        assertNull(s.bullOffSpot)
        assertNull(s.bullOff)
        assertTrue(s.game!!.turnHits.isEmpty())
    }

    @Test fun missingOrNonFiniteCoordinatesCannotLeaveABlankDistance() {
        val s = session()
        s.throwDart(bull, fromCamera = true, spot = null)
        for (invalid in listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)) {
            assertEquals(GameSession.CameraDecision.REJECTED, s.acceptAutoTip(bull, Point(10.0, invalid), null))
        }
        assertFalse(s.bullOffWait)
        assertNull(s.bullOffSpot)
        assertEquals(0, s.bullOff!!.next)
    }

    @Test fun manualClearOnlyResetsOnceAndAllowsTheSameSpotInATieBreak() {
        val s = session()
        var clears = 0
        s.onBullOffClear = { clears++ }
        s.throwAt(4.0, 3.0)
        s.bullOffDartOut()
        s.bullOffDartOut()
        assertEquals(1, clears)
        s.throwAt(4.0, 3.0)
        assertTrue(s.bullOff!!.tied)
        s.bullOffAgain()
        assertTrue(s.bullOffWait)
        assertNull(s.bullOffSpot)
        assertEquals(GameSession.CameraDecision.REJECTED, s.acceptAutoTip(bull, Point(4.0, 3.0), null))
        s.bullOffDartOut()
        assertEquals(2, clears)
        s.throwAt(4.0, 3.0)
        assertEquals(2, s.bullOff!!.round)
        assertEquals(1, s.bullOff!!.next)
    }

    @Test fun deletingAnEarlierDartKeepsTheCurrentReadingAndItsRemovalGate() {
        val s = session()
        var retired = 0
        s.onManualHandover = { retired++ }
        s.throwAt(10.0, 0.0)
        s.dartsPulled()
        s.throwAt(5.0, 0.0)
        s.bullOffDelete(0)
        s.bullOffDelete(0)
        s.bullOffDelete(-1)
        assertEquals(0, retired)
        assertEquals(0, s.bullOff!!.next)
        assertNull(s.bullOff!!.winner)
        assertEquals(Point(5.0, 0.0), s.bullOffSpot)
        assertTrue(s.bullOffWait)
        s.dartsPulled()
        s.throwAt(1.0, 0.0)
        assertEquals(0, s.bullOff!!.winner)
        s.bullOffDelete(0)
        assertEquals(1, retired)
        assertFalse(s.bullOffWait)
        assertNull(s.bullOffSpot)
        assertEquals(setOf(1), s.bullOff!!.tosses.keys)
        s.throwAt(12.0, 0.0)
        s.dartsPulled()
        assertEquals("Bo", s.game!!.currentPlayer.name)
    }

    @Test fun movementUpdatesOnlyTheActiveTossEvenWhenTwoThrowsNearlyCoincide() {
        val s = session()
        s.throwAt(5.0, 0.0)
        s.dartsPulled()
        s.dartMoved(Point(5.0, 0.0), bull, Point(1.0, 0.0))
        assertEquals(5.0, s.bullOff!!.tosses.getValue(0).distance!!, 0.0)
        s.throwAt(6.0, 0.0)
        s.dartMoved(Point(5.2, 0.0), bull, Point(3.0, 0.0))
        assertEquals(Point(3.0, 0.0), s.bullOffSpot)
        assertEquals(5.0, s.bullOff!!.tosses.getValue(0).distance!!, 0.0)
        assertEquals(1, s.bullOff!!.winner)
    }

    @Test fun botCannotBeDeletedOrReceiveACameraReading() {
        val s = GameSession().also { it.start(setup.copy(playerNames = listOf("Ann", "Bot Club"), botLevel = 60)); it.beginBullOff() }
        s.throwAt(20.0, 0.0)
        s.dartsPulled()
        assertEquals(GameSession.CameraDecision.REJECTED, s.acceptAutoTip(bull, Point(5.0, 0.0), null))
        assertNull(s.bullOffSpot)
        s.bullOffBot()
        val bot = s.bullOff!!.tosses.getValue(1)
        s.bullOffDelete(1)
        s.bullOffDelete(0)
        assertEquals(mapOf(1 to bot), s.bullOff!!.tosses)
        assertEquals(0, s.bullOff!!.next)
    }

    @Test fun aRematchStartsStraightAway() {
        val s = session()
        s.throwAt(9.0, 0.0)
        s.dartsPulled()
        s.throwAt(2.0, 1.0)
        s.bullOffStart(forget = false)
        s.rematch()
        assertNull(s.bullOff)
    }

    @Test fun theBotThrowsItsOwnDartOnceTheHumansIsOut() {
        val s = GameSession().also { it.start(setup.copy(playerNames = listOf("Ann", "Bot Club"), botLevel = 60)); it.beginBullOff() }
        s.throwAt(30.0, 0.0)
        s.bullOffBot()
        assertEquals(1, s.bullOff!!.tosses.size)
        s.dartsPulled()
        s.bullOffBot()
        assertEquals(2, s.bullOff!!.tosses.size)
    }
}
