package com.opendarts.session

import com.opendarts.game.model.DartHit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SelectPlayerTest {
    private fun session(vararg names: String) = GameSession().also { it.start(GameSetup(playerNames = names.toList(), input = InputMode.MANUAL)) }

    @Test fun nextHandsTheThrowOver() {
        val s = session("Ann", "Bo", "Cy")
        s.throwDart(DartHit.single(20))
        s.handOver()
        assertEquals("Bo", s.game!!.currentPlayer.name)
    }

    @Test fun backAtTheStartOfATurnReturnsToThePreviousPlayersDarts() {
        val s = session("Ann", "Bo", "Cy")
        s.throwDart(DartHit.single(20)); s.handOver()
        s.goBack()
        assertEquals("Ann", s.game!!.currentPlayer.name)
        // Handing over closes the visit, so the darts not thrown were recorded as misses; they can be corrected.
        assertEquals(DartHit.single(20), s.game!!.turnHits.first())
    }

    @Test fun backIsRefusedOnceADartIsInAndAtTheVeryStart() {
        val s = session("Ann", "Bo", "Cy")
        s.goBack()
        assertEquals("Ann", s.game!!.currentPlayer.name)
        assertTrue(s.game!!.turnHits.isEmpty())
        s.throwDart(DartHit.single(20)); s.handOver()
        s.throwDart(DartHit.single(5))
        s.goBack()
        assertEquals("Bo", s.game!!.currentPlayer.name)
        assertEquals(1, s.game!!.turnHits.size)
    }

    @Test fun withTwoPlayersNextAlwaysHandsOverEvenWhenBackIsPossible() {
        val s = session("Ann", "Bo")
        s.throwDart(DartHit.single(20)); s.handOver()
        assertEquals("Bo", s.game!!.currentPlayer.name)
        // Bo is at the start of a turn and could go back, but NEXT must still move on to Ann.
        s.handOver()
        assertEquals("Ann", s.game!!.currentPlayer.name)
        s.goBack()
        assertEquals("Bo", s.game!!.currentPlayer.name)
        s.handOver()
        assertEquals("Ann", s.game!!.currentPlayer.name)
    }

    @Test fun atTheVeryStartNextWorksButBackDoesNot() {
        val s = session("Ann", "Bo")
        s.goBack()
        assertEquals("Ann", s.game!!.currentPlayer.name)
        s.handOver()
        assertEquals("Bo", s.game!!.currentPlayer.name)
        assertTrue(s.game!!.canGoBack())
    }
}
