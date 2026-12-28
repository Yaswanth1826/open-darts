package com.opendarts.session

import com.opendarts.game.model.DartHit
import com.opendarts.game.x01.X01Config
import com.opendarts.game.x01.X01Game
import org.junit.Assert.*
import org.junit.Test

class CameraReportTest {
    private val a = DartHit.single(20)
    private val b = DartHit.single(5)
    private fun session() = GameSession().also {
        it.start(GameSetup(playerNames = listOf("Ann", "Bo"), input = InputMode.CAMERA))
    }

    @Test fun onlyPlayerCorrectionsToAcceptedDartsCount() {
        val s = session()
        s.throwDart(a, fromCamera = true, firstSeenMillis = System.currentTimeMillis() - 300)
        s.throwDart(b, fromCamera = true)
        s.editDart(0, b)
        s.editDart(0, DartHit.treble(5))
        s.editDart(1, null)
        s.dartBehind(1, 0)
        s.handOver()
        val r = s.cameraReport.totals()
        assertEquals(1, r.detected)
        assertEquals(1, r.changed)
        assertEquals(1, r.removed)
        assertEquals(1, r.added)
        assertTrue(r.delays.single() >= 300)
        s.goBack()
        s.editDart(0, a)
        s.editDart(1, null)
        assertEquals(0, s.cameraReport.totals().changed)
        assertEquals(0, s.cameraReport.totals().added)
        assertEquals(1, s.cameraReport.totals().removed)
    }

    @Test fun autoMissesUndoAndKeypadAreNotPhantomsOrMissedDetections() {
        val s = session()
        s.throwDart(a, fromCamera = true)
        s.undo()
        s.throwDart(b, fromCamera = true)
        s.handOver()
        s.switchInput(InputMode.MANUAL)
        s.throwDart(a)
        s.editDart(0, b)
        s.editDart(0, null)
        assertEquals(CameraReport.Totals(1, 0, 0, 0, emptyList()), s.cameraReport.totals())
        s.restartMatch()
        assertEquals(0, s.cameraReport.totals().detected)
    }

    @Test fun correctingAPaddedMissReturnsToTheRightPlayerAndUpdatesTheCaller() {
        val s = session()
        val said = arrayListOf<String>()
        s.onVisit = { said.add(it) }
        s.throwDart(a, fromCamera = true)
        s.dartsPulled()
        s.correctPrevious(s.revision, 1, b)
        assertEquals("Bo", s.game!!.currentPlayer.name)
        assertEquals(listOf("20", "25"), said)
        assertEquals(1, s.cameraReport.totals().added)
        val old = s.revision
        s.throwDart(a, fromCamera = true)
        s.correctPrevious(old, 0, b)
        assertEquals(listOf(a), s.game!!.turnHits)
        assertEquals(476, (s.game as X01Game).gameState.players.first().remaining)
    }

    @Test fun editingAnEarlyBustCanReopenThePreviousPlayersTurn() {
        val s = session()
        s.start(s.setup.copy(x01 = X01Config(40)))
        repeat(2) { s.throwDart(a, fromCamera = true) }
        s.dartsPulled()
        s.correctPrevious(s.revision, 1, b)
        assertEquals("Ann", s.game!!.currentPlayer.name)
        assertEquals(1, s.game!!.dartsLeftInTurn)
    }

    @Test fun pairedReportsUseCorrectedVisitsAndMatchRepeatedScoresOnlyOnce() {
        val s = session()
        fun seen(hit: DartHit) = CameraReport.Observation(hit, 200)
        s.cameraReport.compare(listOf(seen(a), seen(a), seen(b)), listOf(seen(b), seen(a)))
        for (hit in listOf(a, a, b)) s.throwDart(hit, fromCamera = true)
        s.throwDart(b, fromCamera = true) // ignored fourth dart
        assertEquals(3, s.cameraReport.totals().detected)
        assertNull(s.cameraReport.comparison(false))
        s.dartsPulled()
        s.correctPrevious(s.revision, 0, b)
        val report = s.cameraReport.comparison(false)!!
        assertEquals(1, report.visits)
        assertEquals(2, report.standard.exact)
        assertEquals(1, report.standard.wrong)
        assertEquals(2, report.candidate.exact)
        assertEquals(1, report.candidate.missing)
        s.correctPrevious(s.revision, 1, DartHit.MISS)
        assertEquals(1, s.cameraReport.comparison(false)!!.standard.extra)
    }

    @Test fun failureDoesNotTurnAnIncompleteComparisonIntoMisses() {
        val s = session()
        s.cameraReport.compare(emptyList(), emptyList())
        s.throwDart(a, fromCamera = true)
        s.cameraReport.comparisonFailed("stopped")
        s.nextPlayer()
        assertNull(s.cameraReport.comparison(false))
        assertEquals(1, s.cameraReport.totals().detected)
        assertNull(emptyList<Long>().percentile(0.9))
        assertEquals(90L, (10L..100L step 10).toList().reversed().percentile(0.9))
    }
}
