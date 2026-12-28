package com.opendarts.ui.game

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.opendarts.game.engine.DartGame
import com.opendarts.game.x01.X01Game
import com.opendarts.game.x01.X01Config
import com.opendarts.game.x01.X01Summary
import com.opendarts.game.x01.summaries
import com.opendarts.session.GameSession
import com.opendarts.ui.common.OutlineButton
import com.opendarts.ui.common.PrimaryButton
import com.opendarts.ui.common.panel
import com.opendarts.ui.theme.Body
import com.opendarts.ui.theme.Display
import com.opendarts.ui.theme.Pal

/** Full-screen result shown when a game ends: who won, the numbers, and one tap to play again, share, or leave. */
@Composable
fun GameOverScreen(session: GameSession, game: DartGame<*>, onReview: () -> Unit, onExit: () -> Unit) {
    ObserveGame()
    val context = LocalContext.current
    BackHandler(onBack = onReview)
    val winners = game.winners.orEmpty()
    val names = winners.joinToString(" & ") { game.players[it].name }
    val headline = when {
        winners.isEmpty() -> "Game over"
        winners.size > 1 -> "Draw: $names"
        else -> "$names wins!"
    }
    val x01 = (game as? X01Game)?.summaries()
    val multi = session.setup.x01.let { it.legsToWin > 1 || it.setsToWin > 1 }
    val subtitle = resultSubtitle(session.setup.title, x01.takeIf { multi }, session.setup.x01.setsToWin > 1)
    Box(Modifier.fillMaxSize().background(Pal.Bg).pointerInput(Unit) { detectTapGestures { } }.gameInsets(), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.fillMaxSize().widthIn(max = 560.dp).padding(horizontal = 20.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Column(
                Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
            ) {
                Box(Modifier.size(84.dp).clip(CircleShape).background(Pal.Surface), contentAlignment = Alignment.Center) {
                    Text("\u2605", color = Pal.Lime, fontSize = 40.sp)
                }
                Text(headline, color = Pal.Lime, fontFamily = Display, fontSize = 34.sp, textAlign = TextAlign.Center)
                Text(subtitle, color = Pal.Muted, fontFamily = Body, fontSize = 16.sp, textAlign = TextAlign.Center)
                Column(Modifier.fillMaxWidth().panel(18.dp).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Final scores", color = Pal.Muted, fontFamily = Display, fontSize = 16.sp)
                    for (i in game.players.indices) {
                        val ink = if (i in winners) Pal.Lime else Pal.Text
                        if (x01 == null) Text(summaryLine(game, i), color = ink, fontFamily = Body, fontSize = 16.sp)
                        else Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(x01[i].name, modifier = Modifier.weight(1f), color = ink, fontFamily = Body, fontSize = 16.sp)
                            Text(finalScore(x01[i], session.setup.x01), color = ink, fontFamily = Display, fontSize = 18.sp)
                        }
                    }
                }
                x01?.forEach { StatsCard(it) }
                if (session.hasCameraReport) CameraReportCard(session.cameraReport, gameFinished = true)
            }
            OutlineButton("Share result", {
                val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, shareText(headline, subtitle, game))
                context.startActivity(Intent.createChooser(send, null))
            }, Modifier.fillMaxWidth(), height = 48.dp)
            PrimaryButton("Rematch", { session.rematch() }, Modifier.fillMaxWidth())
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlineButton("Review game", onReview, Modifier.weight(1f), height = 48.dp)
                OutlineButton("Home", onExit, Modifier.weight(1f), height = 48.dp)
            }
        }
    }
}

private fun resultSubtitle(title: String, x01: List<X01Summary>?, bySets: Boolean): String {
    val rows = x01 ?: return title
    return if (bySets) "$title \u00B7 " + rows.joinToString("\u2013") { it.sets.toString() } + " sets"
    else "$title \u00B7 " + rows.joinToString("\u2013") { it.legs.toString() } + " legs"
}

private fun finalScore(row: X01Summary, config: X01Config) = buildList {
    if (config.setsToWin > 1) add(if (row.sets == 1) "1 set" else "${row.sets} sets")
    if (config.legsToWin > 1) add(if (row.legs == 1) "1 leg" else "${row.legs} legs")
    add("${row.remaining} left")
}.joinToString(" \u00B7 ")

internal fun shareText(headline: String, subtitle: String, game: DartGame<*>): String {
    val lines = if (game is X01Game) game.summaries().map {
        "${it.name}: ${finalScore(it, game.config)}, avg ${"%.1f".format(it.average)}, best visit ${it.highestVisit}" +
            (if (it.oneEighties > 0) ", ${it.oneEighties}\u00D7180" else "")
    } else game.players.indices.map { summaryLine(game, it) }
    return (listOf("$headline ($subtitle)") + lines + "Scored with Open Darts").joinToString("\n")
}

@Composable
private fun StatsCard(r: X01Summary) {
    Column(Modifier.fillMaxWidth().panel(18.dp).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(if (r.won) "${r.name}  \u2605" else r.name, color = Pal.Text, fontFamily = Display, fontSize = 18.sp, modifier = Modifier.weight(1f))
            Text("3-dart avg", color = Pal.Muted, fontFamily = Body, fontSize = 13.sp, modifier = Modifier.padding(end = 8.dp))
            Text("%.1f".format(r.average), color = if (r.won) Pal.Lime else Pal.Text, fontFamily = Display, fontSize = 28.sp)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Tile("Best visit", r.highestVisit.toString(), Modifier.weight(1f))
            Tile("180s", r.oneEighties.toString(), Modifier.weight(1f))
            Tile("Checkout", r.checkoutPercent?.let { "$it%" } ?: "\u2013", Modifier.weight(1f))
            Tile("Darts", r.darts.toString(), Modifier.weight(1f))
        }
    }
}

@Composable
private fun Tile(label: String, value: String, modifier: Modifier) {
    Column(modifier.panel(12.dp, Pal.Bg).padding(vertical = 8.dp, horizontal = 4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, color = Pal.Text, fontFamily = Display, fontSize = 20.sp)
        Text(label, color = Pal.Muted, fontFamily = Body, fontSize = 11.sp, maxLines = 1)
    }
}
