package com.opendarts.ui.home

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.opendarts.BuildConfig
import com.opendarts.billing.PlayBilling
import com.opendarts.billing.RemoteEntitlements
import com.opendarts.ui.camera.DetectionOptions
import com.opendarts.ui.camera.TfliteDartNet
import com.opendarts.ui.camera.SequenceRecorder
import com.opendarts.ui.camera.TrainingCollector
import com.opendarts.ui.common.SectionLabel
import com.opendarts.ui.common.findActivity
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
fun SettingsScreen(entitlements: RemoteEntitlements, billing: PlayBilling, sync: MatchSync? = null) {
    val context = LocalContext.current
    var sound by remember { mutableStateOf(SoundSetting.isOn(context)) }
    var themeMode by remember { mutableStateOf(ThemeSetting.mode(context)) }
    var speed by remember { mutableStateOf(SoundSetting.speed(context)) }
    var requirement by remember { mutableStateOf(SoundSetting.fullCaller(context)) }
    var simulate by remember { mutableStateOf(entitlements.simulateFreePlan) }
    var tips by remember { mutableStateOf(false) }
    var sequences by remember { mutableStateOf(SequenceRecorder.enabled(context)) }
    var photos by remember { mutableStateOf(TrainingCollector.isOn(context)) }
    var notices by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    val version = remember { runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull().orEmpty() }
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
                Segmented(ThemeMode.entries, themeMode, { it.label }, { themeMode = it; setThemeMode(context, it) })
            }
            SectionLabel("Game", Modifier.padding(top = 12.dp))
            Row(Modifier.fillMaxWidth().panel(18.dp).padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Sound and spoken score", color = Pal.Text, fontFamily = Display, fontSize = 17.sp)
                    Text("A beep for every dart and the score read out after each visit.", color = Pal.Muted, fontFamily = Body, fontSize = 13.sp)
                }
                Switch(
                    checked = sound, onCheckedChange = { sound = it; SoundSetting.set(context, it) },
                    colors = SwitchDefaults.colors(checkedTrackColor = Pal.Lime, checkedThumbColor = Pal.OnLime, uncheckedTrackColor = Pal.Raised, uncheckedThumbColor = Pal.Muted, uncheckedBorderColor = Pal.Line),
                )
            }
            Column(Modifier.fillMaxWidth().panel(18.dp).padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Caller voice speed", color = Pal.Text, fontFamily = Display, fontSize = 17.sp)
                Segmented(VoiceSpeed.entries, speed, { it.label }, { speed = it; SoundSetting.setSpeed(context, it) })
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
                    checked = premium && requirement, onCheckedChange = { requirement = it; SoundSetting.setFullCaller(context, it) }, enabled = premium,
                    colors = SwitchDefaults.colors(checkedTrackColor = Pal.Lime, checkedThumbColor = Pal.OnLime, uncheckedTrackColor = Pal.Raised, uncheckedThumbColor = Pal.Muted, uncheckedBorderColor = Pal.Line),
                )
            }
            Row(Modifier.fillMaxWidth().panel(18.dp).clickable { tips = true }.padding(horizontal = 16.dp, vertical = 16.dp)) {
                Text("Camera setup tips", color = Pal.Text, fontFamily = Display, fontSize = 17.sp)
            }
            if (entitlements.isDebugBuild) {
                CameraScoringSettings()
                SectionLabel("Help improve camera scoring", Modifier.padding(top = 12.dp))
                Row(Modifier.fillMaxWidth().panel(18.dp).padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Save camera photos", color = Pal.Text, fontFamily = Display, fontSize = 17.sp)
                        Text(
                            "Save board photos to Pictures/OpenDarts/Training on this phone. You can delete them in the Gallery. Nothing is uploaded.",
                            color = Pal.Muted, fontFamily = Body, fontSize = 13.sp,
                        )
                    }
                    Switch(
                        checked = photos, onCheckedChange = { photos = it; TrainingCollector.setOn(context, it) },
                        colors = SwitchDefaults.colors(checkedTrackColor = Pal.Lime, checkedThumbColor = Pal.OnLime, uncheckedTrackColor = Pal.Raised, uncheckedThumbColor = Pal.Muted, uncheckedBorderColor = Pal.Line),
                    )
                }
            }
            if (entitlements.isDebugBuild) {
                if (android.os.Build.VERSION.SDK_INT >= 29) {
                    Row(Modifier.fillMaxWidth().panel(18.dp).padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Save impact sequences", color = Pal.Text, fontFamily = Display, fontSize = 17.sp)
                            Text(
                                "Auto 5 only, starting next camera game. Saves short grayscale bursts of the full camera view around motion, including people in view. No audio or uploads. Up to 96 ZIP files per session in Download/OpenDarts/Sequences. Delete them in Files. Independent of photos.",
                                color = Pal.Muted, fontFamily = Body, fontSize = 13.sp,
                            )
                        }
                        Switch(
                            checked = sequences, onCheckedChange = { sequences = it; SequenceRecorder.setEnabled(context, it) },
                            colors = SwitchDefaults.colors(checkedTrackColor = Pal.Lime, checkedThumbColor = Pal.OnLime, uncheckedTrackColor = Pal.Raised, uncheckedThumbColor = Pal.Muted, uncheckedBorderColor = Pal.Line),
                        )
                    }
                }
            }
            SectionLabel("About", Modifier.padding(top = 12.dp))
            Row(Modifier.fillMaxWidth().panel(18.dp).clickable { notices = true }.padding(horizontal = 16.dp, vertical = 16.dp)) {
                Text("Open-source notices", color = Pal.Text, fontFamily = Display, fontSize = 17.sp)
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
            confirmButton = { TextButton(onClick = { confirmDelete = false; context.findActivity()?.let(entitlements::deleteAccount) }) { Text("Delete") } },
            dismissButton = {
                Row {
                    if (subscribed) TextButton(onClick = {
                        confirmDelete = false
                        val link = "https://play.google.com/store/account/subscriptions?sku=${PlayBilling.PRODUCT}&package=${context.packageName}"
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link)))
                    }) { Text("Manage subscription") }
                    TextButton(onClick = { confirmDelete = false }) { Text("Cancel") }
                }
            },
        )
    }
    if (notices) {
        val text = remember { runCatching { context.assets.open("NOTICE.txt").bufferedReader().use { it.readText() } }.getOrDefault("Notices could not be loaded.") }
        AlertDialog(
            onDismissRequest = { notices = false },
            title = { Text("Open-source notices") },
            text = { Column(Modifier.verticalScroll(rememberScrollState())) { Text(text, fontSize = 13.sp) } },
            confirmButton = { TextButton(onClick = { notices = false }) { Text("Close") } },
        )
    }
}

