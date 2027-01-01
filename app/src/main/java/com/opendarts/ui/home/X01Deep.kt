package com.opendarts.ui.home

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.opendarts.session.MatchRecord
import com.opendarts.session.Milestones
import com.opendarts.session.X01Insights
import com.opendarts.session.coachTip
import com.opendarts.session.doublesOf
import com.opendarts.session.milestones
import com.opendarts.session.x01Points
import com.opendarts.ui.common.SectionLabel
import com.opendarts.ui.common.PrimaryButton
import com.opendarts.ui.common.panel
import com.opendarts.ui.theme.Body
import com.opendarts.ui.theme.Display
import com.opendarts.ui.theme.Pal
import java.util.Locale

/** The X01 deep-dive: how the average moves, the figures behind it, scoring milestones and one tip. [who] is a player, or null for everyone. */
@Composable
fun X01Deep(records: List<MatchRecord>, who: String?, premium: Boolean, onUpgrade: () -> Unit) {
    val insights = remember(records, who) { X01Insights(records.x01Points(who)) }
    if (insights.games < 2) {
        Column(Modifier.fillMaxWidth().panel(18.dp).padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Your X01 story starts here", color = Pal.Text, fontFamily = Display, fontSize = 18.sp)
            Text("Finish two X01 games and your average, trend and finishing show up in this view.", color = Pal.Muted, fontFamily = Body, fontSize = 14.sp)
        }
        return
    }
    val marks = remember(records, who) { records.milestones(who) }
    val tip = remember(records, who, premium) { coachTip(if (premium) records.doublesOf(who) else emptyList(), insights) }
    Hero(insights)
    SectionLabel("The numbers behind it")
    Tiles(insights)
    SectionLabel("Big scores")
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Milestone("60+", marks.sixtyPlus, Modifier.weight(1f))
        Milestone("100+", marks.hundredPlus, Modifier.weight(1f))
        Milestone("140+", marks.oneFortyPlus, Modifier.weight(1f))
        Milestone("180", marks.oneEighties, Modifier.weight(1f))
    }
    OlderVisitNote(marks)
    if (tip != null) Column(Modifier.fillMaxWidth().panel(18.dp, colour = Pal.Raised, edge = Pal.Line).padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("COACH TIP", color = Pal.Lime, fontFamily = Display, fontSize = 11.sp, letterSpacing = 2.sp)
        Text(tip, color = Pal.Text, fontFamily = Body, fontSize = 14.sp)
    } else if (!premium) Column(Modifier.fillMaxWidth().panel(18.dp, colour = Pal.Raised, edge = Pal.Line).padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("COACH TIP", color = Pal.Lime, fontFamily = Display, fontSize = 11.sp, letterSpacing = 2.sp)
        Text("Unlock advanced stats and the coach finds your weakest double for you.", color = Pal.Text, fontFamily = Body, fontSize = 14.sp)
        PrimaryButton("Unlock", onUpgrade, Modifier.fillMaxWidth(), height = 44.dp)
    }
}

@Composable
private fun Hero(i: X01Insights) {
    val delta = i.delta
    Column(Modifier.fillMaxWidth().panel(18.dp).padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            Column {
                Text("AVERAGE OVER ${i.games} GAMES", color = Pal.Muted, fontFamily = Body, fontSize = 11.sp, letterSpacing = 1.sp)
                Text("%.1f".format(Locale.US, i.average), color = Pal.Text, fontFamily = Display, fontSize = 40.sp)
            }
            if (delta != null) {
                val up = delta >= 0
                val tone = if (up) Pal.Lime else Pal.Coral
                Text(
                    (if (up) "\u25B2 " else "\u25BC ") + "%.1f".format(Locale.US, kotlin.math.abs(delta)),
                    color = tone, fontFamily = Display, fontSize = 14.sp,
                    modifier = Modifier.panel(50.dp, colour = tone.copy(alpha = 0.12f), edge = tone.copy(alpha = 0.3f)).padding(horizontal = 12.dp, vertical = 6.dp),
                )
            }
        }
        LineChart(i.averages, i.bestAverage, Modifier.fillMaxWidth().height(130.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("Oldest", color = Pal.Muted, fontFamily = Body, fontSize = 11.sp)
            Text("Best game %.1f (dashed)".format(Locale.US, i.bestAverage), color = Pal.Muted, fontFamily = Body, fontSize = 11.sp)
            Text("Latest", color = Pal.Muted, fontFamily = Body, fontSize = 11.sp)
        }
    }
}

