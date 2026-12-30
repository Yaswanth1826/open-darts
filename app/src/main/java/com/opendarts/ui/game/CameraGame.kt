package com.opendarts.ui.game

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.LaunchedEffect
import com.opendarts.ui.setup.BullOffPanel
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.opendarts.game.engine.DartGame
import com.opendarts.game.x01.X01Game
import com.opendarts.geometry.Point
import com.opendarts.session.GameSession
import com.opendarts.session.InputMode
import com.opendarts.ui.camera.BoardOverlay
import com.opendarts.ui.camera.CalibrationStore
import com.opendarts.ui.camera.CameraPermissionGate
import com.opendarts.ui.camera.CameraPhase
import com.opendarts.ui.camera.CameraStatus
import com.opendarts.vision.ml.BoardView
import com.opendarts.vision.ml.Placement
import com.opendarts.ui.camera.CameraView
import com.opendarts.ui.camera.CameraZoom
import com.opendarts.ui.camera.DebugCapture
import com.opendarts.ui.camera.Guide
import com.opendarts.ui.camera.GuideOverlay
import com.opendarts.ui.camera.ScoringCamera
import com.opendarts.ui.camera.ClapTrigger
import com.opendarts.ui.camera.VoiceTrigger
import com.opendarts.ui.camera.SectionLog
import com.opendarts.ui.camera.BoardCalMode
import com.opendarts.ui.camera.DartNetLog
import com.opendarts.ui.camera.DartSource
import com.opendarts.ui.camera.JointNet
import com.opendarts.ui.camera.TipRefiner
import com.opendarts.ui.camera.WholeBoard
import com.opendarts.ui.camera.WholeBoardLog
import com.opendarts.ui.camera.SectionMode
import com.opendarts.ui.camera.TfliteBoardNet
import com.opendarts.ui.camera.TfliteSectionNet
import com.opendarts.ui.camera.TfliteDartNet
import com.opendarts.ui.camera.DetectionOptions
import com.opendarts.ui.camera.TrainingCollector
import com.opendarts.ui.common.CameraGuide
import com.opendarts.ui.common.SetupTipsDialog
import com.opendarts.ui.theme.Body
import com.opendarts.ui.theme.Display
import com.opendarts.ui.theme.Pal
import com.opendarts.vision.TrackerEvent
import kotlin.math.hypot
import com.opendarts.vision.TrackerState

