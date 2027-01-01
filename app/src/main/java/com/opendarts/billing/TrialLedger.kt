package com.opendarts.billing

import android.content.SharedPreferences
import java.util.UUID

/** Persist the debit and its retry id together. Only the owning account can drain its offline games. */
internal class TrialLedger(private val prefs: SharedPreferences, accountHash: String) {
    private val key = "trials_$accountHash"

    private fun pending(): List<String> {
        val saved = prefs.getString(key, null)
        if (saved != null) return saved.split(',').filter(String::isNotEmpty)
        // Older versions saved a count without ids. Give each outstanding charge a stable id once.
        val count = prefs.getInt("pending", 0).coerceIn(0, FREE_CAMERA_GAMES)
        if (count == 0) return emptyList()
        val migrated = List(count) { UUID.randomUUID().toString() }
        prefs.edit().remove("pending").putString(key, migrated.joinToString(",")).apply()
        return migrated
    }

    val next: String? get() = pending().firstOrNull()

    fun spend() {
        val free = prefs.getInt(FREE, 0)
        if (free <= 0) return
        val ids = pending() + UUID.randomUUID().toString()
        prefs.edit().putString(key, ids.joinToString(",")).putInt(FREE, free - 1).apply()
    }

    /** Ignore a stale refresh or duplicate reply. The server balance excludes only acknowledged games. */
    fun reconcile(id: String?, freeLeft: Int, editor: SharedPreferences.Editor): Boolean {
        val ids = pending()
        if (ids.firstOrNull() != id) return false
        val remaining = ids.drop(1)
        if (remaining.isEmpty()) editor.remove(key) else editor.putString(key, remaining.joinToString(","))
        editor.putInt(FREE, (freeLeft - remaining.size).coerceIn(0, FREE_CAMERA_GAMES)).apply()
        return true
    }

    fun clear() { prefs.edit().remove(key).apply() }

    companion object { const val FREE = "free" }
}