@Composable
internal fun CameraScoringSettings() {
    val context = LocalContext.current
    val available = remember { DetectionOptions.modelsPresent(context) }
    var options by remember { mutableStateOf(DetectionOptions.settings(context)) }
    var advanced by remember { mutableStateOf(false) }
    fun reload() { options = DetectionOptions.settings(context) }
    SectionLabel("Camera scoring", Modifier.padding(top = 12.dp))
    Column(Modifier.fillMaxWidth().panel(18.dp).padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Next camera game", modifier = Modifier.weight(1f), color = Pal.Text, fontFamily = Display, fontSize = 17.sp)
            Text("Build ${BuildConfig.VERSION_CODE}", color = Pal.Muted, fontFamily = Body, fontSize = 13.sp)
        }
        if (!available) {
            Text("Camera models missing", color = Pal.Text)
            return@Column
        }
        Text(TfliteDartNet.LABEL, color = Pal.Text, fontFamily = Body, fontSize = 14.sp)
        val summary = buildList {
            add(if (options.gpu) "GPU preferred" else "CPU")
            if (options.gpu && options.preciseGpu) add("Higher precision")
            if (options.zoom) add("Close-pair zoom")
            if (options.far) add("Far-miss")
            if (!options.zoom && !options.far) add("Extra passes off")
        }
        Text(summary.joinToString("  \u00b7  "), color = Pal.Muted, fontFamily = Body, fontSize = 13.sp)
        if (options.recommended) {
            Text("Recommended settings active", color = Pal.Lime, fontFamily = Display, fontSize = 15.sp)
        } else {
            TextButton(onClick = { DetectionOptions.useRecommended(context); reload() }) {
                Text("Use recommended settings", color = Pal.Lime, fontFamily = Display, fontSize = 16.sp)
            }
        }
    }
    if (!available) return
    TextButton(onClick = { advanced = !advanced }) {
        Text(if (advanced) "Hide advanced settings" else "Advanced camera settings", color = Pal.Text, fontFamily = Display, fontSize = 16.sp)
    }
    if (!advanced) return
    PassSwitch("Run on the graphics chip (GPU)", "Uses the processor if GPU acceleration fails.", options.gpu) {
        DetectionOptions.setGpu(context, it)
        reload()
    }
    if (options.gpu) {
        PassSwitch("Higher GPU precision", "This can slow Personal detection.", options.preciseGpu) {
            DetectionOptions.setPreciseGpu(context, it)
            reload()
        }
    }
    PassSwitch("Close-pair zoom", "Checks for a second dart close to another tip.", options.zoom) {
        DetectionOptions.setZoomPass(context, it)
        reload()
    }
    PassSwitch("Far-miss pass", "Checks the whole frame for darts far outside the board.", options.far) {
        DetectionOptions.setFarPass(context, it)
        reload()
    }
    Column(Modifier.fillMaxWidth().panel(18.dp).padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Processor threads", color = Pal.Text, fontFamily = Display, fontSize = 17.sp)
        Text("Used when the detector runs on the CPU.", color = Pal.Muted, fontFamily = Body, fontSize = 13.sp)
        Segmented(listOf(1, 2, 4, 6), options.threads, { it.toString() }, {
            DetectionOptions.setThreads(context, it)
            reload()
        })
    }
}