@Composable
fun CameraGame(session: GameSession, game: DartGame<*>, onExit: () -> Unit, onCalibrate: () -> Unit) {
    ObserveGame()
    val context = LocalContext.current
    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
    val store = remember { CalibrationStore(context) }
    var status by remember { mutableStateOf(CameraStatus()) }
    // Board coordinates stay valid across a rescan or a change in camera position.
    val markers = remember { mutableStateListOf<Point>() }
    var aligning by remember { mutableStateOf(false) }
    var tips by remember { mutableStateOf(!CameraGuide.seen(context)) }
    var outline by remember { mutableStateOf<Boolean?>(null) }
    val collector = remember { TrainingCollector(context) }
    var collecting by remember { mutableStateOf(collector.enabled) }
    var zoom by remember { mutableFloatStateOf(CameraZoom.load(context)) }
    var zoomRange by remember { mutableStateOf(1f..1f) }
    val chooseZoom = { value: Float -> zoom = value.coerceIn(zoomRange.start, zoomRange.endInclusive); CameraZoom.save(context, zoom) }
    var saved by remember { mutableStateOf<String?>(null) }
    var editing by remember { mutableStateOf<Int?>(null) }
    var menu by remember { mutableStateOf(false) }
    val visitRevision = session.revision
    var confirmClear by remember(visitRevision) { mutableStateOf(false) }
    // The darts came out of the board while a dart was being edited: the turn is passed once the editor is closed, not under the player's hands.
    var pulledWhileEditing by remember { mutableStateOf(false) }
    var reviewing by remember { mutableStateOf<GameSession.RevealedDart?>(null) }
    val showBoard = outline ?: !status.usingAi
    var guide by remember { mutableStateOf(Guide()) }
    val detection = remember { DetectionOptions.settings(context) }
    val boardNetPresent = remember { TfliteBoardNet.present(context) }
    var autoMissFix by remember(game) { mutableStateOf(false) }
    val log = remember { DartNetLog(context) }
    val camera = remember {
        val detectorMode = detection.mode
        val accuracyFirst = detection.accuracyFirst
        val auto = detectorMode == DetectionOptions.DetectorMode.AUTO5 || detectorMode == DetectionOptions.DetectorMode.AUTO
        val personal = auto || detectorMode == DetectionOptions.DetectorMode.PERSONAL
        val personalAsset = DetectionOptions.personalAsset(context, detectorMode)
        var model = if (personal) personalAsset else TfliteDartNet.chosen(context)
        var primary = TfliteDartNet.loadOrNull(context, model,
            precise = detectorMode == DetectionOptions.DetectorMode.AUTO5 && detection.preciseGpu, log = log::write)
        if (personal && primary == null) {
            model = TfliteDartNet.ASSET
            primary = TfliteDartNet.loadOrNull(context, model)
            saved = if (primary != null) "Personal could not load. Using Standard." else "Detector unavailable. Using classic detection."
        }
        val compare = detectorMode == DetectionOptions.DetectorMode.COMPARE && model == TfliteDartNet.ASSET
        val boardNet = if (boardNetPresent) TfliteBoardNet.loadOrNull(context) {
            log.write("BoardNet failed to load: $it")
        } else null
        val autoSide = auto && model == personalAsset && primary != null && boardNet != null
        val auto5 = autoSide && detectorMode == DetectionOptions.DetectorMode.AUTO5
        if (auto && primary != null && model == personalAsset && boardNet == null) {
            saved = "Board tracking unavailable. Using ${TfliteDartNet.label(model)} without Auto."
        }
        if (DetectionOptions.candidatePresent(context)) {
            session.cameraReport.detectorLabel = if (primary == null) "Classic" else if (autoSide) detectorMode.label + " (" + TfliteDartNet.label(model) + ")" else TfliteDartNet.label(model)
        }
        log.write("tracker=${if (accuracyFirst) "accuracy-first" else "standard"} model=$model autoSide=$autoSide compare=$compare auto5=$auto5 requested=${detectorMode.name} gpu=${detection.gpu} zoom=${detection.zoom} far=${detection.far}")
        val candidate = if (compare && primary != null) TfliteDartNet.loadOrNull(context, personalAsset, log = log::write) else null
        var decisionId = 0L
        if (compare && candidate == null) session.cameraReport.comparisonFailed("Could not load both detectors")
        ScoringCamera(
            store,
            experimentalTracker = true,
            accuracyFirst = accuracyFirst,
            trackerLog = log::write,
            onEvent = delivery@{ event ->
                when (event) {
                    is TrackerEvent.DartLanded -> {
                        if (auto5) {
                            val current = session.game ?: return@delivery
                            val before = current.turnHits.size
                            val player = current.currentPlayerIndex
                            val result = session.acceptAutoTip(event.hit, event.board, event.firstSeenMillis, event.newImpactAfterClear)
                            log.write("auto5 game id=${++decisionId} first=${event.firstSeenMillis} at=${System.currentTimeMillis()} " +
                                "result=$result player=$player before=$before after=${current.turnHits.size} hit=${event.hit} " +
                                "x=${event.board.x} y=${event.board.y} revision=${session.revision} newImpact=${event.newImpactAfterClear}")
                            if (result == GameSession.CameraDecision.REJECTED) return@delivery
                            markers.add(event.board)
                            if (result != GameSession.CameraDecision.REVEALED)
                                haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                            return@delivery
                        }
                        markers.add(event.board)
                        haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                        session.throwDart(event.hit, fromCamera = true, spot = event.board, firstSeenMillis = event.firstSeenMillis)
                    }
                    is TrackerEvent.DartMoved -> {
                        val at = markers.indices.minByOrNull { hypot(markers[it].x - event.from.x, markers[it].y - event.from.y) }
                        if (at != null) markers[at] = event.board
                        session.dartMoved(event.from, event.hit, event.board)
                    }
                    is TrackerEvent.DartsRemoved -> {
                        while (markers.size > event.remaining && markers.isNotEmpty()) markers.removeAt(markers.lastIndex)
                        if (event.remaining == 0) {
                            val before = session.game?.currentPlayerIndex
                            val hits = session.game?.turnHits?.size
                            session.cameraDartsRemoved()
                            if (editing != null || reviewing != null) pulledWhileEditing = true else session.dartsPulled()
                            if (auto5) log.write("auto5 pull callback at=${System.currentTimeMillis()} player=$before hits=$hits next=${session.game?.currentPlayerIndex} deferred=$pulledWhileEditing")
                        }
                    }
                }
            },
            onStatus = { status = it },
            capture = DebugCapture(context),
            net = primary,
            autoSide = autoSide,
            auto5 = auto5,
            candidateNet = candidate,
            onComparison = { pair ->
                val current = session.game
                if (pair == null) session.cameraReport.comparisonFailed("Personal detector stopped")
                else if (current != null && !current.isFinished && !current.currentPlayer.isBot && session.bullOff == null) {
                    session.cameraReport.compare(pair.standard, pair.candidate)
                }
            },
            collector = collector,
            debuggable = (context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0,
            modelName = model,
            zoomPass = detection.zoom,
            farPass = detection.far,
            boardNet = boardNet,
        ).also {
            if (session.manualCalibration) it.useManualCalibration()
            it.resume(session.cameraMemory, adopt = game.turnHits.size)
        }
    }
    var voiceOn by remember { mutableStateOf(false) }
    val voice = remember {
        VoiceTrigger(context) {
            val ok = camera.captureNow("voice")
            android.widget.Toast.makeText(context, if (ok) "Captured" else "Cannot capture yet (board not calibrated)", android.widget.Toast.LENGTH_SHORT).show()
        }
    }
    var clapOn by remember { mutableStateOf(false) }
    var pendingClap by remember { mutableStateOf(false) }
    val clap = remember {
        ClapTrigger {
            val ok = camera.captureNow("clap")
            android.widget.Toast.makeText(context, if (ok) "Captured" else "Cannot capture yet (board not calibrated)", android.widget.Toast.LENGTH_SHORT).show()
        }
    }
    val micPermission = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { granted ->
        if (!granted) saved = "Microphone permission is needed for this"
        else if (pendingClap) clapOn = true
        else if (!voice.available) saved = "Speech recognition is not available on this phone"
        else voiceOn = true
    }
    androidx.lifecycle.compose.LifecycleResumeEffect(camera) {
        onPauseOrDispose { session.cancelMissReview(); session.dismissReveal() }
    }
    androidx.lifecycle.compose.LifecycleResumeEffect(voiceOn, clapOn) {
        if (voiceOn) voice.start() else if (clapOn) clap.start()
        onPauseOrDispose {
            voice.stop()
            clap.stop()
        }
    }
    DisposableEffect(camera) {
        session.onManualHandover = {
            if (camera.manualHandover()) markers.clear()
        }
        session.onForget = { spot ->
            camera.ignoreSpot(spot)
            val dot = markers.indices.minByOrNull { hypot(markers[it].x - spot.x, markers[it].y - spot.y) }
            if (dot != null && hypot(markers[dot].x - spot.x, markers[dot].y - spot.y) <= 16.0) markers.removeAt(dot)
        }
        onDispose {
            if (session.game != null && session.setup.input == InputMode.CAMERA) session.cameraMemory = camera.remembered()
            session.onForget = null
            session.onManualHandover = null
            camera.release()
        }
    }
    DisposableEffect(aligning) {
        camera.searchPaused = aligning
        onDispose { camera.searchPaused = false }
    }

    val landscape = LocalConfiguration.current.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
    val round = roundLabel(session, game) + (aimHint(game)?.takeIf { it.length <= 24 }?.let { " \u00B7 " + it.replace("  ", " ") }.orEmpty())
    val bull = session.bullOff
    val resetOnly = game.turnHits.isEmpty()
    val canClear = status.auto5 && bull == null && !game.isFinished &&
        !game.currentPlayer.isBot && (!resetOnly || status.darts > 0) && editing == null && !pulledWhileEditing
    val offer = status.missReview?.takeIf {
        status.auto5 && !aligning && !menu && !tips && editing == null && !confirmClear &&
            !pulledWhileEditing && session.canReviewMiss(it, automatic = false, now = System.currentTimeMillis())
    }
    var expired by remember(offer) { mutableStateOf(false) }
    fun correctMiss(automatic: Boolean) {
        val proposal = offer ?: return
        if (!camera.stillVisible(proposal)) return
        if (session.applyMissReview(proposal, automatic, System.currentTimeMillis())) {
            val index = markers.indexOf(proposal.from)
            if (index >= 0) markers[index] = proposal.to
            log.write("miss review applied=${proposal.hit} automatic=$automatic first=${proposal.firstSeenMillis}")
        }
    }
    LaunchedEffect(offer) {
        if (offer != null) {
            if (autoMissFix && offer.automatic) correctMiss(automatic = true)
            kotlinx.coroutines.delay((offer.observedAt + 1500 - System.currentTimeMillis()).coerceIn(0L, 1500L))
            expired = true
        }
    }
    val reversible = session.reversibleMiss
    val reveal = session.revealedDart?.takeIf {
        it.revision == visitRevision && it.slot in game.turnHits.indices && status.auto5 &&
            (reviewing === it || canClear && !aligning && !menu && !tips && !confirmClear && !status.needsClearHelp)
    }
    fun resolveVisible(asNew: Boolean) {
        val proposal = reveal ?: return
        if (session.resolveReveal(proposal, asNew)) {
            log.write("auto5 reveal first=${proposal.first} slot=${proposal.slot} asNew=$asNew hit=${proposal.hit} at=${System.currentTimeMillis()}")
        }
    }
    val cameraBox: @Composable (Modifier) -> Unit = { modifier ->
      Box(modifier) {
        CameraArea(
            camera, status, markers, aligning, guide, { guide = it }, showBoard, session.message, game.isFinished,
            onAlign = { aligning = true }, onLock = { camera.useGuide(guide); aligning = false }, onCancelAlign = { aligning = false },
            onCalibrate = onCalibrate, onTips = { tips = true },
            zoom = zoom, zoomRange = zoomRange, onZoomRange = { low, high -> zoomRange = low..high }, onZoom = chooseZoom, modifier = Modifier.fillMaxSize(),
        )
        Row(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.weight(1f)) {
                if (status.frameWidth > 0) Text(round, color = Color.White, fontFamily = Display, fontSize = 15.sp, maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    modifier = Modifier.clip(RoundedCornerShape(12.dp)).background(Color(0xB312161C)).padding(horizontal = 12.dp, vertical = 6.dp))
            }
            if (reveal != null && (!game.turnOver || game.turnHits.getOrNull(reveal.slot) != reveal.hit)) {
                Button(onClick = { reviewing = reveal }) { Text("Review ${reveal.hit.label}") }
            } else if (reversible != null && canClear && !aligning && !status.needsClearHelp) {
                Button(onClick = {
                    if (session.restoreMiss(reversible)) {
                        val index = markers.indexOf(reversible.to)
                        if (index >= 0) markers[index] = reversible.from
                        log.write("miss review reverted first=${reversible.firstSeenMillis}")
                    }
                }) { Text("Keep Miss") }
            } else if (offer != null && !expired) {
                Button(onClick = { correctMiss(automatic = false) }) {
                    Text("Miss \u2192 ${offer.hit.label}?")
                }
            } else if (canClear && status.needsClearHelp && !aligning) {
                Button(onClick = { confirmClear = true }) { Text("Board empty?") }
            }
            if (status.usingAi) CaptureMenu(camera)
            OverlayButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "Menu", tint = Color.White) }
        }
      }
    }
    LaunchedEffect(bull?.next, bull?.round, bull?.tosses?.size, session.bullOffWait) {
        if (bull != null && bull.next != null && bull.next == bull.bot && !session.bullOffWait) {
            kotlinx.coroutines.delay(1000)
            session.bullOffBot()
        }
    }
    val deleteDart = { slot: Int ->
        val was = game.turnHits.getOrNull(slot)
        val seenAt = session.spotOf(slot)
        if (session.editDart(slot, null)) camera.saveCorrection(was, null, seenAt)
    }
    val panel: @Composable (Boolean) -> Unit = { fill ->
        if (bull != null) BullOffPanel(session, if (fill) Modifier.fillMaxHeight().verticalScroll(rememberScrollState()) else Modifier)
        else Column(if (fill) Modifier.fillMaxHeight() else Modifier) {
            CurrentCard(game, if (fill) Modifier.weight(1f) else Modifier, fill = fill, onSlot = { session.cancelMissReview(); editing = it }, onDelete = deleteDart)
            Spacer(Modifier.height(6.dp))
            NeighbourBar(game, session)
        }
    }

    Column(Modifier.fillMaxSize().background(Pal.Bg).gameInsets()) {
        if (landscape) {
            Row(Modifier.weight(1f).padding(8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                cameraBox(Modifier.weight(1.15f).fillMaxHeight())
                Box(Modifier.weight(1f).fillMaxHeight()) { panel(true) }
            }
        } else {
            cameraBox(Modifier.weight(1f).fillMaxWidth().padding(start = 8.dp, end = 8.dp, top = 6.dp))
            Box(Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) { panel(false) }
        }
    }
    GameMenu(session, game, menu, onClose = { menu = false }, onExit = onExit) { dismiss ->
        if (status.auto5 && game is X01Game) {
            MenuItem((if (autoMissFix) "\u2713 " else "") + "Auto-correct new misses to doubles") {
                dismiss()
                session.cancelMissReview()
                autoMissFix = !autoMissFix
            }
        }
        if (canClear) {
            MenuItem(if (resetOnly) "Confirm clear board and reset camera" else "Confirm clear board and end turn") { dismiss(); confirmClear = true }
        }
        MenuItem("Rescan board") { dismiss(); camera.findBoardAgain() }
        MenuItem("Board is clear \u2013 start now", enabled = status.phase == CameraPhase.TRACKING) { dismiss(); camera.startNow() }
        MenuItem("Align board by hand") { dismiss(); aligning = true }
        MenuItem("Calibrate with 4 taps") { dismiss(); onCalibrate() }
        MenuItem((if (showBoard) "\u2713 " else "") + "Show board outline") { dismiss(); outline = !showBoard }
        MenuItem((if (voiceOn) "\u2713 " else "") + "Voice capture (say \"click\")") {
            dismiss()
            clapOn = false
            if (voiceOn) voiceOn = false
            else if (androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED) voiceOn = voice.available.also { if (!it) saved = "Speech recognition is not available on this phone" }
            else { pendingClap = false; micPermission.launch(android.Manifest.permission.RECORD_AUDIO) }
        }
        MenuItem((if (clapOn) "\u2713 " else "") + "Clap capture (clap twice)") {
            dismiss()
            voiceOn = false
            if (clapOn) clapOn = false
            else if (androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED) clapOn = true
            else { pendingClap = true; micPermission.launch(android.Manifest.permission.RECORD_AUDIO) }
        }
        MenuItem("Save this frame for debugging") {
            dismiss()
            camera.saveFrame("misread") { name -> saved = if (name.isEmpty()) "Could not save the frame" else "Saved to Pictures/OpenDarts" }
        }
        MenuItem((if (collecting) "\u2713 " else "") + "Save training photos to Gallery" + if (status.collected > 0) " (${status.collected})" else "") {
            dismiss(); collecting = !collecting; camera.collecting = collecting
        }
        if (status.collected > 0) {
            MenuItem("Delete training photos") {
                dismiss()
                camera.deleteCollected { saved = "Training photos deleted" }
            }
        }
        MenuItem("Setup tips") { dismiss(); tips = true }
    }
    if (reveal != null && reviewing === reveal) {
        val savedHit = game.turnHits[reveal.slot]
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { reviewing = null },
            title = { Text("Hidden dart visible") },
            text = {
                Column {
                    Text("Dart ${reveal.slot + 1} was recorded behind dart ${reveal.front + 1} as ${savedHit.label}. " +
                        "The camera now sees ${reveal.hit.label} nearby.")
                    if (savedHit != reveal.hit) {
                        androidx.compose.material3.TextButton(onClick = { resolveVisible(false) }) {
                            Text("Change dart ${reveal.slot + 1} to ${reveal.hit.label}")
                        }
                    }
                    if (!game.turnOver) {
                        androidx.compose.material3.TextButton(onClick = { resolveVisible(true) }) {
                            Text("Count ${reveal.hit.label} as a new throw")
                        }
                    }
                }
            },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = { session.dismissReveal() }) { Text("Keep score") }
            },
        )
    }
    if (confirmClear && canClear) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text(if (resetOnly) "Reset camera tracking?" else "End ${game.currentPlayer.name}'s turn?") },
            text = { Text(if (resetOnly) "Remove all darts first. The same player keeps the turn." else "Only confirm after removing all darts. Check the scores first. Unrecorded throws count as misses.") },
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = { confirmClear = false }) { Text("Cancel") }
            },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = {
                    confirmClear = false
                    if (session.confirmBoardClear(visitRevision, resetOnly)) {
                        markers.clear()
                        camera.boardIsEmpty()
                    }
                }) { Text(if (resetOnly) "Board clear, reset camera" else "Board clear, end turn") }
            },
        )
    }
    if (tips) SetupTipsDialog { tips = false; CameraGuide.markSeen(context) }
    LaunchedEffect(editing, pulledWhileEditing, reviewing, reveal) {
        if (reviewing !== reveal) reviewing = null
        if (editing == null && reviewing == null && pulledWhileEditing) {
            pulledWhileEditing = false
            session.dartsPulled()
            log.write("camera deferred pull at=${System.currentTimeMillis()} next=${game.currentPlayerIndex}")
        }
    }
    editing?.let { slot ->
        DartEditor(
            slot, game.turnHits.getOrNull(slot), front = game.turnHits.take(slot),
            onPick = {
                val was = game.turnHits.getOrNull(slot)
                val seenAt = session.spotOf(slot)
                if (session.editDart(slot, it)) camera.saveCorrection(was, it, seenAt)
            },
            onBehind = { session.dartBehind(slot, it) },
            onDismiss = { editing = null },
        )
    }
    saved?.let { msg ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { saved = null }, confirmButton = { androidx.compose.material3.TextButton(onClick = { saved = null }) { Text("OK") } }, text = { Text(msg) },
        )
    }
}

