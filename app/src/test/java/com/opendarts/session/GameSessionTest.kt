package com.opendarts.session

import com.opendarts.game.model.DartHit
import com.opendarts.game.model.Multiplier
import com.opendarts.geometry.Point
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GameSessionTest {
    private val t20 = DartHit(20, Multiplier.TRIPLE)
    private val s5 = DartHit(5, Multiplier.SINGLE)
    private val spotA = Point(5.0, 100.0)
    private val spotB = Point(-40.0, 20.0)

    private fun session() = GameSession().also { it.start(GameSetup(input = InputMode.CAMERA)) }

    @Test
    fun onlyExplicitNextRetiresTheOldCameraTracksWithoutAPull() {
        val s = session()
        val retired = mutableListOf<Int>()
        s.onManualHandover = { retired += s.game!!.currentPlayerIndex }
        s.throwDart(t20, fromCamera = true, spot = spotA)
        s.handOver()
        assertEquals(1, s.game!!.currentPlayerIndex)
        s.throwDart(s5, fromCamera = true, spot = spotB)
        s.dartsPulled()
        assertEquals(0, s.game!!.currentPlayerIndex)
        assertEquals(listOf(0), retired)
    }

    @Test
    fun anEmptyVisitCannotDeferAPullIntoTheNextThrow() {
        val s = session()
        val player = s.game!!.currentPlayer
        s.cameraDartsRemoved(whileEditing = true)
        assertFalse(s.pullPending)
        s.dartsPulled()
        assertEquals(player, s.game!!.currentPlayer)
        assertTrue(s.game!!.turnHits.isEmpty())
        s.throwDart(t20)
        s.finishCameraEdit()
        assertEquals(listOf(t20), s.game!!.turnHits)
    }

    @Test
    fun pullDuringEditingWaitsForCorrectionAndIsConsumedOnceByTheCameraScreen() {
        val s = session()
        s.throwDart(t20, fromCamera = true, spot = spotA)
        s.throwDart(s5, fromCamera = true, spot = spotB)
        s.cameraDartsRemoved(whileEditing = true)
        assertTrue(s.pullPending)
        assertTrue(s.editDart(1, DartHit.MISS))
        assertEquals(0, s.game!!.currentPlayerIndex)
        s.finishCameraEdit()
        assertFalse(s.pullPending)
        assertEquals(1, s.game!!.currentPlayerIndex)
        assertEquals(DartHit.MISS, s.game!!.previousVisit()!!.second[1])
        assertTrue(s.game!!.turnHits.isEmpty())
        s.throwDart(t20)
        s.finishCameraEdit()
        assertEquals(listOf(t20), s.game!!.turnHits)
    }

    @Test
    fun nextOrRestartCancelsAnyDeferredPull() {
        for (change in listOf(GameSession::handOver, GameSession::restartMatch, GameSession::restartLeg)) {
            val s = GameSession()
            s.start(GameSetup(input = InputMode.CAMERA, x01 = com.opendarts.game.x01.X01Config(501, legsToWin = 2)))
            assertTrue(s.canRestartLeg)
            s.throwDart(t20)
            s.cameraDartsRemoved(whileEditing = true)
            change(s)
            assertFalse(s.pullPending)
            s.throwDart(s5)
            s.finishCameraEdit()
            assertEquals(listOf(s5), s.game!!.turnHits)
        }
    }

    @Test
    fun deletingACameraDartTellsTheCameraToForgetItButAKeyedInDartHasNothingToForget() {
        val s = session()
        val forgotten = ArrayList<Point>()
        s.onForget = { forgotten += it }
        s.throwDart(t20, fromCamera = true, spot = spotA)
        s.throwDart(s5, fromCamera = true, spot = spotB)
        s.throwDart(t20)
        s.editDart(2, null)
        assertTrue(forgotten.isEmpty())
        s.editDart(1, null)
        assertEquals(listOf(spotB), forgotten)
        assertEquals(listOf(t20), s.game!!.turnHits)
    }

    @Test
    fun aDartMovedByAHandKeepsItsPlaceAndTakesTheNewScore() {
        val s = session()
        val from = com.opendarts.geometry.BoardGeometry.centreOf(s5)
        val to = com.opendarts.geometry.BoardGeometry.centreOf(t20)
        s.throwDart(t20, fromCamera = true, spot = spotA)
        s.throwDart(s5, fromCamera = true, spot = from)
        s.dartMoved(from, t20, to)
        assertEquals(listOf(t20, t20), s.game!!.turnHits)
        assertEquals(to, s.spotOf(1))
    }

    @Test
    fun aDartTheCameraSawNowhereNearTheMovedOneIsLeftAlone() {
        val s = session()
        s.throwDart(s5, fromCamera = true, spot = com.opendarts.geometry.BoardGeometry.centreOf(s5))
        s.dartMoved(Point(-100.0, -100.0), t20, Point(0.0, 100.0))
        assertEquals(listOf(s5), s.game!!.turnHits)
    }

    @Test
    fun aDartBehindAnotherScoresTheSameAndKeepsTheOrder() {
        val s = session()
        s.throwDart(t20, fromCamera = true, spot = spotA)
        s.throwDart(s5, fromCamera = true, spot = spotB)
        s.dartBehind(2, 1)
        assertEquals(listOf(t20, s5, s5), s.game!!.turnHits)

        s.editDart(1, null)
        assertEquals(listOf(t20, s5), s.game!!.turnHits)
    }

    @Test
    fun removingTheFrontDartKeepsItsSpotUntilTheHiddenDartIsRemoved() {
        val s = session()
        val forgotten = ArrayList<Point>()
        s.onForget = { forgotten += it }
        s.throwDart(t20, fromCamera = true, spot = spotA)
        s.dartBehind(1, 0)
        s.editDart(0, null)
        assertEquals(spotA, s.spotOf(0))
        assertTrue(forgotten.isEmpty())
        s.editDart(0, null)
        assertEquals(listOf(spotA), forgotten)
    }

    @Test
    fun anEmptySlotAfterABustCannotScoreForTheNextPlayer() {
        val s = bustedPlayerAtTwoDarts()
        s.editDart(2, s5)
        s.dartBehind(2, 0)
        assertEquals(0, s.game!!.currentPlayerIndex)
        assertEquals(listOf(t20, t20), s.game!!.turnHits)
        s.editDart(1, s5)
        s.dartBehind(2, 1)
        assertEquals(listOf(t20, s5, s5), s.game!!.turnHits)
    }

    @Test
    fun aNewTurnForgetsTheSpots() {
        val s = session()
        var forgotten: Point? = null
        s.onForget = { forgotten = it }
        s.throwDart(t20, fromCamera = true, spot = spotA)
        s.nextPlayer()
        s.throwDart(s5)
        s.editDart(0, null)
        assertNull(forgotten)
    }

    private fun bustedPlayerAtTwoDarts(): GameSession {
        val s = GameSession().also { it.start(GameSetup(input = InputMode.CAMERA, x01 = com.opendarts.game.x01.X01Config(101))) }
        s.throwDart(t20, fromCamera = true, spot = spotA)
        s.throwDart(t20, fromCamera = true, spot = spotB)
        return s
    }

    @Test
    fun aDartTheCameraSeesAfterABustIsNotScoredForTheNextPlayer() {
        val s = bustedPlayerAtTwoDarts()
        s.throwDart(s5, fromCamera = true, spot = spotA)
        val g = s.game!!
        assertEquals(0, g.currentPlayerIndex)
        assertEquals(2, g.turnHits.size)
    }

    @Test
    fun afterTheBoardIsClearedTheNextPlayersDartsScoreNormally() {
        val s = bustedPlayerAtTwoDarts()
        s.cameraDartsRemoved()
        s.dartsPulled()
        s.throwDart(s5, fromCamera = true, spot = Point(60.0, -80.0))
        val g = s.game!!
        assertEquals(1, g.currentPlayerIndex)
        assertEquals(listOf(s5), g.turnHits)
    }

    @Test
    fun aDartLeftInTheBoardThatTheCameraSeesAgainAfterTheHandOverIsNotTheNextPlayers() {
        val s = bustedPlayerAtTwoDarts()
        s.dartsPulled()
        s.throwDart(s5, fromCamera = true, spot = spotA)
        assertEquals(emptyList<DartHit>(), s.game!!.turnHits)
    }

    @Test
    fun aBustFlashesBustAndAClearedCalloutIsGone() {
        val s = bustedPlayerAtTwoDarts()
        val c = s.callout!!
        assertEquals("NO SCORE", c.text)
        assertEquals(CalloutKind.BUST, c.kind)
        assertEquals(s.game!!.currentPlayer.name, c.player)
        s.clearCallout(c.id + 1)
        assertEquals(c, s.callout)
        s.clearCallout(c.id)
        assertNull(s.callout)
    }

    @Test
    fun aFinishedVisitFlashesItsTotalAndAHandOverWithNoDartsFlashesNoScore() {
        val s = GameSession().also { it.start(GameSetup(input = InputMode.CAMERA)) }
        repeat(3) { s.throwDart(t20, fromCamera = true, spot = spotA) }
        assertEquals("180", s.callout!!.text)
        assertEquals(CalloutKind.GOOD, s.callout!!.kind)
        s.nextPlayer()
        s.throwDart(s5, fromCamera = true, spot = spotA)
        s.nextPlayer()
        assertEquals("5", s.callout!!.text)
        assertEquals(CalloutKind.PLAIN, s.callout!!.kind)
    }

    @Test
    fun theGameShotIsFlashedAsGood() {
        val s = GameSession().also { it.start(GameSetup(input = InputMode.CAMERA, x01 = com.opendarts.game.x01.X01Config(40))) }
        s.throwDart(DartHit.double(20), fromCamera = true, spot = spotA)
        assertEquals("GAME SHOT", s.callout!!.text)
        assertEquals(CalloutKind.GOOD, s.callout!!.kind)
    }

    @Test
    fun dartsThatNeverShowedOnTheBoardCountAsMissesWhenTheTurnIsHandedOver() {
        val s = GameSession().also { it.start(GameSetup(input = InputMode.CAMERA)) }
        s.throwDart(s5, fromCamera = true, spot = spotA)
        s.dartsPulled()
        val first = (s.game as com.opendarts.game.x01.X01Game).gameState.players[0]
        assertEquals(3, first.totalDarts)
        assertEquals(1, s.game!!.currentPlayerIndex)
        assertEquals("5", s.callout!!.text)
    }

    @Test
    fun threeMissesWithNothingOnTheBoardAreANoScoreVisit() {
        val s = GameSession().also { it.start(GameSetup(input = InputMode.CAMERA)) }
        s.nextPlayer()
        assertEquals("NO SCORE", s.callout!!.text)
        assertEquals(3, (s.game as com.opendarts.game.x01.X01Game).gameState.players[0].totalDarts)
        assertEquals(1, s.game!!.currentPlayerIndex)
    }

    @Test
    fun aBustedVisitIsNotPaddedWithMisses() {
        val s = bustedPlayerAtTwoDarts()
        s.cameraDartsRemoved()
        s.dartsPulled()
        assertEquals(2, (s.game as com.opendarts.game.x01.X01Game).gameState.players[0].totalDarts)
    }

    private fun cameraLegGame() = GameSession().also {
        it.start(GameSetup(input = InputMode.CAMERA, x01 = com.opendarts.game.x01.X01Config(40, legsToWin = 2)))
        it.throwDart(DartHit.double(20), fromCamera = true, spot = spotA)
    }

    @Test
    fun aDartTheCameraSeesAfterALegWonWithFewerThanThreeDartsIsNotScoredInTheNextLeg() {
        val s = cameraLegGame()
        s.throwDart(s5, fromCamera = true, spot = spotB)
        assertEquals(listOf(DartHit.double(20)), s.game!!.turnHits)
        assertEquals(0, s.game!!.currentPlayerIndex)
    }

    @Test
    fun onceTheBoardIsClearedTheNextLegStartsWithTheFirstDartCounted() {
        val s = cameraLegGame()
        s.cameraDartsRemoved()
        s.dartsPulled()
        s.throwDart(s5, fromCamera = true, spot = spotB)
        assertEquals(1, s.game!!.currentPlayerIndex)
        assertEquals(listOf(s5), s.game!!.turnHits)
    }

    @Test
    fun undoingACameraDartTellsTheCameraToForgetItButAKeyedInDartHasNothingToForget() {
        val s = session()
        var forgotten: Point? = null
        s.onForget = { forgotten = it }
        s.throwDart(t20, fromCamera = true, spot = spotA)
        s.throwDart(s5)
        s.undo()
        assertNull(forgotten)
        s.undo()
        assertEquals(spotA, forgotten)
    }

    @Test
    fun undoingAHandOverDoesNotTellTheCameraToForgetAnything() {
        val s = session()
        var told = false
        s.onForget = { told = true }
        s.throwDart(t20, fromCamera = true, spot = spotA)
        s.nextPlayer()
        s.undo()
        assertFalse(told)
    }

    @Test
    fun aKeyedInDartAfterABustStillWorks() {
        val s = bustedPlayerAtTwoDarts()
        s.throwDart(s5)
        assertEquals(1, s.game!!.currentPlayerIndex)
    }
}
