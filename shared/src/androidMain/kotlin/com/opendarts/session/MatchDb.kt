package com.opendarts.session

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/**
 * The finished games, in a SQLite database on the phone. A deleted game stays as an empty "tombstone" until the cloud
 * backup has heard about it, so deletes and renames reach other phones. [dirty] means "changed here, not backed up yet".
 */
class MatchDb(context: Context) : SQLiteOpenHelper(context.applicationContext, "matches.db", null, 1), MatchStorage {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE matches (id INTEGER PRIMARY KEY, payload TEXT NOT NULL, updated INTEGER NOT NULL, deleted INTEGER NOT NULL DEFAULT 0, dirty INTEGER NOT NULL DEFAULT 1)")
        db.execSQL("CREATE INDEX matches_dirty ON matches(dirty) WHERE dirty = 1")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {}

    private fun rows(sql: String, vararg args: String): List<StoredMatch> = readableDatabase.rawQuery(sql, args).use { c ->
        buildList { while (c.moveToNext()) add(StoredMatch(c.getLong(0), c.getString(1), c.getLong(2), c.getInt(3) == 1, c.getInt(4) == 1)) }
    }

    override fun live(): List<StoredMatch> = rows("SELECT id, payload, updated, deleted, dirty FROM matches WHERE deleted = 0 ORDER BY id DESC")

    override fun get(id: Long): StoredMatch? = rows("SELECT id, payload, updated, deleted, dirty FROM matches WHERE id = ?", id.toString()).firstOrNull()

    override fun dirty(limit: Int): List<StoredMatch> = rows("SELECT id, payload, updated, deleted, dirty FROM matches WHERE dirty = 1 ORDER BY updated LIMIT $limit")

    override fun dirtyCount(): Int = readableDatabase.rawQuery("SELECT COUNT(*) FROM matches WHERE dirty = 1", null).use { it.moveToFirst(); it.getInt(0) }

    private fun put(db: SQLiteDatabase, row: StoredMatch) {
        db.insertWithOnConflict("matches", null, ContentValues().apply {
            put("id", row.id); put("payload", row.payload); put("updated", row.updated); put("deleted", if (row.deleted) 1 else 0); put("dirty", if (row.dirty) 1 else 0)
        }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    override fun write(writes: List<Pair<Long, String>>, deletes: Collection<Long>, now: Long) = transaction { db ->
        for ((id, payload) in writes) put(db, StoredMatch(id, payload, now, deleted = false, dirty = true))
        for (id in deletes) put(db, StoredMatch(id, "", now, deleted = true, dirty = true))
    }

    override fun markClean(sent: List<StoredMatch>) = transaction { db ->
        for (r in sent) db.execSQL("UPDATE matches SET dirty = 0 WHERE id = ? AND updated = ?", arrayOf(r.id, r.updated))
        // A tombstone the backup holds is no longer needed here.
        db.execSQL("DELETE FROM matches WHERE deleted = 1 AND dirty = 0")
    }

    override fun applyRemote(remote: StoredMatch): Boolean {
        val local = get(remote.id)
        if (local != null && local.updated >= remote.updated) return false
        transaction { db -> if (remote.deleted) db.delete("matches", "id = ?", arrayOf(remote.id.toString())) else put(db, remote.copy(dirty = false)) }
        return true
    }

    override fun importMissing(records: List<MatchRecord>, now: Long) = transaction { db ->
        for (r in records) if (get(r.id) == null) put(db, StoredMatch(r.id, HistoryCodec.encode(r), now, deleted = false, dirty = true))
    }

    private fun transaction(body: (SQLiteDatabase) -> Unit) {
        val db = writableDatabase
        db.beginTransaction()
        try { body(db); db.setTransactionSuccessful() } finally { db.endTransaction() }
    }
}
