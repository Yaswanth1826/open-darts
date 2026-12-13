package com.opendarts.ui.home

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.opendarts.session.GameKind
import com.opendarts.session.HistoryStore
import com.opendarts.session.InputMode
import com.opendarts.session.MatchHistory
import com.opendarts.session.MatchRecord
import com.opendarts.session.MatchSync
import com.opendarts.session.StatsKind
import com.opendarts.session.StatsPeriod
import com.opendarts.session.filtered
import com.opendarts.session.PlayerStats
import com.opendarts.session.PlayerStore
import com.opendarts.session.playerStats
import com.opendarts.ui.common.Avatar
import com.opendarts.ui.common.OptionChip
import com.opendarts.ui.common.OutlineButton
import com.opendarts.ui.common.SectionLabel
import com.opendarts.ui.common.TopBar
import com.opendarts.ui.common.panel
import com.opendarts.ui.theme.Body
import com.opendarts.ui.theme.Display
import com.opendarts.ui.theme.Pal
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** How many games the list shows at first, and how many more each "Show more" adds. */
private const val PAGE = 10

/** The Stats tab: every player's figures over all finished games, and the list of those games. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun StatsScreen(history: MatchHistory? = null, premium: Boolean = false, onUpgrade: () -> Unit = {}, sync: MatchSync? = null, onSettings: () -> Unit = {}) {
    val context = LocalContext.current
    val book = remember { history ?: HistoryStore(context) }
    val players = remember { PlayerStore(context) }
    var roster by remember { mutableStateOf(players.load()) }
    var tick by remember { mutableIntStateOf(0) }
    val records = tick.let { book.all() }
    var kind by remember { mutableStateOf(StatsKind.ALL) }
    var period by remember { mutableStateOf(StatsPeriod.ALL) }
    var open by remember { mutableStateOf<MatchRecord?>(null) }
    var confirmClear by remember { mutableStateOf(false) }
    var manage by remember { mutableStateOf<PlayerStats?>(null) }
    var only by remember { mutableStateOf<String?>(null) }
    var shown by remember { mutableStateOf(PAGE) }
    val view = remember(records, kind, period) { records.filtered(kind, period) }
    val stats = remember(view) { view.playerStats() }
    val everyone = remember(records) { records.playerStats() }
    val listed = remember(view, only) { if (only == null) view else view.filter { r -> r.players.any { !it.bot && it.name.trim() == only } } }
    Column(Modifier.fillMaxSize()) {
        TopBar("Stats", null)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (records.isEmpty()) {
                Column(Modifier.fillMaxWidth().panel(18.dp).padding(18.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("No games yet", color = Pal.Text, fontFamily = Display, fontSize = 18.sp)
                    Text("Play a game and its result and every player's figures appear here.", color = Pal.Muted, fontFamily = Body, fontSize = 14.sp)
                }
            } else {
                if (sync != null) BackupChip(sync, onSettings)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    StatsKind.entries.forEach { k -> OptionChip(k.label, kind == k, { kind = k; shown = PAGE }) }
                    StatsPeriod.entries.forEach { p -> OptionChip(p.label, period == p, { period = p; shown = PAGE }) }
                }
                if (everyone.size > 1) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OptionChip("Everyone", only == null, { only = null; shown = PAGE })
                    everyone.forEach { s -> OptionChip(s.name, only == s.name, { only = s.name; shown = PAGE }) }
                }
                if (view.isEmpty()) {
                    Column(Modifier.fillMaxWidth().panel(18.dp).padding(18.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("No games here", color = Pal.Text, fontFamily = Display, fontSize = 18.sp)
                        Text("None of your games match these filters. Try All or All time.", color = Pal.Muted, fontFamily = Body, fontSize = 14.sp)
                    }
                } else {
                CameraHero(listed, only)
                if (kind != StatsKind.OTHER) {
                    SectionLabel("X01", Modifier.padding(top = 6.dp))
                    X01Deep(view, only, premium, onUpgrade)
                }
                SectionLabel("Players")
                stats.filter { only == null || it.name == only }.forEach { s -> PlayerCard(s, roster.names.indexOf(s.name).coerceAtLeast(0)) { manage = s } }
                AdvancedPanel(view, stats.map { it.name }.filter { only == null || it == only }, premium, onUpgrade)
                SectionLabel("Recent games", Modifier.padding(top = 6.dp))
                listed.take(shown).forEach { MatchRow(it) { open = it } }
                if (listed.size > shown) OutlineButton("Show more (${listed.size - shown} older)", { shown += PAGE }, Modifier.fillMaxWidth(), height = 48.dp)
                else if (shown > PAGE) OutlineButton("Show less", { shown = PAGE }, Modifier.fillMaxWidth(), height = 48.dp)
                }
                OutlineButton("Clear all history", { confirmClear = true }, Modifier.fillMaxWidth().padding(top = 8.dp), height = 48.dp)
            }
        }
    }
    open?.let { record ->
        AlertDialog(
            onDismissRequest = { open = null },
            title = { Text("${record.title} \u00B7 ${dateOf(record)}") },
            text = { MatchDetail(record) },
            confirmButton = { TextButton(onClick = { open = null }) { Text("Close") } },
            dismissButton = { TextButton(onClick = { book.remove(record.id); tick++; open = null }) { Text("Delete") } },
        )
    }
    manage?.let { s ->
        ManagePlayer(
            s.name,
            onRename = { to ->
                book.renamePlayer(s.name, to)
                val slot = roster.names.indexOfFirst { it.trim() == s.name }
                if (slot >= 0) { roster = roster.copy(names = roster.names.toMutableList().also { it[slot] = to.trim() }); players.save(roster) }
                tick++; only = null; manage = null
            },
            onDelete = { book.deletePlayer(s.name); tick++; only = null; manage = null },
            onDismiss = { manage = null },
        )
    }
    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Clear history?") },
            text = { Text("All games and the figures built from them are removed. This cannot be undone.") },
            confirmButton = { TextButton(onClick = { book.clear(); tick++; confirmClear = false }) { Text("Clear") } },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun ManagePlayer(name: String, onRename: (String) -> Unit, onDelete: () -> Unit, onDismiss: () -> Unit) {
    var text by remember { mutableStateOf(name) }
    var confirm by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(name) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (confirm) Text("Every game and figure of $name is removed from the stats. Other players' figures stay. This cannot be undone.")
                else {
                    Text("Rename keeps all past games. If the new name already has stats, the two are merged.")
                    OutlinedTextField(text, { text = it.take(20) }, singleLine = true, label = { Text("Name") })
                }
            }
        },
        confirmButton = {
            if (confirm) TextButton(onClick = onDelete) { Text("Delete stats") }
            else TextButton(onClick = { onRename(text) }, enabled = text.isNotBlank() && text.trim() != name) { Text("Rename") }
        },
        dismissButton = {
            Row {
                if (!confirm) TextButton(onClick = { confirm = true }) { Text("Delete stats") }
                TextButton(onClick = { if (confirm) confirm = false else onDismiss() }) { Text("Cancel") }
            }
        },
    )
}

/** The headline over the stats: how much the camera scored, and the X01 average of the last games as bars. [who] limits it to one player. */
@Composable
private fun CameraHero(records: List<MatchRecord>, who: String?) {
    fun humans(r: MatchRecord) = r.players.filter { !it.bot && (who == null || it.name.trim() == who) }
    val camera = records.filter { it.input == InputMode.CAMERA }
    val cameraDarts = camera.sumOf { r -> humans(r).sumOf { if (it.detail.shots.isNotEmpty()) it.detail.shots.length else it.darts } }
    val share = if (records.isEmpty()) 0 else Math.round(camera.size * 100.0 / records.size).toInt()
    val bars = records.filter { it.kind == GameKind.X01 }.mapNotNull { r ->
        val p = humans(r).filter { it.darts > 0 }
        if (p.isEmpty()) null else p.sumOf { it.points } * 3.0 / p.sumOf { it.darts }
    }.take(10).reversed()
    Column(Modifier.fillMaxWidth().panel(18.dp).padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
            Column {
                Text("Camera scored", color = Pal.Text, fontFamily = Display, fontSize = 18.sp)
                Text("Darts the camera found for you", color = Pal.Muted, fontFamily = Body, fontSize = 12.sp)
            }
            Text("$share% of games", color = Pal.Lime, fontFamily = Display, fontSize = 13.sp)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Figure("Games", records.size.toString(), Modifier.weight(1f))
            Figure("By camera", camera.size.toString(), Modifier.weight(1f))
            Figure("Camera darts", cameraDarts.toString(), Modifier.weight(1f))
        }
        if (bars.size >= 2) Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("X01 average, last ${bars.size} games", color = Pal.Muted, fontFamily = Body, fontSize = 12.sp)
                Text("latest %.1f".format(Locale.US, bars.last()), color = Pal.Lime, fontFamily = Body, fontSize = 12.sp)
            }
            val high = bars.max().coerceAtLeast(1.0)
            Row(Modifier.fillMaxWidth().height(48.dp), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.Bottom) {
                bars.forEachIndexed { i, v ->
                    val colour = if (i == bars.lastIndex) Pal.Lime else Pal.Lime.copy(alpha = 0.35f)
                    Box(Modifier.weight(1f).fillMaxHeight((v / high).toFloat().coerceIn(0.08f, 1f)).panel(3.dp, colour = colour, edge = colour))
                }
            }
        }
    }
}

