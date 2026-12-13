package com.opendarts.session

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.concurrent.Executors

/** One stored game: the encoded record plus what the cloud backup needs to know about it. */
data class StoredMatch(val id: Long, val payload: String, val updated: Long, val deleted: Boolean, val dirty: Boolean)

/**
 * The finished games, in a SQLite database on the phone. A deleted game stays as an empty "tombstone" until the cloud
 * backup has heard about it, so deletes and renames reach other phones. [dirty] means "changed here, not backed up yet".
 */
class MatchDb(context: Context) : SQLiteOpenHelper(context.applicationContext, "matches.db", null, 1) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE matches (id INTEGER PRIMARY KEY, payload TEXT NOT NULL, updated INTEGER NOT NULL, deleted INTEGER NOT NULL DEFAULT 0, dirty INTEGER NOT NULL DEFAULT 1)")
        db.execSQL("CREATE INDEX matches_dirty ON matches(dirty) WHERE dirty = 1")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {}

    private fun rows(sql: String, vararg args: String): List<StoredMatch> = readableDatabase.rawQuery(sql, args).use { c ->
        buildList { while (c.moveToNext()) add(StoredMatch(c.getLong(0), c.getString(1), c.getLong(2), c.getInt(3) == 1, c.getInt(4) == 1)) }
    }

    /** Every game that has not been deleted, newest first. */
    fun live(): List<StoredMatch> = rows("SELECT id, payload, updated, deleted, dirty FROM matches WHERE deleted = 0 ORDER BY id DESC")

    fun get(id: Long): StoredMatch? = rows("SELECT id, payload, updated, deleted, dirty FROM matches WHERE id = ?", id.toString()).firstOrNull()

    /** Changes waiting to be backed up, oldest first. */
    fun dirty(limit: Int): List<StoredMatch> = rows("SELECT id, payload, updated, deleted, dirty FROM matches WHERE dirty = 1 ORDER BY updated LIMIT $limit")

    fun dirtyCount(): Int = readableDatabase.rawQuery("SELECT COUNT(*) FROM matches WHERE dirty = 1", null).use { it.moveToFirst(); it.getInt(0) }

    private fun put(db: SQLiteDatabase, row: StoredMatch) {
        db.insertWithOnConflict("matches", null, ContentValues().apply {
            put("id", row.id); put("payload", row.payload); put("updated", row.updated); put("deleted", if (row.deleted) 1 else 0); put("dirty", if (row.dirty) 1 else 0)
        }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    /** Applies local changes in one go. [writes] replace games, [deletes] turn the games into tombstones. */
    fun write(writes: List<Pair<Long, String>>, deletes: Collection<Long>, now: Long) = transaction { db ->
        for ((id, payload) in writes) put(db, StoredMatch(id, payload, now, deleted = false, dirty = true))
        for (id in deletes) put(db, StoredMatch(id, "", now, deleted = true, dirty = true))
    }

    /** The backup took these changes: they are clean unless the game changed again while it was being sent. */
    fun markClean(sent: List<StoredMatch>) = transaction { db ->
        for (r in sent) db.execSQL("UPDATE matches SET dirty = 0 WHERE id = ? AND updated = ?", arrayOf(r.id, r.updated))
        // A tombstone the backup holds is no longer needed here.
        db.execSQL("DELETE FROM matches WHERE deleted = 1 AND dirty = 0")
    }

    /** Takes a game from the backup if it is newer than ours. Returns whether anything changed. */
    fun applyRemote(remote: StoredMatch): Boolean {
        val local = get(remote.id)
        if (local != null && local.updated >= remote.updated) return false
        transaction { db -> if (remote.deleted) db.delete("matches", "id = ?", arrayOf(remote.id.toString())) else put(db, remote.copy(dirty = false)) }
        return true
    }

    /** Puts games in that were kept elsewhere before this database existed. Existing games win. */
    fun importMissing(records: List<MatchRecord>, now: Long) = transaction { db ->
        for (r in records) if (get(r.id) == null) put(db, StoredMatch(r.id, HistoryCodec.encode(r), now, deleted = false, dirty = true))
    }

    private fun transaction(body: (SQLiteDatabase) -> Unit) {
        val db = writableDatabase
        db.beginTransaction()
        try { body(db); db.setTransactionSuccessful() } finally { db.endTransaction() }
    }
}

/**
 * The games in memory, kept in step with the database. Reads never touch the disk; writes land in memory at once and reach
 * the database on a background thread, so the screens never wait. One of these exists per app.
 */
class HistoryCore private constructor(context: Context) {
    private val app = context.applicationContext
    val db = MatchDb(app)
    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "matches-db").apply { isDaemon = true } }
    private val main = Handler(Looper.getMainLooper())

    var records by mutableStateOf<List<MatchRecord>>(emptyList())
        private set

    /** Called after games changed here, so the backup can follow. */
    var onChanged: () -> Unit = {}

    init {
        importOldStore()
        records = decode(db.live())
    }

    private fun decode(rows: List<StoredMatch>) = rows.mapNotNull { HistoryCodec.decode(it.payload) }

    /** Games saved by earlier versions in the app's preferences move into the database once. */
    private fun importOldStore() {
        val prefs = app.getSharedPreferences("history", Context.MODE_PRIVATE)
        val old = prefs.getString("records", null) ?: return
        db.importMissing(old.lines().mapNotNull { HistoryCodec.decode(it) }, System.currentTimeMillis())
        prefs.edit().remove("records").apply()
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
        val now = System.currentTimeMillis()
        io.execute { db.write(writes, deletes, now); main.post { onChanged() } }
    }

    /** Runs [work] on the database thread. */
    fun background(work: () -> Unit) { io.execute(work) }

    /** Re-reads the database after the backup brought games in, on the main thread. */
    fun reload() {
        io.execute { val fresh = decode(db.live()); main.post { records = fresh } }
    }

    companion object {
        private var shared: HistoryCore? = null

        @Synchronized
        fun of(context: Context): HistoryCore {
            val app = context.applicationContext
            val current = shared
            if (current != null && current.app === app) return current
            return HistoryCore(app).also { shared = it }
        }
    }
}