@Composable
private fun CaptureMenu(camera: ScoringCamera) {
    val context = LocalContext.current
    var open by remember { mutableStateOf(false) }
    Box {
        Button(onClick = { open = true }) { Text("\uD83D\uDCF7 Capture") }
        androidx.compose.material3.DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            listOf("double", "treble", "bull", "close-pair", "bounce-out", "wrong-score", "other").forEach { tag ->
                androidx.compose.material3.DropdownMenuItem(text = { Text(tag) }, onClick = {
                    open = false
                    val ok = camera.captureNow(tag)
                    android.widget.Toast.makeText(context, if (ok) "Captured: $tag" else "Cannot capture yet (board not calibrated)", android.widget.Toast.LENGTH_SHORT).show()
                })
            }
        }
    }
}

@Composable
private fun CameraArea(
    camera: ScoringCamera, status: CameraStatus, markers: List<Point>, aligning: Boolean, guide: Guide, onGuide: (Guide) -> Unit,
    showBoard: Boolean, message: String, finished: Boolean,
    onAlign: () -> Unit, onLock: () -> Unit, onCancelAlign: () -> Unit, onCalibrate: () -> Unit, onTips: () -> Unit,
    zoom: Float, zoomRange: ClosedFloatingPointRange<Float>, onZoomRange: (Float, Float) -> Unit, onZoom: (Float) -> Unit,
    modifier: Modifier,
) {
    val portrait = LocalConfiguration.current.orientation != android.content.res.Configuration.ORIENTATION_LANDSCAPE
    val zoomNow by rememberUpdatedState(zoom)
    val testBuild = (LocalContext.current.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0
    val zoomTo by rememberUpdatedState(onZoom)
    val aspect = if (status.frameWidth > 0) status.frameWidth.toFloat() / status.frameHeight else if (portrait) 0.75f else 1.3333f
    Box(modifier.clip(RoundedCornerShape(22.dp)).background(Color.Black), contentAlignment = Alignment.Center) {
        CameraPermissionGate(Modifier.fillMaxSize().background(Pal.Surface)) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Box(Modifier.aspectRatio(aspect).pointerInput(zoomRange) {
                    detectTransformGestures { _, _, pinch, _ -> if (pinch != 1f) zoomTo(zoomNow * pinch) }
                }) {
                    CameraView(Modifier.fillMaxSize(), zoom = zoom, onZoomRange = onZoomRange, onFrame = camera::onFrame)
                    if (aligning) GuideOverlay(guide, onGuide, Modifier.fillMaxSize()) else BoardOverlay(status, markers, Modifier.fillMaxSize(), showBoard = showBoard)
                }
                Column(Modifier.align(Alignment.TopCenter).fillMaxWidth().padding(10.dp)) {
                    when {
                        aligning -> AlignCard(onLock, onCancelAlign)
                        !finished && !status.moved && status.phase != CameraPhase.TRACKING -> FindingCard(status.phase == CameraPhase.NOT_FOUND, camera, onAlign, onCalibrate, onTips)
                        else -> StatusPill(status, message, showBoard || testBuild, Modifier.align(Alignment.CenterHorizontally))
                    }
                }
                ZoomButtons(zoom, zoomRange, onZoom, Modifier.align(Alignment.CenterEnd).padding(end = 10.dp))
            }
        }
    }
}

