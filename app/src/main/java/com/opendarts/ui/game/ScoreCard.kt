package com.opendarts.ui.game

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.Icon
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.opendarts.session.GameSession
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.opendarts.game.engine.DartGame
import com.opendarts.game.party.HalveItGame
import com.opendarts.game.party.KillerGame
import com.opendarts.game.party.NumberRoundsGame
import com.opendarts.game.practice.Bobs27Game
import com.opendarts.game.practice.TargetDrillGame
import com.opendarts.game.practice.CheckoutPracticeGame
import com.opendarts.game.practice.JdcChallengeGame
import com.opendarts.game.practice.OneTwentyOneGame
import com.opendarts.game.x01.Checkout
import com.opendarts.game.x01.InOut
import com.opendarts.game.x01.X01Game
import com.opendarts.ui.common.DartIcon
import com.opendarts.ui.common.avatarColour
import com.opendarts.ui.common.panel
import com.opendarts.ui.theme.Body
import com.opendarts.ui.theme.Display
import com.opendarts.ui.theme.Pal

/** What a player's tab shows: the big number plus the smaller figures around it. */
class Standing(val big: String, val caption: String, val struck: String?, val ppr: String?, val turn: Int)

fun standing(game: DartGame<*>, index: Int): Standing {
    val active = index == game.currentPlayerIndex && !game.isFinished
    if (game is X01Game) {
        val p = game.gameState.players[index]
        val match = if (game.config.legsToWin > 1 || game.config.setsToWin > 1) "L${p.legs}" + (if (game.config.setsToWin > 1) " S${p.sets}" else "") else ""
        return Standing(p.remaining.toString(), match, if (active) (p.remaining + p.turnPoints).toString() else null, "%.1f".format(p.average), if (active) p.turnPoints else 0)
    }
    val (big, caption) = headline(game, index)
    return Standing(big, caption, null, null, if (active) game.turnHits.sumOf { it.points } else 0)
}

/** What the next dart is aimed at in the games that set a target, such as "AIM D5" or "CHECK OUT 87"; null for the others. */
fun aimHint(game: DartGame<*>): String? {
    if (game.isFinished) return null
    return when (game) {
        is Bobs27Game -> game.currentTarget?.let { "AIM  D$it" }
        is TargetDrillGame -> game.currentTarget?.let { "AIM  ${if (it == 25) "BULL" else "D$it"}" }
        is CheckoutPracticeGame -> game.remaining?.let { "CHECK OUT  $it" }
        is OneTwentyOneGame -> game.gameState.players[game.currentPlayerIndex].let { "TARGET  ${it.target}  \u00B7  ${game.dartsLeft(game.currentPlayerIndex)} DARTS" }
        is NumberRoundsGame -> game.currentNumber?.let { "AIM  $it" }
        is HalveItGame -> game.currentTarget?.let { "AIM  ${it.label.uppercase()}" }
        is JdcChallengeGame -> game.currentTarget?.let { "AIM  ${it.label.uppercase()}" }
        is KillerGame -> game.gameState.let { s ->
            val me = game.currentPlayerIndex
            if (s.killers[me]) "KILLER  \u00B7  HIT THEIR DOUBLES" else "HIT  D${s.numbers[me]}  TO BECOME A KILLER"
        }
        else -> null
    }
}

/** The shortest finish for the player on the throw, such as "T20 T20 D20", or null when there is none (or there is no finish to show). */
fun checkoutHint(game: DartGame<*>): String? {
    if (game is CheckoutPracticeGame) {
        if (game.isFinished || game.turnOver) return null
        return game.remaining?.let { Checkout.suggest(it, InOut.DOUBLE, game.dartsLeftInTurn.coerceAtLeast(1)) }?.let(Checkout::format)
    }
    if (game is OneTwentyOneGame) {
        if (game.isFinished || game.turnOver) return null
        return Checkout.suggest(game.gameState.players[game.currentPlayerIndex].left, InOut.DOUBLE, game.dartsLeftInTurn.coerceAtLeast(1))?.let(Checkout::format)
    }
    if (game !is X01Game || game.isFinished || game.turnOver) return null
    val remaining = game.gameState.players[game.currentPlayerIndex].remaining
    return Checkout.suggest(remaining, game.config.outMode, game.dartsLeftInTurn.coerceAtLeast(1))?.let(Checkout::format)
}

/**
 * The darts of the current turn: a chip per dart showing what it hit, empty until it lands. With [onSlot], tapping a thrown
 * dart (or the next empty one) lets the player change, remove or enter its score. With [onDelete], a thrown dart also has a bin
 * button on its chip that removes it at once.
 */