private fun dateOf(record: MatchRecord): String = SimpleDateFormat("d MMM, HH:mm", Locale.getDefault()).format(Date(record.id))

@Composable
private fun PlayerCard(s: PlayerStats, colourIndex: Int, onManage: () -> Unit) {
    Column(Modifier.fillMaxWidth().panel(18.dp).padding(horizontal = 14.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Avatar(s.name, colourIndex, 40.dp)
            Column(Modifier.weight(1f)) {
                Text(s.name, color = Pal.Text, fontFamily = Display, fontSize = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("${s.games} ${if (s.games == 1) "game" else "games"} \u00B7 ${s.wins} won", color = Pal.Muted, fontFamily = Body, fontSize = 13.sp)
            }
            if (s.x01Games > 0) Column(horizontalAlignment = Alignment.End) {
                Text("%.1f".format(Locale.US, s.average), color = Pal.Lime, fontFamily = Display, fontSize = 26.sp)
                Text("X01 AVERAGE", color = Pal.Muted, fontFamily = Body, fontSize = 10.sp, letterSpacing = 1.sp)
            }
            IconButton(onManage) { Icon(Icons.Default.MoreVert, "Manage ${s.name}", tint = Pal.Muted) }
        }
        if (s.x01Games > 0) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Figure("Best", s.bestVisit.toString(), Modifier.weight(1f))
            Figure("100+", s.hundredPlus.toString(), Modifier.weight(1f))
            Figure("140+", s.oneFortyPlus.toString(), Modifier.weight(1f))
            Figure("180s", s.oneEighties.toString(), Modifier.weight(1f))
            Figure("Finish", s.checkoutPercent?.let { "$it%" } ?: "-", Modifier.weight(1f))
        }
    }
}

