package com.opendarts.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.opendarts.billing.AccountService
import com.opendarts.billing.Subscriptions
import com.opendarts.platform.currentPlatform
import com.opendarts.ui.camera.DetectionOptions
import com.opendarts.ui.common.SectionLabel
import com.opendarts.ui.common.SetupTipsDialog
import com.opendarts.ui.common.Segmented
import com.opendarts.ui.common.SoundSetting
import com.opendarts.ui.common.VoiceSpeed
import com.opendarts.ui.common.TopBar
import com.opendarts.ui.common.panel
import com.opendarts.ui.theme.Body
import com.opendarts.ui.theme.Display
import com.opendarts.ui.theme.Pal
import com.opendarts.session.MatchSync
import com.opendarts.ui.theme.ThemeMode
import com.opendarts.ui.theme.ThemeSetting
import com.opendarts.ui.theme.setThemeMode

@Composable
private fun PassSwitch(title: String, hint: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().panel(18.dp).padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, color = Pal.Text, fontFamily = Display, fontSize = 17.sp)
            Text(hint, color = Pal.Muted, fontFamily = Body, fontSize = 13.sp)
        }
        Switch(
            checked = checked, onCheckedChange = onChange,
            colors = SwitchDefaults.colors(checkedTrackColor = Pal.Lime, checkedThumbColor = Pal.OnLime, uncheckedTrackColor = Pal.Raised, uncheckedThumbColor = Pal.Muted, uncheckedBorderColor = Pal.Line),
        )
    }
}

