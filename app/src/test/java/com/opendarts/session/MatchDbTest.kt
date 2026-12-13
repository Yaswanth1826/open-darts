package com.opendarts.session

import androidx.test.core.app.ApplicationProvider
import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MatchDbTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private fun record(id: Long, name: String = "Ann") =
        MatchRecord(id, GameKind.X01, "501", InputMode.CAMERA, 3, listOf(MatchPlayer(name, true, darts = 9, points = 180)))

    private fun db(): MatchDb { context.deleteDatabase("matches.db"); return MatchDb(context) }

    @Test
    fun gamesComeBackNewestFirstAndDeletesLeaveATombstoneUntilBackedUp() {
        val db = db()
        db.write(listOf(1L to "a", 2L to "b", 3L to "c"), emptyList(), now = 10)
        assertEquals(listOf(3L, 2L, 1L), db.live().map { it.id })
        db.write(emptyList(), listOf(2L), now = 20)
        assertEquals(listOf(3L, 1L), db.live().map { it.id })
        assertTrue(db.get(2)!!.deleted)
        assertEquals(3, db.dirtyCount())
        db.markClean(db.dirty(100))
        assertEquals(0, db.dirtyCount())
        assertNull(db.get(2))
    }

    @Test
    fun aGameChangedWhileBeingSentStaysDirty() {
        val db = db()
        db.write(listOf(1L to "a"), emptyList(), now = 10)
        val sent = db.dirty(100)
        db.write(listOf(1L to "a2"), emptyList(), now = 11)
        db.markClean(sent)
        assertEquals(1, db.dirtyCount())
        assertEquals("a2", db.get(1)!!.payload)
    }

    @Test
    fun aRemoteChangeWinsOnlyWhenNewer() {
        val db = db()
        db.write(listOf(1L to "mine"), emptyList(), now = 50)
        assertFalse(db.applyRemote(StoredMatch(1, "old", 40, deleted = false, dirty = false)))
        assertEquals("mine", db.get(1)!!.payload)
        assertTrue(db.applyRemote(StoredMatch(1, "new", 60, deleted = false, dirty = false)))
        assertEquals("new", db.get(1)!!.payload)
        assertFalse(db.get(1)!!.dirty)
        assertTrue(db.applyRemote(StoredMatch(1, "", 70, deleted = true, dirty = false)))
        assertNull(db.get(1))
        assertTrue(db.applyRemote(StoredMatch(2, "other phone", 5, deleted = false, dirty = false)))
        assertEquals(listOf(2L), db.live().map { it.id })
    }

    @Test
    fun importingKeepsExistingGames() {
        val db = db()
        db.write(listOf(1L to HistoryCodec.encode(record(1, "Kept"))), emptyList(), now = 1)
        db.importMissing(listOf(record(1, "Old"), record(2)), now = 2)
        assertEquals(listOf(2L, 1L), db.live().map { it.id })
        assertEquals("Kept", HistoryCodec.decode(db.get(1)!!.payload)!!.players.first().name)
    }

    @Test
    fun theStoreKeepsEveryGameAndOldPreferencesMoveOverOnce() {
        context.deleteDatabase("matches.db")
        val old = (1L..350L).joinToString("\n") { HistoryCodec.encode(record(it)) }
        context.getSharedPreferences("history", Context.MODE_PRIVATE).edit().putString("records", old).commit()
        val store = HistoryStore(com.opendarts.platform.AndroidPlatform.of(context))
        assertEquals(350, store.all().size)
        assertNull(context.getSharedPreferences("history", Context.MODE_PRIVATE).getString("records", null))
        store.remove(350)
        store.renamePlayer("Ann", "Anna")
        assertEquals(349, store.all().size)
        assertEquals("Anna", store.all().first().players.first().name)
        store.deletePlayer("Anna")
        assertTrue(store.all().isEmpty())
    }
}
