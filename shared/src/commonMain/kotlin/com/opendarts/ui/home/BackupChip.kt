package com.opendarts.ui.home

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.opendarts.platform.currentTimeMillis
import com.opendarts.session.MatchSync
import com.opendarts.session.SyncState
import com.opendarts.ui.common.panel
import com.opendarts.ui.theme.Body
import com.opendarts.ui.theme.Display
import com.opendarts.ui.theme.Pal

/** What the backup is doing, in words; [action] is what tapping it does, or null for nothing. */
data class BackupLine(val title: String, val detail: String, val action: String?)

private fun ago(ms: Long): String {
    val minutes = ms / 60_000
    return when {
        minutes < 1 -> "Just now"
        minutes < 60 -> "$minutes min ago"
        minutes < 24 * 60 -> "${minutes / 60} h ago"
        else -> "${minutes / (24 * 60)} d ago"
    }
}

fun backupLine(signedIn: Boolean, state: SyncState, pending: Int, lastDone: Long, now: Long = currentTimeMillis()): BackupLine = when {
    !signedIn -> BackupLine("Stats stay on this phone", "Sign in with Google to back them up and keep them if you change phones.", "Sign in")
    state == SyncState.SYNCING -> BackupLine("Backing up\u2026", "Your games are being saved to your account.", null)
    state == SyncState.FAILED -> BackupLine("Backup paused", if (pending > 0) "$pending ${if (pending == 1) "game is" else "games are"} waiting. Check your connection." else "Check your connection.", "Retry")
    pending > 0 -> BackupLine("$pending waiting to back up", "They are sent as soon as you are online.", "Back up now")
    lastDone > 0 -> BackupLine("Backed up", ago(now - lastDone), "Sync")
    else -> BackupLine("Backup is on", "Your games are saved to your account.", "Sync")
}

/** A one-line status on the Stats tab: backed up, waiting, or a nudge to sign in. */
@Composable
fun BackupChip(sync: MatchSync, onSignIn: () -> Unit) {
    val signedIn = sync.signedIn
    val line = backupLine(signedIn, sync.state, sync.pending, sync.lastDone)
    val good = signedIn && sync.state != SyncState.FAILED && sync.pending == 0
    val tone = if (good) Pal.Lime else if (sync.state == SyncState.FAILED) Pal.Coral else Pal.Amber
    Row(
        Modifier.fillMaxWidth().panel(16.dp).clickable(enabled = line.action != null) { if (signedIn) sync.sync() else onSignIn() }.padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(Modifier.size(10.dp).panel(5.dp, colour = tone, edge = tone))
        androidx.compose.foundation.layout.Column(Modifier.weight(1f)) {
            Text(line.title, color = Pal.Text, fontFamily = Display, fontSize = 14.sp)
            Text(line.detail, color = Pal.Muted, fontFamily = Body, fontSize = 12.sp)
        }
        line.action?.let { Text(it, color = Pal.Lime, fontFamily = Display, fontSize = 13.sp, modifier = Modifier.padding(start = 4.dp)) }
    }
}