@Composable
fun DartSlots(game: DartGame<*>, modifier: Modifier = Modifier, onSlot: ((Int) -> Unit)? = null, onDelete: ((Int) -> Unit)? = null) {
    ObserveGame()
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (i in 0 until game.dartsPerTurn) {
            val hit = game.turnHits.getOrNull(i)
            val tappable = onSlot != null && !game.currentPlayer.isBot &&
                (hit != null || (i == game.turnHits.size && !game.turnOver))
            val shape = RoundedCornerShape(14.dp)
            Box(
                Modifier.weight(1f).height(46.dp).clip(shape).background(if (hit != null) Pal.Lime.copy(alpha = 0.14f) else Pal.Surface)
                    .border(BorderStroke(1.dp, if (hit != null) Pal.Lime else Pal.Line), shape)
                    .then(if (tappable && hit == null) Modifier.clickable { onSlot?.invoke(i) } else Modifier),
                contentAlignment = Alignment.Center,
            ) {
                if (hit == null) DartIcon(Pal.Line, width = 40.dp, steel = Pal.Line) else Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f).fillMaxHeight().then(if (tappable) Modifier.clickable { onSlot?.invoke(i) } else Modifier), contentAlignment = Alignment.Center) {
                        Text(hit.label, color = Pal.Lime, fontFamily = Display, fontSize = if (onDelete != null) 17.sp else 20.sp, maxLines = 1)
                    }
                    if (onDelete != null && !game.currentPlayer.isBot) {
                        Box(Modifier.width(36.dp).fillMaxHeight().background(Pal.Coral.copy(alpha = 0.18f)).clickable { onDelete(i) }, contentAlignment = Alignment.Center) {
                            Icon(Icons.Default.Delete, "Delete dart ${i + 1}", tint = Pal.Coral, modifier = Modifier.size(19.dp))
                        }
                    }
                }
            }
        }
    }
}

/**
 * The player on the throw: name, the big score, the finish route and the darts of this turn.
 * With [fill] it stretches to the height it is given and scales the number to match; otherwise it only takes the room it needs.
 */
@Composable
fun CurrentCard(game: DartGame<*>, modifier: Modifier = Modifier, fill: Boolean = false, onSlot: ((Int) -> Unit)? = null, onDelete: ((Int) -> Unit)? = null, onMenu: (() -> Unit)? = null) {
    ObserveGame()
    val i = game.currentPlayerIndex
    val s = standing(game, i)
    val aim = aimHint(game)
    val finish = checkoutHint(game)
    val extraLines = (if (s.struck != null) 1 else 0) + (if (aim != null) 1 else 0) + (if (finish != null) 1 else 0)
    BoxWithConstraints(modifier.fillMaxWidth().panel(26.dp, Pal.Raised)) {
        // Big enough to read from the oche: the number takes the width and the height that the other lines leave.
        val byWidth = maxWidth.value * if (fill) 0.36f else 0.3f
        val byHeight = if (fill && maxHeight != Dp.Infinity) (maxHeight.value - 132f - 40f * extraLines - (if (aim != null) 20f else 0f)) / 1.05f else Float.MAX_VALUE
        val bigSize = minOf(byWidth, byHeight, if (fill) 150f else 96f).coerceAtLeast(36f)
        val nameSize = if (fill) 28.sp else 20.sp
        val sideSize = if (fill) 20.sp else 14.sp
        val lineSize = if (fill) 18.sp else 14.sp
        Column(Modifier.fillMaxWidth().then(if (fill) Modifier.fillMaxHeight() else Modifier).padding(horizontal = 14.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.size(if (fill) 14.dp else 10.dp).clip(CircleShape).background(avatarColour(i)))
                Text(game.players[i].name.uppercase(), color = Pal.Text, fontFamily = Display, fontSize = nameSize, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                val side = if (s.ppr != null) "AVG ${s.ppr}" else s.caption
                if (side.isNotEmpty()) Text(side, color = Pal.Muted, fontFamily = Body, fontSize = sideSize, maxLines = 1)
                if (onMenu != null) {
                    Box(Modifier.size(36.dp).clip(CircleShape).background(Pal.Surface).clickable(onClick = onMenu), contentAlignment = Alignment.Center) {
                        Icon(Icons.Default.MoreVert, "Menu", tint = Pal.Text)
                    }
                }
            }
            Box(Modifier.fillMaxWidth().then(if (fill) Modifier.weight(1f) else Modifier), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(s.big, color = Pal.Lime, fontFamily = Display, fontSize = bigSize.sp, lineHeight = (bigSize * 1.05f).sp, maxLines = 1)
                    if (s.struck != null) Text("from ${s.struck}  \u00B7  visit ${s.turn}", color = Pal.Muted, fontFamily = Body, fontSize = lineSize, maxLines = 1)
                    aim?.let {
                        val aimSize = if (fill) 26f else 20f
                        Text(it.replace("  ", " "), color = Pal.Sky, fontFamily = Display, fontSize = aimSize.sp, lineHeight = (aimSize * 1.3f).sp, maxLines = 2, textAlign = androidx.compose.ui.text.style.TextAlign.Center, modifier = Modifier.padding(top = 4.dp, bottom = 2.dp))
                    }
                    finish?.let { Text("FINISH  $it", color = Pal.Amber, fontFamily = Display, fontSize = if (fill) 20.sp else 16.sp, maxLines = 1) }
                }
            }
            DartSlots(game, onSlot = onSlot, onDelete = onDelete)
        }
    }
}

