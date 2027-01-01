package com.opendarts.session

import com.opendarts.game.model.DartHit
import com.opendarts.game.x01.InOut
import com.opendarts.game.x01.X01Config
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HistoryTest {
    private class Memory : MatchHistory {
        val records = ArrayList<MatchRecord>()
        override fun all(): List<MatchRecord> = records.toList()
        override fun add(record: MatchRecord) { records.removeAll { it.id == record.id }; records.add(0, record) }
        override fun remove(id: Long) { records.removeAll { it.id == id } }
        override fun clear() = records.clear()
    }

    private val setup = GameSetup(playerNames = listOf("Ann & Bo", "C|y,;"), x01 = X01Config(40, InOut.STRAIGHT, InOut.DOUBLE), input = InputMode.MANUAL)

    private fun record(id: Long, vararg names: String) = MatchRecord(id, GameKind.X01, "501", InputMode.CAMERA, 3, names.mapIndexed { i, n -> MatchPlayer(n, i == 0, darts = 3, points = 60) })

    @Test
    fun deletingAPlayerRemovesTheirFiguresAndTheGamesWithNobodyElse() {
        val book = Memory()
        listOf(record(1, "Ann"), record(2, "Ann", "Bo"), record(3, "Bo")).forEach(book::add)
        book.deletePlayer("Ann")
        assertEquals(listOf(3L, 2L), book.records.map { it.id })
        assertEquals(listOf("Bo"), book.records.flatMap { r -> r.players.map { it.name } }.distinct())
        assertEquals(listOf("Bo"), book.all().playerStats().map { it.name })
    }

    @Test
    fun renamingAPlayerKeepsTheirGamesAndMergesWithAnExistingName() {
        val book = Memory()
        listOf(record(1, "Ann"), record(2, "Ann", "Cy"), record(3, "Bo")).forEach(book::add)
        book.renamePlayer("Ann", "Anna")
        assertEquals(setOf("Anna", "Bo", "Cy"), book.all().playerStats().map { it.name }.toSet())
        assertEquals(2, book.all().playerStats().first { it.name == "Anna" }.games)
        book.renamePlayer("Anna", "Bo")
        assertEquals(setOf("Bo", "Cy"), book.all().playerStats().map { it.name }.toSet())
        assertEquals(3, book.all().playerStats().first { it.name == "Bo" }.games)
        assertEquals(listOf(3L, 2L, 1L), book.records.map { it.id })
    }

    private fun finished(book: Memory): GameSession {
        val s = GameSession().also { it.history = book; it.start(setup) }
        s.throwDart(DartHit.single(20)); s.throwDart(DartHit.single(1)); s.throwDart(DartHit.single(1))
        s.nextPlayer()
        s.throwDart(DartHit.double(20))
        return s
    }

    @Test
    fun aFinishedGameIsRecordedOnceWithTheFiguresOfEachPlayer() {
        val book = Memory()
        val s = finished(book)
        assertTrue(s.game!!.isFinished)
        assertEquals(1, book.records.size)
        val r = book.records.single()
        assertEquals(GameKind.X01, r.kind)
        assertEquals(listOf("Ann & Bo", "C|y,;"), r.players.map { it.name })
        assertEquals(listOf("C|y,;"), r.winners.map { it.name })
        assertEquals(3, r.players[0].darts)
        assertEquals(22, r.players[0].points)
        assertEquals(40, r.players[1].points)
        assertEquals(100, r.players[1].checkoutPercent)
        s.undo(); s.throwDart(DartHit.double(20))
        assertEquals(1, book.records.size)
    }

    @Test
    fun correctionsAndUndoUpdateStatsEvenWhenTheTurnIsReopened() {
        val book = Memory()
        val s = GameSession().also { it.history = book; it.start(setup) }
        repeat(3) { s.throwDart(DartHit.single(5)) }
        s.editDart(2, null)
        assertEquals(10, book.records.single().players.first().points)
        s.editDart(0, DartHit.single(10))
        assertEquals(15, book.records.single().players.first().points)
        s.undo()
        assertEquals(10, book.records.single().players.first().points)
        s.editDart(0, null)
        assertTrue(book.records.isEmpty())
    }

    @Test
    fun anUndoneWinBecomesAnUnfinishedGameInTheHistoryAndIsFinishedAgainByTheNextDart() {
        val book = Memory()
        val s = finished(book)
        s.undo()
        assertEquals(1, book.records.size)
        assertTrue(!book.records.single().finished)
        assertTrue(book.records.single().winners.isEmpty())
        s.throwDart(DartHit.double(20))
        assertEquals(1, book.records.size)
        assertTrue(book.records.single().finished)
    }

    @Test
    fun aGameThatIsNotFinishedStillCountsAndARematchIsAGameOfItsOwn() {
        val book = Memory()
        val s = GameSession().also { it.history = book; it.start(setup) }
        s.throwDart(DartHit.single(20))
        assertEquals(20, book.records.single().players[0].points)
        assertTrue(!book.records.single().finished)
        s.leave()
        Thread.sleep(3)
        val t = finished(book)
        Thread.sleep(3)
        t.rematch()
        t.throwDart(DartHit.double(20))
        assertEquals(3, book.records.size)
    }

    @Test
    fun theBestVisitOfAnUnfinishedGameIsInTheStats() {
        val book = Memory()
        val s = GameSession().also { it.history = book; it.start(GameSetup(playerNames = listOf("Ann"), x01 = X01Config(501, InOut.STRAIGHT, InOut.DOUBLE), input = InputMode.MANUAL)) }
        s.throwDart(DartHit.treble(20)); s.throwDart(DartHit.treble(15)); s.throwDart(DartHit.MISS)
        s.nextPlayer()
        s.throwDart(DartHit.single(1))
        assertEquals(105, book.all().playerStats().single().bestVisit)
    }

    @Test
    fun aRecordSurvivesBeingWrittenAsText() {
        val book = Memory()
        finished(book)
        val r = book.records.single()
        assertEquals(r, HistoryCodec.decode(HistoryCodec.encode(r)))
        assertNull(HistoryCodec.decode("garbage"))
        assertNull(HistoryCodec.decode(""))
    }

    @Test
    fun exclusiveVisitBandsSurviveStorageStatsAndCsvExport() {
        val setup = GameSetup(playerNames = listOf("Ann"), x01 = X01Config(701))
        val game = setup.buildGame()
        val t = DartHit.treble(20)
        val s = DartHit.single(20)
        for (third in listOf(s, DartHit.double(18), t)) {
            listOf(t, t, third).forEach { game.throwDart(it) }
        }
        repeat(3) { game.throwDart(s) }
        listOf(t, s, s).forEach { game.throwDart(it) }
        val record = MatchRecord.of(1, setup, game)
        val encoded = HistoryCodec.encode(record)
        val loaded = requireNotNull(HistoryCodec.decode(encoded))
        assertEquals(record, loaded)
        val expected = Milestones(1, 1, 2, 1, includesOlderGames = false)
        val stats = listOf(loaded).playerStats().single()
        assertEquals(expected, stats.milestones)
        assertEquals(expected, listOf(loaded).milestones("Ann"))
        assertEquals(636, stats.points)
        assertEquals(15, stats.darts)
        val csv = listOf(loaded).toCsv().lines()
        assertEquals(listOf("60plus", "100plus", "140plus", "180s"), csv[0].split(',').subList(11, 15))
        assertEquals(listOf("1", "1", "2", "1"), csv[1].split(',').subList(11, 15))
    }

    @Test
    fun legacyCumulativeCountsAreConvertedOnceAndMissingSixtiesStayUnknown() {
        val old = "1|X01|501|MANUAL|5|Ann,true,15,501,180,4,3,1,1,1,1,1,false,,,340,9,65|true"
        val loaded = requireNotNull(HistoryCodec.decode(old))
        assertEquals(Milestones(null, 1, 2, 1, true), listOf(loaded).milestones(null))
        assertEquals(loaded, HistoryCodec.decode(HistoryCodec.encode(loaded)))
        assertEquals("", listOf(loaded).toCsv().lines()[1].split(',')[11])
        val newer = loaded.copy(id = 2, players = listOf(MatchPlayer("Ann", true, sixtyPlus = 2)))
        val mixed = listOf(newer, loaded)
        assertEquals(Milestones(2, 1, 2, 1, true), mixed.milestones("Ann"))
        assertEquals(mixed.milestones("Ann"), mixed.playerStats().single().milestones)
    }

    @Test
    fun figuresAreAddedUpOverAllGamesAndLongGamesCountForMore() {
        fun record(id: Long, kind: GameKind, vararg p: MatchPlayer) = MatchRecord(id, kind, "x", InputMode.MANUAL, 3, p.toList())
        val records = listOf(
            record(1, GameKind.X01, MatchPlayer("Ann", true, darts = 30, points = 600, bestVisit = 140, oneEighties = 0, finishingDarts = 4, checkoutHits = 1), MatchPlayer("Bo", false, darts = 30, points = 300)),
            record(2, GameKind.X01, MatchPlayer("Ann", false, darts = 3, points = 180, bestVisit = 180, oneEighties = 1, finishingDarts = 0, checkoutHits = 0)),
            record(3, GameKind.CRICKET, MatchPlayer("Bo", true), MatchPlayer("Ann", false)),
        )
        val stats = records.playerStats()
        val ann = stats.first { it.name == "Ann" }
        assertEquals(3, ann.games)
        assertEquals(1, ann.wins)
        assertEquals(2, ann.x01Games)
        assertEquals((600 + 180) * 3.0 / 33, ann.average, 1e-9)
        assertEquals(180, ann.bestVisit)
        assertEquals(1, ann.oneEighties)
        assertEquals(25, ann.checkoutPercent)
        assertEquals(listOf("Ann", "Bo"), stats.map { it.name })
        assertNull(stats.first { it.name == "Bo" }.checkoutPercent)
    }

    @Test
    fun aBotIsListedInTheGameButHasNoFiguresOfItsOwn() {
        val book = Memory()
        val s = GameSession().also { it.history = book; it.start(setup.copy(playerNames = listOf("Ann", "Bot Club"), botLevel = 60)) }
        s.throwDart(DartHit.double(20)); s.throwDart(DartHit.single(20))
        val record = MatchRecord(1, GameKind.X01, "40", InputMode.MANUAL, 2, listOf(MatchPlayer("Ann", true, darts = 33, points = 400), MatchPlayer("Bot Club", false, darts = 33, points = 300, bot = true)))
        assertEquals(listOf("Ann"), listOf(record).playerStats().map { it.name })
        assertEquals(record, HistoryCodec.decode(HistoryCodec.encode(record)))
        assertTrue(HistoryCodec.decode(HistoryCodec.encode(record))!!.players[1].bot)
    }

    @Test
    fun aRecordSavedBeforeBotsExistedStillLoads() {
        val record = MatchRecord(1, GameKind.X01, "501", InputMode.MANUAL, 2, listOf(MatchPlayer("Ann", true, darts = 33, points = 400)))
        val old = HistoryCodec.encode(record).split('|').let { f -> (f.take(5) + f[5].split(';').joinToString(";") { it.split(',').take(12).joinToString(",") }).joinToString("|") }
        assertEquals(record, HistoryCodec.decode(old))
    }

    @Test
    fun theAverageNeedsEnoughDartsToMeanAnything() {
        val few = listOf(MatchRecord(1, GameKind.X01, "501", InputMode.MANUAL, 2, listOf(MatchPlayer("Ann", true, darts = 12, points = 400))))
        assertNull(few.x01Average("Ann"))
        val many = listOf(MatchRecord(1, GameKind.X01, "501", InputMode.MANUAL, 2, listOf(MatchPlayer("Ann", true, darts = 30, points = 520))))
        assertEquals(52, many.x01Average("Ann"))
        assertNull(many.x01Average("Bo"))
    }
}
