package com.opendarts.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MatchSnapshotTest {
    private class MemoryFile(var text: String? = null) : TextFile {
        override fun read() = text
        override fun write(text: String) { this.text = text }
    }

    @Test
    fun rowsSurviveAnEncodeDecodeRoundTripWhateverTheirPayloadHolds() {
        val rows = listOf(
            StoredMatch(1, "{\"a\":\"tab\\there\",\"b\":\"line\nbreak\",\"c\":\"ünï 🎯 %41\"}", 10, deleted = false, dirty = true),
            StoredMatch(2, "", 20, deleted = true, dirty = false),
        )
        assertEquals(rows, MatchSnapshot.decode(MatchSnapshot.encode(rows)))
    }

    @Test
    fun anEmptyOrDamagedFileLoadsWhatIsReadable() {
        assertTrue(MatchSnapshot.decode("").isEmpty())
        val good = StoredMatch(5, "x", 1, deleted = false, dirty = false)
        val text = "garbage\n1\t2\n" + MatchSnapshot.encode(listOf(good)) + "\nnot-a-number\t1\t0\t0\tp"
        assertEquals(listOf(good), MatchSnapshot.decode(text))
    }

    @Test
    fun everyChangeIsSavedAndComesBackAfterARestart() {
        val file = MemoryFile()
        val first = persistentMatchStorage(file) { it() }
        first.write(listOf(1L to "a", 2L to "b"), emptyList(), now = 10)
        first.write(emptyList(), listOf(1L), now = 20)
        val second = persistentMatchStorage(file) { it() }
        assertEquals(listOf(2L), second.live().map { it.id })
        assertTrue(second.get(1)!!.deleted)
        assertEquals(first.dirtyCount(), second.dirtyCount())
        second.markClean(second.dirty(100))
        assertEquals(0, persistentMatchStorage(file) { it() }.dirtyCount())
    }
}
