package com.opendarts.session

import com.opendarts.ui.home.backupLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class X01InsightsTest {
    private fun game(id: Long, points: Int, darts: Int, won: Boolean = false, kind: GameKind = GameKind.X01, name: String = "Ann", bot: Boolean = false) =
        MatchRecord(id, kind, "501", InputMode.CAMERA, 3, listOf(MatchPlayer(name, won, darts = darts, points = points, bot = bot, legs = if (won) 1 else 0, hundredPlus = 1)))

    @Test
    fun pointsAreOldestFirstAndSkipTinyGamesAndOtherKinds() {
        val records = listOf(game(3, 300, 30), game(2, 10, 3), game(1, 200, 30), game(0, 90, 30, kind = GameKind.CRICKET))
        assertEquals(listOf(1L, 3L), records.x01Points("Ann").map { it.id })
        assertEquals(emptyList<X01Point>(), records.x01Points("Zed"))
    }

    @Test
    fun averageDeltaAndBestFollowTheGames() {
        val i = X01Insights(listOf(game(1, 150, 30), game(2, 150, 30), game(3, 300, 30), game(4, 300, 30)).x01Points(null))
        assertEquals(4, i.games)
        assertEquals(22.5, i.average, 0.001)
        assertEquals(30.0, i.bestAverage, 0.001)
        assertEquals(15.0, i.delta!!, 0.001)
        assertNull(X01Insights(listOf(game(1, 150, 30)).x01Points(null)).delta)
    }

    @Test
    fun botsAreNotCounted() {
        val records = listOf(game(1, 300, 30, bot = true), game(2, 150, 30))
        assertEquals(1, records.x01Points(null).size)
    }

    @Test
    fun periodAndKindNarrowTheList() {
        val records = (10L downTo 1L).map { game(it, 100, 30, kind = if (it % 2 == 0L) GameKind.X01 else GameKind.CRICKET) }
        assertEquals(10, records.filtered(StatsKind.ALL, StatsPeriod.LAST_10).size)
        assertEquals(5, records.filtered(StatsKind.X01, StatsPeriod.ALL).size)
        assertEquals(listOf(10L, 8L), records.filtered(StatsKind.X01, StatsPeriod.ALL).take(2).map { it.id })
        assertEquals(5, records.filtered(StatsKind.OTHER, StatsPeriod.LAST_30).size)
    }

    @Test
    fun theCoachNamesTheWeakestDoubleOnlyWithEnoughTries() {
        val i = X01Insights(listOf(game(1, 150, 30), game(2, 150, 30)).x01Points(null))
        assertNull(coachTip(listOf(DoubleFigure(16, 2, 0)), i))
        assertNotNull(coachTip(listOf(DoubleFigure(16, 10, 1), DoubleFigure(20, 10, 6)), i)?.takeIf { "D16" in it })
    }

    @Test
    fun theBackupLineSaysWhatIsHappening() {
        assertEquals("Sign in", backupLine(false, SyncState.IDLE, 0, 0).action)
        assertEquals("Backing up\u2026", backupLine(true, SyncState.SYNCING, 2, 0).title)
        assertEquals("Retry", backupLine(true, SyncState.FAILED, 2, 0).action)
        assertEquals("2 waiting to back up", backupLine(true, SyncState.IDLE, 2, 0).title)
        assertEquals("Backed up", backupLine(true, SyncState.DONE, 0, 1_000, now = 5_000).title)
    }
}