/**
 * A short bar under the current player's card: the previous player on the left and the next one on the right, so the board can be
 * read from the oche without repeating the current player. NEXT hands the throw over; PREVIOUS goes back at the start of a turn
 * (dimmed when that is not possible). With two players the opponent is both, so the name is shown once on NEXT and the other
 * button is a plain BACK.
 */
@Composable
fun NeighbourBar(game: DartGame<*>, session: GameSession, modifier: Modifier = Modifier) {
    ObserveGame()
    val count = game.players.size
    if (count < 1) return
    val current = game.currentPlayerIndex
    val next = (current + 1) % count
    val visit = game.previousVisit()
    val previous = visit?.first ?: (current + count - 1) % count
    // A bot plays on its own, so going back stays possible while it throws: its darts are simply discarded.
    val canBack = (game.turnHits.isEmpty() || game.players[current].isBot) && visit != null && !game.players[previous].isBot
    val active = !game.isFinished
    val onPrevious = session::goBack
    val onNext = session::handOver
    // With two players the previous and the next player are the same person: the name is shown once, on NEXT, and BACK is a plain button.
    val sameAsNext = previous == next
    Row(modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (sameAsNext) {
            if (!game.players[previous].isBot) BackChip(Modifier.fillMaxHeight(), dim = !canBack, if (active) onPrevious else null)
        } else {
            NeighbourChip(game, previous, "\u2039 PREVIOUS", Modifier.weight(1f).fillMaxHeight(), highlight = false, dim = !canBack, if (active) onPrevious else null)
        }
        if (active && canBack && !game.currentPlayer.isBot && visit.second.isNotEmpty()) {
            val revision = session.revision
            var open by remember(revision) { mutableStateOf(false) }
            var editing by remember(revision) { mutableStateOf<Int?>(null) }
            Box(Modifier.size(48.dp).clip(RoundedCornerShape(16.dp)).background(Pal.Surface).clickable { open = true }, contentAlignment = Alignment.Center) {
                Icon(Icons.Default.Edit, "Edit previous visit", tint = Pal.Sky)
                DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                    Text(game.players[previous].name, modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
                    visit.second.forEachIndexed { index, hit ->
                        DropdownMenuItem(text = { Text("Dart ${index + 1}  \u00B7  ${hit.label}") }, onClick = { open = false; editing = index })
                    }
                }
            }
            editing?.let { slot ->
                DartEditor(slot, visit.second[slot], emptyList(), onPick = { session.correctPrevious(revision, slot, it) },
                    onBehind = {}, onDismiss = { editing = null })
            }
        }
        NeighbourChip(game, next, "NEXT \u203A", Modifier.weight(1f).fillMaxHeight(), highlight = game.turnHits.isNotEmpty(), dim = false, if (active) onNext else null)
    }
}

@Composable
private fun BackChip(modifier: Modifier, dim: Boolean, onTap: (() -> Unit)?) {
    val shape = RoundedCornerShape(16.dp)
    Box(
        modifier.alpha(if (dim) 0.6f else 1f).clip(shape).background(Pal.Surface).border(BorderStroke(1.dp, Pal.Line), shape)
            .then(if (onTap != null) Modifier.clickable { onTap() } else Modifier)
            .padding(horizontal = 18.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text("\u2039 BACK", color = Pal.Muted, fontFamily = Display, fontSize = 16.sp, maxLines = 1)
    }
}

@Composable
private fun NeighbourChip(game: DartGame<*>, index: Int, label: String, modifier: Modifier, highlight: Boolean, dim: Boolean, onTap: (() -> Unit)?) {
    val shape = RoundedCornerShape(16.dp)
    val s = standing(game, index)
    Row(
        modifier.alpha(if (dim) 0.6f else 1f).clip(shape).background(Pal.Surface)
            .border(BorderStroke(1.dp, if (highlight) Pal.Lime else Pal.Line), shape)
            .then(if (onTap != null) Modifier.clickable { onTap() } else Modifier)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, color = if (highlight) Pal.Lime else Pal.Muted, fontFamily = Display, fontSize = 11.sp, maxLines = 1)
            Text(game.players[index].name.uppercase(), color = Pal.Text, fontFamily = Display, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Text(s.big, color = Pal.Text, fontFamily = Display, fontSize = 26.sp, maxLines = 1)
    }
}

