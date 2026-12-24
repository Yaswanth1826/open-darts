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
    // The darts came out of the board while a dart was being edited: the turn is passed once the editor is closed, not under the player's hands.
    var pulledWhileEditing by remember { mutableStateOf(false) }
    val showBoard = outline ?: !status.usingAi
    var guide by remember { mutableStateOf(Guide()) }
    val models = remember { TfliteDartNet.available(context) }
    var model by remember { mutableStateOf(TfliteDartNet.chosen(context)) }
    val sectionPresent = remember { TfliteSectionNet.present(context) }
    var sectionMode by remember { mutableStateOf(SectionMode.get(context)) }
    var experimentalTracker by remember { mutableStateOf(DetectionOptions.experimentalTracker(context)) }
    var sectionMargin by remember { mutableStateOf(SectionMode.margin(context)) }
    val boardNetPresent = remember { TfliteBoardNet.present(context) }
    var boardCal by remember { mutableStateOf(BoardCalMode.get(context)) }
    val jointPresent = remember { JointNet.present(context) }
    val refinerPresent = remember { TipRefiner.present(context) }
    val wholeBoardPresent = remember { WholeBoard.present(context) && boardNetPresent }
    var dartSource by remember {
        mutableStateOf(DartSource.get(context).let {
            if ((it.usesJoint && !jointPresent) || (it == DartSource.DARTNET_REFINED && !refinerPresent) || (it == DartSource.WHOLE_BOARD && !wholeBoardPresent)) DartSource.YOLOX else it
        })
    }
    val camera = remember(model, sectionMode, boardCal, dartSource, experimentalTracker) {
        ScoringCamera(
            store,
            experimentalTracker = experimentalTracker,
            trackerLog = if (experimentalTracker) DartNetLog(context)::write else null,
            onEvent = { event ->
                when (event) {
                    is TrackerEvent.DartLanded -> { markers.add(event.pixel); haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress); session.throwDart(event.hit, fromCamera = true, spot = event.board) }
                    is TrackerEvent.DartMoved -> {
                        val at = markers.indices.minByOrNull { hypot(markers[it].x - event.fromPixel.x, markers[it].y - event.fromPixel.y) }
                        if (at != null) markers[at] = event.pixel
                        session.dartMoved(event.from, event.hit, event.board)
                    }
                    is TrackerEvent.DartsRemoved -> {
                        while (markers.size > event.remaining && markers.isNotEmpty()) markers.removeAt(markers.lastIndex)
                        if (event.remaining == 0) { session.cameraDartsRemoved(); if (editing != null) pulledWhileEditing = true else session.dartsPulled() }
                    }
                }
            },
            onStatus = { status = it },
            capture = DebugCapture(context),
            net = if (dartSource == DartSource.YOLOX) TfliteDartNet.loadOrNull(context, model) else null,
            collector = collector,
            debuggable = (context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0,
            modelName = model,
            zoomPass = DetectionOptions.zoomPass(context),
            farPass = DetectionOptions.farPass(context),
            sectionNet = if (sectionPresent && sectionMode != SectionMode.OFF) TfliteSectionNet.loadOrNull(context) { SectionLog(context).write("SectionNet failed to load: $it") } else null,
            sectionMode = sectionMode,
            sectionMarginMm = SectionMode.margin(context),
            sectionLog = if (sectionPresent) SectionLog(context)::write else null,
            boardNet = if ((dartSource == DartSource.YOLOX && boardNetPresent && boardCal == BoardCalMode.AUTO) || dartSource == DartSource.WHOLE_BOARD) TfliteBoardNet.loadOrNull(context) { SectionLog(context).write("BoardNet failed to load: $it") } else null,
            joint = if (dartSource.usesJoint) JointNet.loadOrNull(context) { DartNetLog(context).write("DartNet failed to load: $it") } else null,
            refiner = if (dartSource == DartSource.DARTNET_REFINED) TipRefiner.loadOrNull(context) { DartNetLog(context).write("Tip refiner failed to load: $it") } else null,
            dartNetLog = when {
                dartSource.usesJoint -> DartNetLog(context)::write
                dartSource == DartSource.WHOLE_BOARD -> WholeBoardLog(context)::write
                else -> null
            },
            wholeBoard = if (dartSource == DartSource.WHOLE_BOARD) WholeBoard.loadOrNull(context) { WholeBoardLog(context).write("Whole-board model failed to load: $it") } else null,
        ).also {
            if (session.manualCalibration) it.useManualCalibration()
            it.resume(session.cameraMemory, adopt = game.turnHits.size)
        }
    }
    DisposableEffect(camera) {
        session.onForget = { spot ->
            camera.ignoreSpot(spot)
            val pixel = camera.pixelOf(spot)
            val dot = if (pixel == null) null else markers.indices.minByOrNull { hypot(markers[it].x - pixel.x, markers[it].y - pixel.y) }
            if (dot != null) markers.removeAt(dot)
        }
        onDispose {
            if (session.game != null && session.setup.input == InputMode.CAMERA) session.cameraMemory = camera.remembered()
            session.onForget = null
            camera.release()
        }
    }
    DisposableEffect(aligning) {
        camera.searchPaused = aligning
        onDispose { camera.searchPaused = false }
    }

    val landscape = LocalConfiguration.current.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
    val round = roundLabel(session, game) + (aimHint(game)?.takeIf { it.length <= 16 }?.let { " \u00B7 " + it.replace("  ", " ") }.orEmpty())
    val cameraBox: @Composable (Modifier) -> Unit = { modifier ->
        CameraArea(
            camera, status, markers, aligning, guide, { guide = it }, showBoard, round, session.message, game.isFinished,
            onAlign = { aligning = true }, onLock = { camera.useGuide(guide); aligning = false }, onCancelAlign = { aligning = false },
            onCalibrate = onCalibrate, onTips = { tips = true }, onMenu = { menu = true },
            zoom = zoom, zoomRange = zoomRange, onZoomRange = { low, high -> zoomRange = low..high }, onZoom = chooseZoom, modifier = modifier,
        )
    }
    val bull = session.bullOff
    LaunchedEffect(bull?.next, bull?.round, bull?.tosses?.size, session.bullOffWait) {
        if (bull != null && bull.next != null && bull.next == bull.bot && !session.bullOffWait) {
            kotlinx.coroutines.delay(1000)
            session.bullOffBot()
        }
    }
    val deleteDart = { slot: Int ->
        val was = game.turnHits.getOrNull(slot)
        val seenAt = session.spotOf(slot)
        session.editDart(slot, null)
        if (was != null) camera.saveCorrection(was, null, seenAt)
    }
    val panel: @Composable (Boolean) -> Unit = { fill ->
        if (bull != null) BullOffPanel(session, if (fill) Modifier.fillMaxHeight().verticalScroll(rememberScrollState()) else Modifier)
        else Column(if (fill) Modifier.fillMaxHeight() else Modifier) {
            CurrentCard(game, if (fill) Modifier.weight(1f) else Modifier, fill = fill, onSlot = { editing = it }, onDelete = deleteDart)
            Spacer(Modifier.height(6.dp))
            NeighbourBar(game, onPrevious = session::goBack, onNext = session::handOver)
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
        MenuItem("Rescan board") { dismiss(); camera.findBoardAgain() }
        MenuItem("Board is clear \u2013 start now", enabled = status.phase == CameraPhase.TRACKING) { dismiss(); camera.startNow() }
        MenuItem("Align board by hand") { dismiss(); aligning = true }
        MenuItem("Calibrate with 4 taps") { dismiss(); onCalibrate() }
        MenuItem((if (showBoard) "\u2713 " else "") + "Show board outline") { dismiss(); outline = !showBoard }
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
        if (jointPresent || wholeBoardPresent) {
            MenuItem("Dart source: ${dartSource.label} (tap to switch)") {
                dismiss()
                if (session.game != null && session.setup.input == InputMode.CAMERA) session.cameraMemory = camera.remembered()
                val next = DartSource.next(dartSource, jointPresent, refinerPresent, wholeBoardPresent)
                DartSource.set(context, next)
                dartSource = next
                saved = "Dart source: ${next.label}"
            }
        }
        if (models.size > 1) {
            MenuItem("Detector: ${TfliteDartNet.label(model)} (tap to switch)") {
                dismiss()
                if (session.game != null && session.setup.input == InputMode.CAMERA) session.cameraMemory = camera.remembered()
                val next = models[(models.indexOf(model) + 1) % models.size]
                TfliteDartNet.choose(context, next)
                model = next
                saved = "Detector: ${TfliteDartNet.label(next)}"
            }
        }
        if (boardNetPresent) {
            MenuItem("Calibration: ${boardCal.label} (tap to switch)") {
                dismiss()
                if (session.game != null && session.setup.input == InputMode.CAMERA) session.cameraMemory = camera.remembered()
                val next = BoardCalMode.next(boardCal)
                BoardCalMode.set(context, next)
                boardCal = next
                saved = "Calibration: ${next.label}"
            }
        }
        if (sectionPresent) {
            MenuItem("SectionNet: ${sectionMode.label} (tap to switch)") {
                dismiss()
                if (session.game != null && session.setup.input == InputMode.CAMERA) session.cameraMemory = camera.remembered()
                val next = SectionMode.next(sectionMode)
                SectionMode.set(context, next)
                sectionMode = next
                saved = "SectionNet: ${next.label}"
            }
        }
        if (sectionPresent && (context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
            MenuItem("Hybrid margin: ${SectionMode.marginLabel(sectionMargin)} (tap to change)") {
                val next = SectionMode.nextMargin(sectionMargin)
                SectionMode.setMargin(context, next)
                sectionMargin = next
                camera.sectionMarginMm = next
                saved = "Hybrid margin: ${SectionMode.marginLabel(next)}"
            }
        }
        MenuItem("Tracker: ${if (experimentalTracker) "experimental" else "legacy"} (tap to switch)") {
            dismiss()
            if (session.game != null && session.setup.input == InputMode.CAMERA) session.cameraMemory = camera.remembered()
            experimentalTracker = !experimentalTracker
            DetectionOptions.setExperimentalTracker(context, experimentalTracker)
            saved = "Tracker: ${if (experimentalTracker) "experimental" else "legacy"}"
        }
        MenuItem("Setup tips") { dismiss(); tips = true }
    }
    if (tips) SetupTipsDialog { tips = false; CameraGuide.markSeen(context) }
    LaunchedEffect(editing, pulledWhileEditing) {
        if (editing == null && pulledWhileEditing) { pulledWhileEditing = false; session.dartsPulled() }
    }
    editing?.let { slot ->
        DartEditor(
            slot, game.turnHits.getOrNull(slot), front = game.turnHits.take(slot),
            onPick = {
                val was = game.turnHits.getOrNull(slot)
                val seenAt = session.spotOf(slot)
                session.editDart(slot, it)
                if (was != it) camera.saveCorrection(was, it, seenAt)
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
private fun CameraArea(
    camera: ScoringCamera, status: CameraStatus, markers: List<Point>, aligning: Boolean, guide: Guide, onGuide: (Guide) -> Unit,
    showBoard: Boolean, round: String, message: String, finished: Boolean,
    onAlign: () -> Unit, onLock: () -> Unit, onCancelAlign: () -> Unit, onCalibrate: () -> Unit, onTips: () -> Unit,
    onMenu: () -> Unit,
    zoom: Float, zoomRange: ClosedFloatingPointRange<Float>, onZoomRange: (Float, Float) -> Unit, onZoom: (Float) -> Unit,
    modifier: Modifier,
) {
    val portrait = LocalConfiguration.current.orientation != android.content.res.Configuration.ORIENTATION_LANDSCAPE
    val zoomNow by rememberUpdatedState(zoom)
    val testBuild = (LocalContext.current.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0
    val zoomTo by rememberUpdatedState(onZoom)
    val aspect = if (status.frameWidth > 0) status.frameWidth.toFloat() / status.frameHeight else if (portrait) 0.75f else 1.3333f
    Box(modifier.clip(RoundedCornerShape(22.dp)).background(Color.Black), contentAlignment = Alignment.Center) {
        CameraPermissionGate(Modifier.fillMaxSize()) {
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
                        !finished && status.phase != CameraPhase.TRACKING -> FindingCard(status.phase == CameraPhase.NOT_FOUND, camera, onAlign, onCalibrate, onTips)
                        else -> StatusPill(status, message, showBoard || testBuild, Modifier.align(Alignment.CenterHorizontally))
                    }
                }
                ZoomButtons(zoom, zoomRange, onZoom, Modifier.align(Alignment.CenterEnd).padding(end = 10.dp))
                Row(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(10.dp), verticalAlignment = Alignment.Bottom) {
                    Box(Modifier.weight(1f, fill = false).clip(RoundedCornerShape(12.dp)).background(Color(0xB312161C)).padding(horizontal = 12.dp, vertical = 6.dp)) {
                        Text(round, color = Pal.Text, fontFamily = Display, fontSize = 15.sp, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    }
                    Box(Modifier.weight(0.01f))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OverlayButton(onClick = onMenu) { Icon(Icons.Default.MoreVert, "Menu", tint = Color.White) }
                    }
                }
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
    val text = when (status.phase) {
        CameraPhase.TRACKING -> if (status.moved) "Camera moved \u2013 checking the board, scores are kept" else if (status.handInWay) "Hand on the board" else when (status.tracker) {
            TrackerState.WAITING_FOR_BOARD -> "Scanning the empty board \u2013 keep hands clear"
            TrackerState.MOVING -> "Detecting\u2026"
            TrackerState.SETTLING -> "Hold on\u2026"
            TrackerState.READY -> coaching(status.view) ?: (message + (if (status.darts > 0) "  \u00B7  ${status.darts} on board" else ""))
        }
        else -> message
    } + if (debug && status.usingAi && status.lookMs > 0) "  \u00B7  ${status.lookMs} ms" else ""
    Box(modifier.clip(RoundedCornerShape(50)).background(Color(0xB3000000)).padding(horizontal = 16.dp, vertical = 6.dp)) {
        Text(text, color = Color.White, fontFamily = Display, fontSize = 15.sp, textAlign = TextAlign.Center, maxLines = 1)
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
