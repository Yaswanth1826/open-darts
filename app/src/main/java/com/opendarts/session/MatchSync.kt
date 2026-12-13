package com.opendarts.session

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.opendarts.billing.RemoteEntitlements

enum class SyncState { SIGNED_OUT, IDLE, SYNCING, DONE, FAILED }

/**
 * Keeps the games backed up in the signed-in account and brings in games played on the account's other phones.
 * Sending first, then fetching what is new; the newest change to a game wins. One run at a time, never on the main thread
 * for the database work.
 */
class MatchSync(context: Context, private val entitlements: RemoteEntitlements, private val core: HistoryCore) {
    private val prefs = context.applicationContext.getSharedPreferences("match_sync", Context.MODE_PRIVATE)
    private val main = Handler(Looper.getMainLooper())
    private var running = false
    private var again = false
    private val delayed = Runnable { sync() }

    val signedIn: Boolean get() = entitlements.signedIn

    var state by mutableStateOf(SyncState.IDLE)
        private set

    /** Games changed here that the backup has not got yet. */
    var pending by mutableIntStateOf(0)
        private set

    var lastDone by mutableStateOf(prefs.getLong(LAST, 0L))
        private set

    init {
        core.onChanged = { schedule() }
        refreshPending()
    }

    private fun refreshPending() { core.background { val n = core.db.dirtyCount(); main.post { pending = n } } }

    /** Backs up soon: bursts of changes (for example deleting a player) go out together. */
    fun schedule() {
        refreshPending()
        if (!entitlements.signedIn) return
        main.removeCallbacks(delayed)
        main.postDelayed(delayed, 2_500)
    }

    /** Backs up now. Safe to call at any time. */
    fun sync() {
        main.removeCallbacks(delayed)
        val uid = entitlements.uid
        if (uid == null) { state = SyncState.SIGNED_OUT; return }
        if (running) { again = true; return }
        running = true; again = false
        state = SyncState.SYNCING
        push(uid)
    }

    private fun finish(ok: Boolean) {
        running = false
        refreshPending()
        if (ok) { lastDone = System.currentTimeMillis(); prefs.edit().putLong(LAST, lastDone).apply() }
        state = if (ok) SyncState.DONE else SyncState.FAILED
        if (again) sync()
    }

    private fun push(uid: String) {
        core.background {
            val batch = core.db.dirty(BATCH)
            main.post {
                if (batch.isEmpty()) return@post pull(uid)
                val data = batch.map { mapOf("id" to it.id, "payload" to it.payload, "updated" to it.updated, "deleted" to it.deleted) }
                entitlements.api("syncMatches", mapOf("matches" to data), onFail = { finish(false) }) {
                    core.background { core.db.markClean(batch); main.post { push(uid) } }
                }
            }
        }
    }

    private fun pull(uid: String) {
        val cursor = prefs.getLong(CURSOR + uid, 0L)
        entitlements.api("fetchMatches", mapOf("cursor" to cursor), onFail = { finish(false) }) { answer ->
            val rows = (answer["matches"] as? List<*>).orEmpty().mapNotNull { m ->
                val o = m as? Map<*, *> ?: return@mapNotNull null
                StoredMatch(
                    (o["id"] as? Number)?.toLong() ?: return@mapNotNull null, o["payload"] as? String ?: "",
                    (o["updated"] as? Number)?.toLong() ?: return@mapNotNull null, o["deleted"] == true, dirty = false,
                )
            }
            val next = (answer["cursor"] as? Number)?.toLong() ?: cursor
            val more = answer["more"] == true && next > cursor
            core.background {
                val changed = rows.count { core.db.applyRemote(it) }
                prefs.edit().putLong(CURSOR + uid, next).apply()
                main.post {
                    if (changed > 0) core.reload()
                    if (more) pull(uid) else finish(true)
                }
            }
        }
    }

    private companion object {
        const val BATCH = 100
        const val CURSOR = "cursor_"
        const val LAST = "last_done"
    }
}
