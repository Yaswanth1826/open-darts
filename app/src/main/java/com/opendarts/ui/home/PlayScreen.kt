package com.opendarts.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Adjust
import androidx.compose.material.icons.filled.Celebration
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.opendarts.session.Category
import com.opendarts.session.GameKind
import com.opendarts.session.kinds
import com.opendarts.ui.common.DartIcon
import com.opendarts.ui.common.SectionLabel
import com.opendarts.ui.common.SetupTipsDialog
import com.opendarts.ui.common.panel
import com.opendarts.ui.theme.Body
import com.opendarts.ui.theme.Display
import com.opendarts.ui.theme.Pal

/** The Play tab: pick up a game in progress, start one fast, or choose a game mode. */
@Composable
fun PlayScreen(onMode: (GameKind) -> Unit, onQuick: () -> Unit, onResume: (() -> Unit)?, resumeDetail: String) {
    var tips by remember { mutableStateOf(false) }
    val landscape = LocalConfiguration.current.let { it.screenWidthDp > it.screenHeightDp }

    val top: @Composable () -> Unit = {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Column {
                Text("OPEN DARTS", color = Pal.Lime, fontFamily = Display, fontSize = 13.sp, letterSpacing = 3.sp)
                Text("Let's throw.", color = Pal.Text, fontFamily = Display, fontSize = 34.sp)
            }
            if (onResume != null) ResumeCard(resumeDetail.ifBlank { "Pick up the game in progress." }, onResume)
            QuickCard(onQuick)
        }
    }
    val modes: @Composable () -> Unit = {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SectionLabel("Choose your arena")
            Arena(Category.DUEL, Icons.Default.Adjust, Pal.Lime, onMode)
            Arena(Category.LAB, Icons.Default.Timer, Pal.Sky, onMode)
            Arena(Category.CROWD, Icons.Default.Celebration, Pal.Violet, onMode)
            TipsRow { tips = true }
        }
    }

    if (landscape) {
        Row(Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 14.dp), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) { top() }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) { modes() }
        }
    } else {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(22.dp)) {
            top()
            modes()
        }
    }
    if (tips) SetupTipsDialog { tips = false }
}

@Composable
private fun ResumeCard(detail: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().panel(22.dp, Pal.Raised, Pal.Lime).clickable(onClick = onClick).padding(horizontal = 18.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text("Resume game", color = Pal.Lime, fontFamily = Display, fontSize = 20.sp)
            Text(detail, color = Pal.Muted, fontFamily = Body, fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = Pal.Lime, modifier = Modifier.size(32.dp))
    }
}

@Composable
private fun QuickCard(onClick: () -> Unit) {
    // The pale lime of the dark theme is too bright for white text on a light screen, so the card turns deep green there.
    val fill = if (Pal.isDark) listOf(Color(0xFFC6F24E), Color(0xFF7FDB8A)) else listOf(Color(0xFF2F6B00), Color(0xFF4E9A18))
    val ink = if (Pal.isDark) Pal.OnLime else Color.White
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(26.dp))
            .background(Brush.linearGradient(fill)).clickable(onClick = onClick).padding(horizontal = 22.dp, vertical = 20.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text("Quick game", color = ink, fontFamily = Display, fontSize = 26.sp)
            Text("501 scored by the camera", color = ink.copy(alpha = 0.85f), fontFamily = Body, fontSize = 15.sp)
        }
        DartIcon(ink, width = 84.dp, steel = ink.copy(alpha = 0.55f))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Arena(category: Category, icon: ImageVector, accent: Color, onMode: (GameKind) -> Unit) {
    Column(Modifier.fillMaxWidth().panel(20.dp).padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Box(Modifier.size(48.dp).clip(RoundedCornerShape(14.dp)).background(accent.copy(alpha = 0.16f)), contentAlignment = Alignment.Center) {
                Icon(icon, null, tint = accent)
            }
            Column {
                Text(category.title, color = Pal.Text, fontFamily = Display, fontSize = 19.sp)
                Text(category.tagline, color = Pal.Muted, fontFamily = Body, fontSize = 13.sp, lineHeight = 17.sp)
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            category.kinds.forEach { kind ->
                Text(
                    kind.title, color = accent, fontFamily = Body, fontSize = 14.sp,
                    modifier = Modifier.clip(RoundedCornerShape(50)).background(accent.copy(alpha = 0.12f)).clickable { onMode(kind) }.padding(horizontal = 14.dp, vertical = 9.dp),
                )
            }
        }
    }
}

@Composable
private fun TipsRow(onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).clickable(onClick = onClick).padding(horizontal = 6.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(Icons.Default.Info, null, tint = Pal.Muted)
        Text("Camera setup tips", color = Pal.Muted, fontFamily = Body, fontSize = 14.sp)
    }
}
