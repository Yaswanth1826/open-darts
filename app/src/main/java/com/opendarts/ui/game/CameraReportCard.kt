package com.opendarts.ui.game

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.opendarts.session.CameraReport
import com.opendarts.session.percentile
import com.opendarts.ui.common.panel
import com.opendarts.ui.theme.Body
import com.opendarts.ui.theme.Display
import com.opendarts.ui.theme.Pal

@Composable
internal fun CameraReportCard(report: CameraReport, gameFinished: Boolean) {
    ObserveGame()
    val total = report.totals()
    val comparison = report.comparison(gameFinished)
    Column(Modifier.fillMaxWidth().panel(18.dp).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Camera report", color = Pal.Text, fontFamily = Display, fontSize = 21.sp)
        report.detectorLabel?.let { Metric("Scoring detector", it) }
        Metric("Camera darts kept", total.detected.toString())
        Metric("Scores corrected", total.changed.toString())
        Metric("Added · possible misses", total.added.toString())
        Metric("Deleted · possible phantoms", total.removed.toString())
        Metric("Median delay", total.delays.percentile(0.5).ms())
        Metric("90th percentile", total.delays.percentile(0.9).ms())
        Note("Timed darts · ${total.delays.size} measured from first sighting to score entry. Unedited darts may still be wrong. Automatic misses and undo are excluded.")
        Note("This session only. Restarting a leg, match or app, or removing a player, clears the report.")
        report.comparisonError?.let { Note(it) }
        if (comparison != null) {
            val visits = if (comparison.visits == 1) "1 visit" else "${comparison.visits} visits"
            Text("Same frames · $visits", color = Pal.Sky, fontFamily = Display, fontSize = 18.sp)
            val a = comparison.standard
            val b = comparison.candidate
            Metric("Board scores", "Standard", "Personal")
            Metric("Matched", a.exact.toString(), b.exact.toString())
            Metric("Different", a.wrong.toString(), b.wrong.toString())
            Metric("Missing", a.missing.toString(), b.missing.toString())
            Metric("Extra", a.extra.toString(), b.extra.toString())
            Metric("Median wait", a.delays.percentile(0.5).ms(), b.delays.percentile(0.5).ms())
            Metric("90th percentile", a.delays.percentile(0.9).ms(), b.delays.percentile(0.9).ms())
            Note("Confirmed scores compared with the edited scorecard, ignoring order and off-board misses. Standard drives the scorecard. Check each dart independently to avoid favouring it.")
        } else if (report.comparing) {
            Note("Comparing detectors. Results appear after the first completed camera visit with a board score.")
        }
        if (report.comparing || comparison != null) {
            Note("Wait measures first sighting to confirming frame. Running both detectors slows the camera. Test normal scoring delay separately.")
        }
    }
}

private fun Long?.ms() = this?.let { "$it ms" } ?: "—"

@Composable
private fun Metric(label: String, first: String, second: String? = null) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, color = Pal.Muted, fontFamily = Body, fontSize = 14.sp, modifier = Modifier.weight(1.7f))
        Text(first, color = Pal.Text, fontFamily = Display, fontSize = 15.sp, textAlign = androidx.compose.ui.text.style.TextAlign.End,
            modifier = Modifier.weight(if (second == null) 0.7f else 1f))
        if (second != null) Text(second, color = Pal.Sky, fontFamily = Display, fontSize = 15.sp, textAlign = androidx.compose.ui.text.style.TextAlign.End, modifier = Modifier.weight(1f))
    }
}

@Composable
private fun Note(text: String) = Text(text, color = Pal.Muted, fontFamily = Body, fontSize = 13.sp)