/** Zoom steps the camera can do, for when the board does not fit the view (zoom out) or is small (zoom in); pinching works too. */
@Composable
private fun ZoomButtons(zoom: Float, range: ClosedFloatingPointRange<Float>, onZoom: (Float) -> Unit, modifier: Modifier) {
    val steps = com.opendarts.ui.camera.CameraZoom.steps(range.start, range.endInclusive)
    if (steps.size < 2) return
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        steps.forEach { step ->
            val chosen = kotlin.math.abs(step - zoom) < 0.05f
            Box(
                Modifier.size(width = 46.dp, height = 36.dp).clip(RoundedCornerShape(18.dp))
                    .background(if (chosen) Pal.Lime else Color(0xB312161C)).clickable { onZoom(step) },
                contentAlignment = Alignment.Center,
            ) { Text(if (step < 1f) "%.1fx".format(step) else "${step.toInt()}x", color = if (chosen) Pal.OnLime else Pal.Text, fontFamily = Display, fontSize = 15.sp) }
        }
    }
}

@Composable
private fun OverlayButton(enabled: Boolean = true, onClick: () -> Unit, content: @Composable () -> Unit) {
    Box(
        Modifier.size(46.dp).clip(RoundedCornerShape(12.dp)).background(Color(0xB312161C).copy(alpha = if (enabled) 0.85f else 0.45f)).clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { content() }
}

@Composable
private fun StatusPill(status: CameraStatus, message: String, debug: Boolean, modifier: Modifier) {
    val text = when {
        status.moved -> "Camera moved · checking the board"
        status.handInWay -> "Hand on the board"
        status.confirming -> "Confirming dart…"
        status.warning != null -> status.warning
        status.phase == CameraPhase.TRACKING -> when (status.tracker) {
            TrackerState.WAITING_FOR_BOARD -> "Scanning the empty board \u2013 keep hands clear"
            TrackerState.MOVING -> "Detecting\u2026"
            TrackerState.SETTLING -> "Hold on\u2026"
            TrackerState.READY -> coaching(status.view) ?: (message + (if (status.darts > 0) "  \u00B7  ${status.darts} on board" else ""))
        }
        else -> message
    } + if (debug && status.usingAi && status.lookMs > 0) {
        val mode = if (status.auto5) "Auto 5" else "Auto 2"
        val side = when (status.reflected) {
            true -> "$mode mirrored \u00b7 "
            false -> "$mode \u00b7 "
            null -> ""
        }
        (status.clipStatus?.let { "  $it" } ?: "") + "  \u00b7  $side${status.lookMs} ms"
    } else ""
    Box(modifier.clip(RoundedCornerShape(50)).background(Color(0xB3000000)).padding(horizontal = 16.dp, vertical = 6.dp)) {
        Text(text, color = when {
            status.moved || status.warning != null && !status.confirming -> Color(0xFFFFCE83)
            status.confirming -> Color(0xFF91DAFF)
            else -> Color.White
        }, fontFamily = Display, fontSize = 15.sp, textAlign = TextAlign.Center, maxLines = 2)
    }
}

/** A short instruction when the phone is badly placed, or null when the view is fine. */
private fun coaching(view: BoardView?): String? = when (view?.placement) {
    Placement.CUT_OFF -> "Part of the board is out of view \u2013 move the phone back"
    Placement.TOO_FAR -> "Move the phone closer to the board"
    Placement.TOO_SIDEWAYS -> "Too far to the side \u2013 move the phone round in front a little"
    else -> null
}

/** Dark card over the camera while the board is not locked yet. */
@Composable
private fun FindingCard(notFound: Boolean, camera: ScoringCamera, onAlign: () -> Unit, onCalibrate: () -> Unit, onTips: () -> Unit) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Color(0xEB12161C)).padding(14.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            if (notFound) "Can't see the board clearly. Put the phone beside the board, a little to one side and facing it, with the whole board in view." else "Point the camera at the dartboard from a little to the side, with the whole board in view.",
            color = Color.White.copy(alpha = 0.92f), fontFamily = Body, fontSize = 16.sp, textAlign = TextAlign.Center,
        )
        Text("Setup tips \u203A", color = Pal.Lime, fontFamily = Display, fontSize = 17.sp, modifier = Modifier.clickable(onClick = onTips))
        if (notFound) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { camera.findBoardAgain() }) { Text("Try again", maxLines = 1) }
                OutlinedButton(onClick = onAlign) { Text("Align by hand", maxLines = 1) }
                OutlinedButton(onClick = onCalibrate) { Text("4 taps", maxLines = 1) }
            }
        }
    }
}

@Composable
private fun AlignCard(onLock: () -> Unit, onCancel: () -> Unit) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Color(0xEB12161C)).padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            "Drag the green circle onto the board and pinch to resize it until the outer ring sits on the outside edge of the doubles. The red line must point at the 20. Clear the board of darts first.",
            color = Color.White.copy(alpha = 0.92f), fontFamily = Body, fontSize = 15.sp,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = onLock, modifier = Modifier.weight(1f)) { Text("Lock board") }
            OutlinedButton(onClick = onCancel, modifier = Modifier.weight(1f)) { Text("Cancel") }
        }
    }
}
