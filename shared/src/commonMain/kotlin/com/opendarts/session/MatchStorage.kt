package com.opendarts.session

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.opendarts.platform.KeyValueStore
import com.opendarts.platform.Platform
import com.opendarts.platform.SerialWorker
import com.opendarts.platform.currentTimeMillis
import com.opendarts.platform.postMain
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi

/** One stored game: the encoded record plus what the cloud backup needs to know about it. */
data class StoredMatch(val id: Long, val payload: String, val updated: Long, val deleted: Boolean, val dirty: Boolean)

/**
 * Where the finished games are kept on the phone (SQLite on Android). A deleted game stays as an empty "tombstone" until the cloud
 * backup has heard about it, so deletes and renames reach other phones. [StoredMatch.dirty] means "changed here, not backed up yet".
 */
interface MatchStorage {
    /** Every game that has not been deleted, newest first. */
    fun live(): List<StoredMatch>

    fun get(id: Long): StoredMatch?

    /** Changes waiting to be backed up, oldest first. */
    fun dirty(limit: Int): List<StoredMatch>

    fun dirtyCount(): Int

    /** Applies local changes in one go. [writes] replace games, [deletes] turn the games into tombstones. */
    fun write(writes: List<Pair<Long, String>>, deletes: Collection<Long>, now: Long)

    /** The backup took these changes: they are clean unless the game changed again while it was being sent. */
    fun markClean(sent: List<StoredMatch>)

    /** Takes a game from the backup if it is newer than ours. Returns whether anything changed. */
    fun applyRemote(remote: StoredMatch): Boolean

    /** Puts games in that were kept elsewhere before this storage existed. Existing games win. */
    fun importMissing(records: List<MatchRecord>, now: Long)
}

/**
 * Games kept in memory, starting from [initial]. [onChange] is told after every change, so a platform can save the games
 * (see [persistentMatchStorage]); without it the games are lost when the app closes.
 */
@OptIn(ExperimentalAtomicApi::class)
class InMemoryMatchStorage(initial: Collection<StoredMatch> = emptyList(), private val onChange: () -> Unit = {}) : MatchStorage {
    private val rows = AtomicReference<Map<Long, StoredMatch>>(initial.associateBy { it.id })

    /** Every row, deleted ones included, for saving. */
    fun snapshot(): List<StoredMatch> = rows.load().values.toList()

    private fun update(change: (Map<Long, StoredMatch>) -> Map<Long, StoredMatch>) {
        while (true) {
            val before = rows.load()
            if (rows.compareAndSet(before, change(before))) break
        }
        onChange()
    }

    override fun live() = rows.load().values.filter { !it.deleted }.sortedByDescending { it.id }
    override fun get(id: Long) = rows.load()[id]
    override fun dirty(limit: Int) = rows.load().values.filter { it.dirty }.sortedBy { it.updated }.take(limit)
    override fun dirtyCount() = rows.load().values.count { it.dirty }

    override fun write(writes: List<Pair<Long, String>>, deletes: Collection<Long>, now: Long) = update { before ->
        val next = before.toMutableMap()
        for ((id, payload) in writes) next[id] = StoredMatch(id, payload, now, deleted = false, dirty = true)
        for (id in deletes) next[id] = StoredMatch(id, "", now, deleted = true, dirty = true)
        next
    }

    override fun markClean(sent: List<StoredMatch>) = update { before ->
        val next = before.toMutableMap()
        for (r in sent) next[r.id]?.let { if (it.updated == r.updated) next[r.id] = it.copy(dirty = false) }
        next.filterValues { !(it.deleted && !it.dirty) }
    }

    override fun applyRemote(remote: StoredMatch): Boolean {
        var changed = false
        update { before ->
            val local = before[remote.id]
            changed = local == null || local.updated < remote.updated
            when {
                !changed -> before
                remote.deleted -> before - remote.id
                else -> before + (remote.id to remote.copy(dirty = false))
            }
        }
        return changed
    }

    override fun importMissing(records: List<MatchRecord>, now: Long) = update { before ->
        val next = before.toMutableMap()
        for (r in records) if (next[r.id] == null) next[r.id] = StoredMatch(r.id, HistoryCodec.encode(r), now, deleted = false, dirty = true)
        next
    }
}

/**
 * The games in memory, kept in step with the storage. Reads never touch the disk; writes land in memory at once and reach
 * the storage on a background thread, so the screens never wait. One of these exists per app.
 */
class HistoryCore private constructor(private val platform: Platform) {
    val db: MatchStorage = platform.matches
    private val io = SerialWorker()

    var records by mutableStateOf<List<MatchRecord>>(emptyList())
        private set

    /** Called after games changed here, so the backup can follow. */
    var onChanged: () -> Unit = {}

    init {
        importOldStore()
        records = decode(db.live())
    }

    private fun decode(rows: List<StoredMatch>) = rows.mapNotNull { HistoryCodec.decode(it.payload) }

    /** Games saved by earlier versions in the app's preferences move into the storage once. */
    private fun importOldStore() {
        val prefs: KeyValueStore = platform.store("history")
        val old = prefs.getString("records") ?: return
        db.importMissing(old.lines().mapNotNull { HistoryCodec.decode(it) }, currentTimeMillis())
        prefs.remove("records")
    }

    fun add(record: MatchRecord) = apply(listOf(record) + records.filter { it.id != record.id })

    fun remove(id: Long) = apply(records.filter { it.id != id })

    fun clear() = apply(emptyList())

    fun replaceAll(next: List<MatchRecord>) = apply(next.sortedByDescending { it.id })

    private fun apply(next: List<MatchRecord>) {
        val before = records.associateBy { it.id }
        val after = next.associateBy { it.id }
        val writes = next.filter { before[it.id] != it }.map { it.id to HistoryCodec.encode(it) }
        val deletes = before.keys - after.keys
        if (writes.isEmpty() && deletes.isEmpty()) return
        records = next
        val now = currentTimeMillis()
        io.execute { db.write(writes, deletes, now); postMain { onChanged() } }
    }

    /** Runs [work] on the storage thread. */
    fun background(work: () -> Unit) { io.execute(work) }

    /** Re-reads the storage after the backup brought games in, on the main thread. */
    fun reload() {
        io.execute { val fresh = decode(db.live()); postMain { records = fresh } }
    }

    companion object {
        private var shared: HistoryCore? = null

        fun of(platform: Platform): HistoryCore {
            val current = shared
            if (current != null && current.platform === platform) return current
            return HistoryCore(platform).also { shared = it }
        }
    }
}
