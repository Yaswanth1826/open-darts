package com.opendarts.session

import com.opendarts.platform.PercentCodec
import com.opendarts.platform.SerialWorker

/** A text file the platform can read and replace as a whole. */
interface TextFile {
    fun read(): String?

    fun write(text: String)
}

/**
 * The games as one text file, a line per game: id, updated, deleted, dirty, payload (percent-encoded so it holds no tab or newline).
 * Used on iOS, where the games are small enough to be saved whole after every change.
 */
object MatchSnapshot {
    fun encode(rows: Collection<StoredMatch>): String = rows.sortedBy { it.id }.joinToString("\n") { r ->
        listOf(r.id, r.updated, if (r.deleted) 1 else 0, if (r.dirty) 1 else 0, PercentCodec.encode(r.payload)).joinToString("\t")
    }

    /** Lines that cannot be read are skipped, so one damaged line never loses the other games. */
    fun decode(text: String): List<StoredMatch> = text.lineSequence().mapNotNull { line ->
        val f = line.split('\t')
        if (f.size != 5) return@mapNotNull null
        runCatching {
            StoredMatch(f[0].toLong(), PercentCodec.decode(f[4]), f[1].toLong(), deleted = f[2] == "1", dirty = f[3] == "1")
        }.getOrNull()
    }.toList()
}

/**
 * Games kept in memory and saved to [file] after every change. The save runs through [save] (a background thread by default) and
 * always writes the newest state, so a burst of changes may be saved as one.
 */
fun persistentMatchStorage(file: TextFile, save: (() -> Unit) -> Unit = SerialWorker().let { worker -> { task -> worker.execute(task) } }): MatchStorage {
    lateinit var storage: InMemoryMatchStorage
    storage = InMemoryMatchStorage(MatchSnapshot.decode(file.read().orEmpty())) {
        save { runCatching { file.write(MatchSnapshot.encode(storage.snapshot())) } }
    }
    return storage
}