@Composable
private fun Tiles(i: X01Insights) {
    val items = listOf(
        Triple("3-dart average", "%.1f".format(Locale.US, i.average), i.series { it.average }),
        Triple("First 9 average", i.first9?.let { "%.1f".format(Locale.US, it) } ?: "-", i.series { it.first9 }),
        Triple("Checkout", i.checkoutPercent?.let { "$it%" } ?: "-", i.series { p -> if (p.finishingDarts > 0) p.checkoutHits * 100.0 / p.finishingDarts else null }),
        Triple("Best visit", i.bestVisit.toString(), i.series { it.bestVisit.toDouble() }),
        Triple("Win rate", "${i.winPercent}%", i.series { if (it.won) 100.0 else 0.0 }),
        Triple("Darts per leg won", i.dartsPerLeg?.let { "%.0f".format(Locale.US, it) } ?: "-", i.series { p -> if (p.legs > 0) p.darts.toDouble() / p.legs else null }),
    )
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items.chunked(2).forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { (label, value, series) -> Tile(label, value, series, Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun Tile(label: String, value: String, series: List<Double>, modifier: Modifier) {
    Column(modifier.panel(16.dp).padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, color = Pal.Muted, fontFamily = Body, fontSize = 12.sp, maxLines = 1)
        Text(value, color = Pal.Text, fontFamily = Display, fontSize = 24.sp, maxLines = 1)
        if (series.size >= 2) Sparkline(series, Modifier.fillMaxWidth().height(24.dp)) else Box(Modifier.height(24.dp))
    }
}

@Composable
internal fun OlderVisitNote(marks: Milestones) {
    if (!marks.includesOlderGames) return
    val note = if (marks.sixtyPlus == null) "Older games have no 60+ count." else "The 60+ count excludes older games."
    Text(note, color = Pal.Muted, fontFamily = Body, fontSize = 12.sp)
}

@Composable
private fun Milestone(label: String, count: Int?, modifier: Modifier) {
    Column(modifier.panel(16.dp).padding(vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(count?.toString() ?: "\u2014", color = Pal.Text, fontFamily = Display, fontSize = 24.sp)
        Text(label, color = Pal.Muted, fontFamily = Body, fontSize = 12.sp)
    }
}

private fun DrawScope.linePath(values: List<Double>, low: Double, high: Double, inset: Float): Path {
    val span = (high - low).coerceAtLeast(1e-6)
    val path = Path()
    values.forEachIndexed { i, v ->
        val x = if (values.size == 1) size.width / 2 else inset + (size.width - 2 * inset) * i / (values.size - 1)
        val y = inset + (size.height - 2 * inset) * (1f - ((v - low) / span).toFloat())
        if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
    }
    return path
}

@Composable
private fun LineChart(values: List<Double>, best: Double, modifier: Modifier) {
    val line = Pal.Lime
    val guide = Pal.Line
    Canvas(modifier) {
        val low = minOf(values.min(), best) * 0.9
        val high = (best * 1.05).coerceAtLeast(low + 1.0)
        val inset = 6.dp.toPx()
        for (k in 0..3) drawLine(guide, Offset(0f, size.height * k / 3), Offset(size.width, size.height * k / 3), 1.dp.toPx())
        val by = inset + (size.height - 2 * inset) * (1f - ((best - low) / (high - low)).toFloat())
        drawLine(line.copy(alpha = 0.5f), Offset(0f, by), Offset(size.width, by), 1.5.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f)))
        val path = linePath(values, low, high, inset)
        val fill = Path().apply {
            addPath(path)
            lineTo(size.width - inset, size.height); lineTo(inset, size.height); close()
        }
        drawPath(fill, Brush.verticalGradient(listOf(line.copy(alpha = 0.22f), Color.Transparent)))
        drawPath(path, line, style = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        val lastX = size.width - inset
        val lastY = inset + (size.height - 2 * inset) * (1f - ((values.last() - low) / (high - low)).toFloat())
        drawCircle(line, 5.dp.toPx(), Offset(lastX, lastY))
    }
}

@Composable
private fun Sparkline(values: List<Double>, modifier: Modifier) {
    val line = Pal.Lime
    Canvas(modifier) {
        val path = linePath(values, values.min(), values.max(), 2.dp.toPx())
        drawPath(path, line, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}