@Composable
fun SettingsScreen(entitlements: AccountService, billing: Subscriptions, sync: MatchSync? = null) {
    val platform = currentPlatform()
    val soundStore = remember { SoundSetting(platform.store(SoundSetting.FILE)) }
    val themeStore = remember { platform.store(ThemeSetting.FILE) }
    val options = remember { DetectionOptions(platform.store(DetectionOptions.FILE)) }
    var sound by remember { mutableStateOf(soundStore.isOn()) }
    var themeMode by remember { mutableStateOf(ThemeSetting.mode(themeStore)) }
    var speed by remember { mutableStateOf(soundStore.speed()) }
    var requirement by remember { mutableStateOf(soundStore.fullCaller()) }
    var simulate by remember { mutableStateOf(entitlements.simulateFreePlan) }
    var tips by remember { mutableStateOf(false) }
    var photos by remember { mutableStateOf(platform.trainingPhotos) }
    var zoom by remember { mutableStateOf(options.zoomPass()) }
    var far by remember { mutableStateOf(options.farPass()) }
    var gpu by remember { mutableStateOf(options.gpu()) }
    var threads by remember { mutableStateOf(options.threads()) }
    var notices by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    val version = platform.appVersion
    Column(Modifier.fillMaxSize()) {
        TopBar("Settings", null)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            SectionLabel("Account")
            AccountSection(entitlements, billing, onDelete = { confirmDelete = true })
            if (sync != null) {
                SectionLabel("Stats backup", Modifier.padding(top = 12.dp))
                BackupChip(sync, onSignIn = {})
            }
            if (entitlements.isDebugBuild) {
                SectionLabel("Test tools (test builds only)", Modifier.padding(top = 12.dp))
                Row(Modifier.fillMaxWidth().panel(18.dp).padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Test: behave like the free plan", color = Pal.Text, fontFamily = Display, fontSize = 17.sp)
                        Text("Only in test builds. Uses your real account: sign-in, the server's free-game counter and the paywall.", color = Pal.Muted, fontFamily = Body, fontSize = 13.sp)
                    }
                    Switch(
                        checked = simulate, onCheckedChange = { simulate = it; entitlements.simulateFreePlan = it },
                        colors = SwitchDefaults.colors(checkedTrackColor = Pal.Lime, checkedThumbColor = Pal.OnLime, uncheckedTrackColor = Pal.Raised, uncheckedThumbColor = Pal.Muted, uncheckedBorderColor = Pal.Line),
                    )
                }
                Row(Modifier.fillMaxWidth().panel(18.dp).clickable { entitlements.refresh() }.padding(horizontal = 16.dp, vertical = 16.dp)) {
                    Text("Test: refresh plan from the server", color = Pal.Text, fontFamily = Display, fontSize = 17.sp)
                }
            }
            SectionLabel("Appearance", Modifier.padding(top = 12.dp))
            Column(Modifier.fillMaxWidth().panel(18.dp).padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Theme", color = Pal.Text, fontFamily = Display, fontSize = 17.sp)
                Segmented(ThemeMode.entries, themeMode, { it.label }, { themeMode = it; setThemeMode(themeStore, it) })
            }
            SectionLabel("Game", Modifier.padding(top = 12.dp))
            Row(Modifier.fillMaxWidth().panel(18.dp).padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Sound and spoken score", color = Pal.Text, fontFamily = Display, fontSize = 17.sp)
                    Text("A beep for every dart and the score read out after each visit.", color = Pal.Muted, fontFamily = Body, fontSize = 13.sp)
                }
                Switch(
                    checked = sound, onCheckedChange = { sound = it; soundStore.set(it) },
                    colors = SwitchDefaults.colors(checkedTrackColor = Pal.Lime, checkedThumbColor = Pal.OnLime, uncheckedTrackColor = Pal.Raised, uncheckedThumbColor = Pal.Muted, uncheckedBorderColor = Pal.Line),
                )
            }
            Column(Modifier.fillMaxWidth().panel(18.dp).padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Caller voice speed", color = Pal.Text, fontFamily = Display, fontSize = 17.sp)
                Segmented(VoiceSpeed.entries, speed, { it.label }, { speed = it; soundStore.setSpeed(it) })
            }
            val premium = entitlements.access().premium
            Row(Modifier.fillMaxWidth().panel(18.dp).padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Call what you need", color = if (premium) Pal.Text else Pal.Muted, fontFamily = Display, fontSize = 17.sp)
                    Text(
                        if (premium) "In X01, as a player steps up within checkout range, the caller says how much they need."
                        else "Premium: in X01, as a player steps up within checkout range, the caller says how much they need.",
                        color = Pal.Muted, fontFamily = Body, fontSize = 13.sp,
                    )
                }
                Switch(
                    checked = premium && requirement, onCheckedChange = { requirement = it; soundStore.setFullCaller(it) }, enabled = premium,
                    colors = SwitchDefaults.colors(checkedTrackColor = Pal.Lime, checkedThumbColor = Pal.OnLime, uncheckedTrackColor = Pal.Raised, uncheckedThumbColor = Pal.Muted, uncheckedBorderColor = Pal.Line),
                )
            }
            Row(Modifier.fillMaxWidth().panel(18.dp).clickable { tips = true }.padding(horizontal = 16.dp, vertical = 16.dp)) {
                Text("Camera setup tips", color = Pal.Text, fontFamily = Display, fontSize = 17.sp)
            }
            if (entitlements.isDebugBuild) {
                SectionLabel("Help improve camera scoring", Modifier.padding(top = 12.dp))
                Row(Modifier.fillMaxWidth().panel(18.dp).padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Save camera photos", color = Pal.Text, fontFamily = Display, fontSize = 17.sp)
                        Text(
                            "Off by default. When on, camera games save photos of your board to Pictures/OpenDarts/Training on this phone. Nothing is uploaded; you can delete them any time from the Gallery.",
                            color = Pal.Muted, fontFamily = Body, fontSize = 13.sp,
                        )
                    }
                    Switch(
                        checked = photos, onCheckedChange = { photos = it; platform.trainingPhotos = it },
                        colors = SwitchDefaults.colors(checkedTrackColor = Pal.Lime, checkedThumbColor = Pal.OnLime, uncheckedTrackColor = Pal.Raised, uncheckedThumbColor = Pal.Muted, uncheckedBorderColor = Pal.Line),
                    )
                }
            }
            if (entitlements.isDebugBuild) {
                SectionLabel("Detection passes (test builds only)", Modifier.padding(top = 12.dp))
                PassSwitch("Close-pair zoom", "Looks closer around each dart for a second dart touching it. Applies from the next camera game.", zoom) { zoom = it; options.setZoomPass(it) }
                PassSwitch("Far-miss pass", "Reads darts that landed far outside the board from the whole picture. Applies from the next camera game.", far) { far = it; options.setFarPass(it) }
                PassSwitch("Run on the graphics chip (GPU)", "Experimental, much faster on many phones. Falls back to the processor if the phone cannot do it. Check the scores are still right. Applies from the next camera game.", gpu) { gpu = it; options.setGpu(it) }
                Column(Modifier.fillMaxWidth().panel(18.dp).padding(horizontal = 16.dp, vertical = 12.dp)) {
                    Text("Processor threads: $threads", color = Pal.Text, fontFamily = Display, fontSize = 17.sp)
                    Text("Tap to change (1, 2, 4, 6). Your phone has 2 fast and 6 slow cores, so 2 may beat 4. Ignored on the GPU. Applies from the next camera game.", color = Pal.Muted, fontFamily = Body, fontSize = 13.sp)
                    Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (n in listOf(1, 2, 4, 6)) {
                            val on = n == threads
                            Text(
                                n.toString(), color = if (on) Pal.OnLime else Pal.Text, fontFamily = Display, fontSize = 16.sp,
                                modifier = Modifier.background(if (on) Pal.Lime else Pal.Raised, RoundedCornerShape(12.dp)).clickable { threads = n; options.setThreads(n) }.padding(horizontal = 18.dp, vertical = 8.dp),
                            )
                        }
                    }
                }
            }
            SectionLabel("About", Modifier.padding(top = 12.dp))
            Row(Modifier.fillMaxWidth().panel(18.dp).clickable { notices = true }.padding(horizontal = 16.dp, vertical = 16.dp)) {
                Text("Open-source notices and credits", color = Pal.Text, fontFamily = Display, fontSize = 17.sp)
            }
            Text("Open Darts $version", color = Pal.Muted, fontFamily = Body, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp, start = 4.dp))
        }
    }
    if (tips) SetupTipsDialog { tips = false }
    if (confirmDelete) {
        val subscribed = entitlements.access().premium && !entitlements.isDebugBuild
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete your account?") },
            text = {
                Text(
                    if (subscribed) "You have an active subscription. Deleting your account does NOT cancel it, so you would keep being charged. Cancel it in Google Play first. Games and history on this phone are kept."
                    else "This removes your account and subscription link from our server. Games and history on this phone are kept.",
                )
            },
            confirmButton = { TextButton(onClick = { confirmDelete = false; entitlements.deleteAccount() }) { Text("Delete") } },
            dismissButton = {
                Row {
                    if (subscribed) TextButton(onClick = {
                        confirmDelete = false
                        billing.manage()
                    }) { Text("Manage subscription") }
                    TextButton(onClick = { confirmDelete = false }) { Text("Cancel") }
                }
            },
        )
    }
    if (notices) {
        val text = remember { platform.noticeText() }
        AlertDialog(
            onDismissRequest = { notices = false },
            title = { Text("Credits") },
            text = { Column(Modifier.verticalScroll(rememberScrollState())) { Text(text, fontSize = 13.sp) } },
            confirmButton = { TextButton(onClick = { notices = false }) { Text("Close") } },
        )
    }
}