@Composable
private fun Figure(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, color = Pal.Text, fontFamily = Display, fontSize = 17.sp, maxLines = 1)
        Text(label, color = Pal.Muted, fontFamily = Body, fontSize = 11.sp, maxLines = 1, textAlign = TextAlign.Center)
    }
}

@Composable
private fun MatchRow(record: MatchRecord, onClick: () -> Unit) {
    val result = if (!record.finished) "Unfinished" else if (record.winners.isEmpty()) "No winner" else record.winners.joinToString(" & ") { it.name } + " won"
    Row(Modifier.fillMaxWidth().panel(16.dp).clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.widthIn(min = 56.dp, max = 96.dp).panel(10.dp, colour = Pal.Raised, edge = Pal.Raised).padding(horizontal = 8.dp, vertical = 8.dp), contentAlignment = Alignment.Center) {
            Text(record.title, color = Pal.Lime, fontFamily = Display, fontSize = 13.sp, maxLines = 2, textAlign = TextAlign.Center, overflow = TextOverflow.Ellipsis)
        }
        Column(Modifier.weight(1f)) {
            Text(result, color = Pal.Text, fontFamily = Display, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(record.players.joinToString(" vs ") { it.name }, color = Pal.Muted, fontFamily = Body, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(dateOf(record), color = Pal.Muted, fontFamily = Body, fontSize = 12.sp, maxLines = 1)
            Text(if (record.input == InputMode.CAMERA) "CAMERA" else "KEYPAD", color = if (record.input == InputMode.CAMERA) Pal.Lime else Pal.Muted, fontFamily = Body, fontSize = 10.sp, letterSpacing = 1.sp)
        }
    }
}

@Composable
private fun MatchDetail(record: MatchRecord) {
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("${record.kind.title} \u00B7 ${record.rounds} ${if (record.rounds == 1) "round" else "rounds"} \u00B7 ${if (record.input.name == "CAMERA") "camera" else "keypad"}", fontSize = 13.sp)
        record.players.forEach { p ->
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(p.name + if (p.won) "  \u2013 winner" else "", fontFamily = Display, fontSize = 16.sp)
                if (record.kind == GameKind.X01) {
                    Text("Average %.1f \u00B7 ${p.darts} darts \u00B7 best visit ${p.bestVisit}".format(Locale.US, p.average), fontSize = 13.sp)
                    Text("100+ ${p.hundredPlus} \u00B7 140+ ${p.oneFortyPlus} \u00B7 180s ${p.oneEighties} \u00B7 checkout ${p.checkoutPercent?.let { "$it%" } ?: "-"}", fontSize = 13.sp)
                }
            }
        }
    }
}
