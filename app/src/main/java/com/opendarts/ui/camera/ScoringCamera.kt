package com.opendarts.ui.camera

import android.os.Handler
import android.os.Looper
import com.opendarts.game.model.DartHit
import com.opendarts.geometry.BoardGeometry
import com.opendarts.geometry.Homography
import com.opendarts.geometry.Point
import com.opendarts.vision.BoardDetector
import com.opendarts.vision.BoardFit
import com.opendarts.vision.DartTracker
import com.opendarts.vision.GrayFrame
import com.opendarts.vision.TrackerEvent
import com.opendarts.vision.TrackerState
import com.opendarts.vision.ml.BoardCalibrator
import com.opendarts.vision.ml.BoardLook
import com.opendarts.vision.ml.BoardNet
import com.opendarts.vision.ml.BoardView
import com.opendarts.vision.ml.ColorFrame
import com.opendarts.vision.ml.FrameDetections
import com.opendarts.vision.ml.DartNet
import com.opendarts.vision.ml.ScoreRecheck
import com.opendarts.vision.ml.ScoreReview
import com.opendarts.vision.ml.MlDartTracker
import com.opendarts.vision.ml.MlTrackerConfig
import com.opendarts.vision.ml.SectionNet
import com.opendarts.vision.ml.SectionRead
import com.opendarts.vision.ml.SectionReader
import com.opendarts.vision.ml.TwoPassDetector
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

enum class CameraPhase { FINDING_BOARD, NOT_FOUND, TRACKING }

/** What the UI shows about the camera. [boardToPixel] and the frame size let it draw the board outline. */
data class CameraStatus(
    val phase: CameraPhase = CameraPhase.FINDING_BOARD,
    val tracker: TrackerState = TrackerState.WAITING_FOR_BOARD,
    val darts: Int = 0,
    val boardToPixel: Homography? = null,
    val frameWidth: Int = 0,
    val frameHeight: Int = 0,
    /** True while the trained network is doing the detection. */
    val usingAi: Boolean = false,
    /** How the camera sees the board (angle, size, cut-off), once the network has found it. */
    val view: BoardView? = null,
    /** A hand or arm is moving in front of the board, so darts are neither added nor taken off until it has gone. */
    val handInWay: Boolean = false,
    /** The board jumped in the picture (the phone was knocked) and its new position is still being checked. */
    val moved: Boolean = false,
    /** Training photos stored on the phone. */
    val collected: Int = 0,
    val clipStatus: String? = null,
    /** How long the last look took, in milliseconds (shown with the board outline). */
    val lookMs: Long = 0,
    val confirming: Boolean = false,
    val scoreReview: ScoreReview? = null,
    val warning: String? = null,
    /** Whether Auto reflected its latest board crop. Null outside calibrated Auto. */
    val reflected: Boolean? = null,
    val auto5: Boolean = false,
)

/**
 * Finds the board by itself (no taps) and turns camera frames into dart events on the main thread.
 *
 * With a trained network ([net]) every frame is not needed: the network is asked about twice a second and
 * a dart counts once it is seen in two looks in a row. Without a network (or after the player lines the board
 * up by hand) frames go through the classic [DartTracker] and the board is found by [BoardDetector].
 */
class ScoringCamera(
    private val store: CalibrationStore,
    private val onEvent: (TrackerEvent) -> Unit,
    private val onStatus: (CameraStatus) -> Unit,
    private val capture: DebugCapture? = null,
    private val net: DartNet? = null,
    private val collector: TrainingCollector? = null,
    private val zoomPass: Boolean = true,
    private val farPass: Boolean = true,
    private val debuggable: Boolean = false,
    private val modelName: String = "",
    /** SectionNet reads each new dart from the before and after pictures; what it does with that is [sectionMode]. [sectionLog] gets one line per dart and per correction. */
    private val sectionNet: SectionNet? = null,
    @Volatile var sectionMode: SectionMode = SectionMode.OFF,
    @Volatile var sectionMarginMm: Double = 0.0,
    private val sectionLog: ((String) -> Unit)? = null,
    /** When given, the board's corners come from BoardNet reading the picture (no calibration taps); the detector still finds the darts. */
    private val boardNet: BoardNet? = null,
    /** DartNet: one network that gives the board and the dart tips; when given it replaces both the YOLOX detector ([net]) and [boardNet]. */
    private val joint: JointNet? = null,
    private val dartNetLog: ((String) -> Unit)? = null,
    /** DartNet's second stage: moves every tip onto the exact spot at full resolution. */
    private val refiner: TipRefiner? = null,
    /** Whole-board source: BoardNet ([boardNet]) gives the board, this model names the sections that hold darts; no tip detector and no tip position. Logs to [dartNetLog]. */
    private val wholeBoard: WholeBoard? = null,
    /** The experimental tracker settings (fresh-look confirmation, two sightings for weak darts) instead of the legacy ones. */
    private val experimentalTracker: Boolean = false,
    /** The accuracy-first tracker (wins over [experimentalTracker]): no score before several fresh, settled sightings. */
    private val accuracyFirst: Boolean = false,
    /** Live-test diagnostics of the experimental tracker (confirmations with fresh/cached sightings and delay, calibration outages); goes to dartnet_log.txt. */
    private val trackerLog: ((String) -> Unit)? = null,
    private val autoSide: Boolean = false,
    private val auto5: Boolean = false,
    private val candidateNet: DartNet? = null,
    private val onComparison: (ComparisonLook?) -> Unit = {},
) {
    private val trackerConfig = when {
        accuracyFirst && autoSide -> MlTrackerConfig.AUTO_ACCURACY
        accuracyFirst -> MlTrackerConfig.ACCURACY_FIRST
        experimentalTracker -> MlTrackerConfig.EXPERIMENTAL
        else -> MlTrackerConfig.LEGACY
    }.copy(auto3 = auto5, videoRecovery = auto5, fusion = auto5, verifyPulls = auto5)
    internal val useVideo = auto5 && boardNet != null && net != null
    private val recorder = if (debuggable && useVideo) collector?.sequences("auto5") else null
    private val video = if (useVideo) VideoLoop(fast = true, cacheReference = true, recorder = recorder) else null
    private val recheck = if (useVideo) ScoreRecheck() else null
    private var reviewStart = 0L
    private var reviewFrame: FrameDetections? = null
    @Volatile private var currentReview: ScoreReview? = null
    fun stillVisible(review: ScoreReview) = mlActive && !released && !clearMlBoard.get() &&
        !searchAgain.get() && !bullOff && !searchPaused && currentReview == review

    private data class TipMove(val generation: Long, val from: Point, val to: Point)
    private val tipMoves = java.util.concurrent.ConcurrentLinkedQueue<TipMove>()

    fun reviewed(from: Point, to: Point) {
        currentReview = null
        tipMoves.add(TipMove(clearGeneration, from, to))
    }

    private var videoSample: VideoLoop.Sample? = null
    private val shaft = if (video != null && !accuracyFirst) collector?.videoModel() else null
    private val arrival = shaft?.let { VideoArrival(it::estimate, trackerLog, it::crop) }
    private val sectionReader = sectionNet?.let { SectionReader(it) }
    @Volatile private var lastTiming: String? = null
    private val detector2 = net?.let {
        TwoPassDetector(it, zoomPass = zoomPass, farPass = farPass).apply { videoWarp = auto5 }
    }
    init {
        if (arrival != null && detector2 != null) arrival.reversedTips = detector2::reversedTips
    }
    private var comparison = candidateNet?.let { DetectorComparison(it, trackerConfig, zoomPass, farPass) }
    private var sharedCorners: List<Point>? = null
    private val boardCalibrator = boardNet?.let { if (video != null) BoardCalibrator.video(it) else if (autoSide) BoardCalibrator.live(it) else BoardCalibrator(it) }
    private val jointCalibrator = joint?.let { BoardCalibrator(it) }
    private val mlTracker: MlDartTracker? = when {
        wholeBoard != null && boardCalibrator != null -> MlDartTracker({ frame: ColorFrame, _: List<Point>? -> detectSections(frame, wholeBoard, boardCalibrator) }, trackerConfig)
        joint != null -> MlDartTracker({ frame: ColorFrame, _: List<Point>? -> detectJoint(frame, joint, jointCalibrator!!) }, trackerConfig)
        detector2 != null -> MlDartTracker({ frame: ColorFrame, hint: List<Point>? ->
            val look = boardCalibrator?.let { c ->
                val started = System.currentTimeMillis()
                val sample = videoSample
                val pose = sample?.pose
                val measured = if (pose != null) BoardLook(pose.corners, c.last.quality, BoardLook.State.FLOW)
                else runCatching { c.update(frame) }.getOrNull()
                if (sample != null && pose == null) video?.measured(sample, measured)
                val details = if (sample == null) "" else " video=${sample.sequence} trackMs=${sample.trackMs} onset=${sample.onset} residual=${pose?.error}"
                boardTiming = "$measured, ${System.currentTimeMillis() - started} ms, ${(boardNet as? TfliteBoardNet)?.backend ?: "?"}$details"
                measured
            }
            val corners = look?.corners
            val found = if ((video != null && corners == null) || (autoSide && look?.state == BoardLook.State.HELD)) {
                // A held pose belongs to another frame. Preserve scored darts and wait for a valid board.
                detector2.reset()
                FrameDetections.NOTHING
            } else detector2.detect(frame, if (autoSide && boardCalibrator != null) null else hint,
                forceFresh = video != null || mlTracker?.wantsFreshLook == true,
                autoBoard = corners.takeIf { autoSide })
            sharedCorners = corners
            val sample = videoSample
            val result = if (sample != null && arrival != null) {
                arrival.read(found, mlTracker?.remembered().orEmpty(), detector2.reflected, sample.time,
                    collecting && detector2.recordFlat, arrival.weakHints(detector2.flatObservation))
            } else if (autoSide || corners == null) found else found.withCorners(corners)
            if (recheck != null) reviewFrame = result
            result
        }, trackerConfig)
        else -> null
    }.also { tracker ->
        tracker?.log = trackerLog
        if (tracker != null && video != null) {
            tracker.settledOnVideo = { tip -> videoSample?.let { video.settled(it, tip) } == true }
        }
    }

    /** One look of the whole-board source: BoardNet flattens the board, the section model names the sections that hold darts. */
    private fun detectSections(frame: ColorFrame, board: WholeBoard, calibrator: BoardCalibrator): FrameDetections {
        val started = System.currentTimeMillis()
        val look = runCatching { calibrator.update(frame) }.getOrNull()
        val corners = look?.corners
        val marks = if (corners == null) null else runCatching { board.read(frame, corners) }.getOrNull()
        val names = board.sections.joinToString(" ") { "${it.name}x${it.count}(${"%.2f".format(it.probability)})" }
        val ms = System.currentTimeMillis() - started
        jointTiming = "WholeBoard ${look ?: "no board"}, ${board.sections.size} sections, $ms ms, ${board.backend}"
        val signature = names
        if (dartNetLog != null && (signature != lastSections || ++jointLooks % 10 == 0)) {
            lastSections = signature
            dartNetLog.invoke("look ms=$ms ${board.backend} board=${look?.state?.name?.lowercase() ?: "none"} q=${"%.2f".format(look?.quality ?: 0.0)} sections=${board.sections.size} $names")
        }
        if (corners == null || marks == null) return FrameDetections.NOTHING
        return FrameDetections(corners, marks.map { it.first }, marks.map { it.second })
    }

    private var lastSections = ""

    /** One run of DartNet: the board from the position map, the darts from the tip peaks (input pixels back to frame pixels like [BoardCalibrator] does). */
    private fun detectJoint(frame: ColorFrame, net: JointNet, calibrator: BoardCalibrator): FrameDetections {
        val started = System.currentTimeMillis()
        val look = runCatching { calibrator.update(frame) }.getOrNull()
        val corners = look?.corners
        val side = maxOf(frame.width, frame.height).toDouble()
        val scale = side / net.inputSize
        val x0 = frame.width / 2.0 - side / 2
        val y0 = frame.height / 2.0 - side / 2
        val tips = if (corners == null) emptyList() else net.tips()
        jointTiming = "DartNet ${look ?: "no board"}, ${tips.size} tips, ${System.currentTimeMillis() - started} ms, ${net.backend}"
        if (dartNetLog != null && (tips.size != lastJointTips || ++jointLooks % 10 == 0)) {
            lastJointTips = tips.size
            dartNetLog.invoke("look ms=${System.currentTimeMillis() - started} ${net.backend} board=${look?.state?.name?.lowercase() ?: "none"} q=${"%.2f".format(look?.quality ?: 0.0)} tips=${tips.size} " +
                tips.joinToString(" ") { "(${"%.2f".format(it.third)})" })
        }
        if (corners == null) return FrameDetections.NOTHING
        val pixels = tips.map { Point(x0 + it.first * scale, y0 + it.second * scale) }
        val refined = if (refiner != null) refineTips(frame, corners, pixels, tips.map { it.third }) else null
        if (refined != null) {
            jointTiming += ", refined ${System.currentTimeMillis() - started} ms"
            return FrameDetections(corners, refined.map { it.first }, refined.map { it.second })
        }
        return FrameDetections(corners, pixels, tips.map { it.third })
    }

    /** Moves each tip onto the spot the refiner sees at full resolution (twice, re-centring), and drops marks the refiner says are not a tip. */
    private fun refineTips(frame: ColorFrame, corners: List<Point>, tips: List<Point>, scores: List<Float>): List<Pair<Point, Float>>? {
        val net = refiner ?: return null
        val toPixel = runCatching { Homography.fromFourPoints(BoardGeometry.MODEL_CALIBRATION_POINTS, corners) }.getOrNull() ?: return null
        val toBoard = runCatching { toPixel.inverse() }.getOrNull() ?: return null
        val kept = ArrayList<Pair<Point, Float>>()
        val notes = ArrayList<String>()
        tips.forEachIndexed { i, tip ->
            val mm = toBoard.apply(tip)
            val o = toPixel.apply(mm)
            val s = (hypot(toPixel.apply(mm.x + 1, mm.y).x - o.x, toPixel.apply(mm.x + 1, mm.y).y - o.y) + hypot(toPixel.apply(mm.x, mm.y + 1).x - o.x, toPixel.apply(mm.x, mm.y + 1).y - o.y)) / 2
            if (!s.isFinite() || s < 0.3) { kept.add(tip to scores[i]); return@forEachIndexed }
            var at = tip
            var logit = 0f
            repeat(2) {
                val r = runCatching { net.refine(frame, at.x, at.y, s) }.getOrNull() ?: return@repeat
                at = Point(at.x + r.dx, at.y + r.dy)
                logit = r.logit
            }
            notes.add("${"%.1f".format(hypot(at.x - tip.x, at.y - tip.y) / s)}mm/${"%.1f".format(logit)}")
            if (logit > REFINER_MIN_LOGIT) kept.add(at to scores[i])
        }
        if (notes.isNotEmpty()) dartNetLog?.invoke("refine shift/logit ${notes.joinToString(" ")} kept=${kept.size}/${tips.size}")
        return kept
    }
    @Volatile private var jointTiming = ""
    private var lastJointTips = -1
    private var jointLooks = 0
    @Volatile private var boardTiming = ""
    @Volatile private var mlActive = net != null || joint != null || wholeBoard != null
    @Volatile private var released = false
    private var lastLook = 0L
    private var missedLooks = 0
    private val health = BoardHealth()

    private val main = Handler(Looper.getMainLooper())
    private val detector = Executors.newSingleThreadExecutor()
    private val detecting = AtomicBoolean(false)

    @Volatile private var tracker: DartTracker? = null
    @Volatile private var fit: Homography? = null
    @Volatile private var frameSize = 0 to 0
    @Volatile private var failedAttempts = 0
    @Volatile private var useStoredCalibration = false
    private val pending = java.util.concurrent.CopyOnWriteArrayList<BoardFit>()
    private val resetRequested = AtomicBoolean(true)
    private val startRequested = AtomicBoolean(false)
    private val searchAgain = AtomicBoolean(false)
    private var lastStatus: CameraStatus? = null
    @Volatile private var lastFrame: CameraFrame? = null
    @Volatile private var lastColor: com.opendarts.vision.ml.ColorFrame? = null

    /** Keeps labelled photos of the board (at every dart, when it empties, and every few seconds) to retrain the network on real pictures. */
    var collecting: Boolean
        get() = collector?.enabled == true
        set(value) { collector?.enabled = value }
    @Volatile private var collected = collector?.count() ?: 0
    private var lastSample = 0L
    // Publish the picture and its annotations together for UI callbacks during inference.
    private data class Capture(
        val frame: com.opendarts.vision.ml.ColorFrame,
        val corners: List<Point>,
        val fit: Homography?,
        val darts: List<Point>,
        val unsettled: Boolean,
        val sequence: Long?,
    ) {
        val suffix get() = if (unsettled) "-unsettled" else ""
    }
    @Volatile private var lastCapture: Capture? = null

    /**
     * The player corrected a dart: [was] is what the camera scored (null if it saw nothing there), [now] what the player says
     * it is (null if there was no dart), [seenAt] where the camera saw it on the board in mm. The latest picture is kept with
     * both, so the network can learn from exactly the darts it got wrong.
     */
    fun saveCorrection(was: DartHit?, now: DartHit?, seenAt: Point?) {
        trackerLog?.invoke("auto5 correction at=${System.currentTimeMillis()} was=${was ?: "-"} now=${now ?: "-"} " +
            "x=${seenAt?.x} y=${seenAt?.y}")
        sectionLog?.invoke("fix was=${was ?: "-"} now=${now ?: "-"}")
        if (joint != null || wholeBoard != null) dartNetLog?.invoke("fix was=${was ?: "-"} now=${now ?: "-"} seen=${seenAt?.let { "(${"%.1f".format(it.x)},${"%.1f".format(it.y)})" } ?: "-"}")
        if (!collecting || !mlActive) return
        val shot = lastCapture ?: return
        val toPixel = shot.fit ?: return
        val fix = org.json.JSONObject().put("was", was?.toString() ?: "").put("now", now?.toString() ?: "")
        seenAt?.let { toPixel.apply(it).let { p -> fix.put("wasPixel", org.json.JSONArray().put(p.x).put(p.y)) } }
        now?.let { toPixel.apply(BoardGeometry.centreOf(it)).let { p -> fix.put("nowPixel", org.json.JSONArray().put(p.x).put(p.y)) } }
        collector?.save(shot.frame, shot.corners, shot.darts, TrainingCollector.fixNote(was?.toString(), now?.toString()) + shot.suffix, fix,
            sequenceSession = recorder?.session, sequenceFrame = shot.sequence) { n ->
            if (n >= 0) {
                collected = n
                lastStatus?.let { publish(it.copy(collected = n)) }
            }
        }
    }

    /** Saves the current frame as a training photo on the player's request, tagged with [tag], whether or not automatic collecting is on. Returns false if no frame or calibration is available. */
    fun captureNow(tag: String): Boolean {
        val shot = lastCapture ?: return false
        if (shot.corners.size != 4 || collector == null) return false
        dartNetLog?.invoke("manual-capture tag=$tag")
        collector.save(shot.frame, shot.corners, shot.darts, "manual-${tag.filter { it.isLetterOrDigit() || it == '-' }}${shot.suffix}") { n ->
            if (n >= 0) {
                collected = n
                lastStatus?.let { publish(it.copy(collected = n)) }
            }
        }
        return true
    }

    fun deleteCollected(onDone: () -> Unit) {
        collector?.clear { collected = 0; lastStatus?.let { publish(it.copy(collected = 0)) }; main.post(onDone) }
    }

    /** Saves the latest frame now (for example when a dart was misread). */
    fun saveFrame(label: String, onSaved: (String) -> Unit) {
        val frame = lastFrame
        val colour = lastColor
        if (frame == null || capture == null) { onSaved(""); return }
        // The grey picture is not built while the AI looks, and the camera has already taken the frame back: use the colour copy.
        val grey = if (mlActive && colour != null) com.opendarts.vision.GrayFrame(colour.width, colour.height, com.opendarts.vision.ml.YuvConvert.grey(colour)) else frame.gray
        capture.save(grey, label, mlTracker?.boardToPixel?.takeIf { mlActive } ?: fit, emptyList(), lastColor) { name -> main.post { onSaved(name) } }
    }

    // The main thread advances the generation. The analyzer applies each change
    // before processing a frame, using the same generation for event delivery.
    @Volatile private var clearGeneration = 0L
    private var appliedGeneration = 0L
    @Volatile private var confirmedEmptyGeneration = 0L

    @Volatile var bullOff = false

    /** Discard both queued events and every old contact after an explicit "dart is out". */
    fun confirmBullOffClear() {
        if (!mlActive) {
            startNow()
            return
        }
        confirmedEmptyGeneration = clearGeneration + 1
        clearGeneration = confirmedEmptyGeneration
        currentReview = null
        remembered = null
        trackerLog?.invoke("auto5 bull-off clear at=${System.currentTimeMillis()}")
    }

    /** Invalidate queued deliveries from the old player without assuming the board is clear. */
    fun manualHandover(): Boolean {
        if (!useVideo || !mlActive) return false
        clearGeneration++
        currentReview = null
        remembered = remembered?.retired()
        trackerLog?.invoke("auto5 manual next at=${System.currentTimeMillis()}")
        return true
    }

    /** Takes the next frame as the empty board, however busy the scene is. */
    fun startNow() {
        startRequested.set(true)
        clearMlBoard.set(true)
    }

    /** Stops the automatic search while the player lines the board up by hand. */
    @Volatile var searchPaused = false

    /** Uses a board circle the player placed over the picture (assumes the board is seen roughly square-on). */
    fun useGuide(guide: Guide) {
        mlActive = false
        val (w, h) = frameSize
        if (w == 0) return
        val scale = guide.radius * minOf(w, h) / BoardGeometry.DOUBLE_OUTER_RADIUS
        val src = BoardGeometry.CALIBRATION_POINTS
        val dst = src.map { Point(guide.x * w + scale * it.x, guide.y * h - scale * it.y) }
        useStoredCalibration = false
        failedAttempts = 0
        pending.clear()
        install(Homography.fromFourPoints(src, dst), w, h)
    }

    private var remembered: MlDartTracker.Memory? = null

    /** What the tracker knows about the darts on the board, to hand to the next camera if this screen is rebuilt. Null without the network. */
    fun memory(): MlDartTracker.Memory? = if (mlTracker == null) null else remembered

    /**
     * Starts from what an earlier camera knew ([earlier]) or, when there is none, from the [adopt] darts the game already has this
     * turn, so darts that are already on the board and already scored are not scored a second time.
     */
    fun resume(earlier: MlDartTracker.Memory?, adopt: Int) {
        val t = mlTracker ?: return
        if (earlier != null) t.restore(earlier) else t.adopt(adopt)
        comparison?.resume(earlier?.darts, adopt)
        remembered = earlier
    }

    private val ignores = java.util.concurrent.ConcurrentLinkedQueue<Point>()

    /** The player removed the dart seen at [board] (millimetres) because it was no dart: it stops counting towards the three on the board. */
    fun ignoreSpot(board: Point) {
        ignores.add(board)
    }

    /** Reacquire calibration without forgetting the current visit. */
    fun findBoardAgain() {
        mlActive = net != null || joint != null || wholeBoard != null
        missedLooks = 0
        useStoredCalibration = false
        searchAgain.set(true)
    }

    /** Uses the four-tap calibration saved by the manual calibration screen. */
    fun useManualCalibration() {
        mlActive = false
        useStoredCalibration = true
        searchAgain.set(true)
    }

    /** Turns the board model by whole segments, in case the 20 was not found at the top. */
    fun rotateBoard(degrees: Double) {
        val current = fit ?: return
        val a = Math.toRadians(degrees)
        val src = BoardGeometry.CALIBRATION_POINTS
        val dst = src.map {
            current.apply(it.x * cos(a) - it.y * sin(a), it.x * sin(a) + it.y * cos(a))
        }
        val (w, h) = frameSize
        install(Homography.fromFourPoints(src, dst), w, h)
    }

    /** Frames arrive on the analyzer thread; one bad frame or a late frame after [release] must never crash the app. */
    fun onFrame(camera: CameraFrame) {
        if (released) return
        try {
            handle(camera)
        } catch (e: Exception) {
            if (!released) android.util.Log.w("ScoringCamera", "frame skipped", e)
        }
    }

    private fun handle(camera: CameraFrame) {
        if (auto5 && !useVideo) return
        lastFrame = camera
        if (mlActive && mlTracker != null) {
            val generation = clearGeneration
            if (video == null) look(camera, mlTracker, generation)
            else video.offer(camera, System.currentTimeMillis(), searchAgain.get() || clearMlBoard.get()) { sample, rgb ->
                if (!released && mlActive) {
                    try {
                        look(null, mlTracker, generation, sample, rgb)
                    } catch (e: Exception) {
                        currentReview = null
                        recheck?.reset()
                        if (!released) android.util.Log.w("ScoringCamera", "video look skipped", e)
                    } finally {
                        videoSample = null
                    }
                }
            }
            return
        }
        val frame = camera.gray
        if (searchAgain.getAndSet(false)) {
            tracker = null
            fit = null
            pending.clear()
            failedAttempts = 0
        }
        val size = frame.width to frame.height
        if (size != frameSize) {
            frameSize = size
            tracker = null
            fit = null
            pending.clear()
        }
        var t = tracker
        if (t == null) {
            if (useStoredCalibration) tryStored(frame)
            else if (!searchPaused && detecting.compareAndSet(false, true)) detector.execute { search(frame) }
            publish(CameraStatus(if (failedAttempts >= NOT_FOUND_AFTER) CameraPhase.NOT_FOUND else CameraPhase.FINDING_BOARD, frameWidth = frame.width, frameHeight = frame.height))
            return
        }
        if (resetRequested.getAndSet(false)) t.markBoardEmpty()
        if (startRequested.getAndSet(false)) t.startNow()
        val events = t.process(frame)
        val warning = health.check(fit.takeIf { t.state == TrackerState.READY }, frame.width, frame.height, 0.0, frame::get)
        publish(CameraStatus(CameraPhase.TRACKING, t.state, t.darts, fit, frame.width, frame.height, warning = warning))
        events.forEach { event -> main.post { onEvent(event) } }
    }

    private val clearMlBoard = AtomicBoolean(false)

    private fun look(camera: CameraFrame?, tracker: MlDartTracker, generation: Long, sample: VideoLoop.Sample? = null, rgb: ColorFrame? = null) {
        if (generation != clearGeneration) return
        val now = sample?.time ?: System.currentTimeMillis()
        val rescan = searchAgain.getAndSet(false)
        // Avoid spending a full inference on a frame too early for accuracy-first to count.
        val interval = if (trackerConfig.accuracyFirst && tracker.wantsFreshLook)
            maxOf(LOOK_INTERVAL_MS, trackerConfig.minSightingGapMs) else LOOK_INTERVAL_MS
        if (!rescan && (sample == null || trackerConfig.accuracyFirst) && now - lastLook < interval) return
        // All scoring state stays on one thread. Never use an old pose across a reset.
        videoSample = when {
            rescan -> sample?.copy(pose = null, onset = null)
            tracker.remeasureBoard -> sample?.copy(pose = null)
            else -> sample
        }
        val diagnostics = collector?.diagnostics?.takeIf { auto5 && debuggable }
        detector2?.recordFlat = diagnostics != null && collecting
        reviewFrame = null
        if (rescan) recheck?.reset()
        tracker.bullOff = bullOff
        val confirmedEmpty = confirmedEmptyGeneration > appliedGeneration && confirmedEmptyGeneration <= generation
        if (appliedGeneration != generation && !confirmedEmpty) {
            recheck?.reset()
            diagnostics?.reset()
            arrival?.reset(clearDarts = true)
            tracker.manualHandover()
        }
        appliedGeneration = generation
        if (clearMlBoard.getAndSet(false) || confirmedEmpty) {
            videoSample = sample?.copy(pose = null, onset = null)
            recheck?.reset()
            diagnostics?.reset()
            arrival?.reset(clearDarts = true)
            tracker.markBoardEmpty()
            detector2?.reset()
            comparison?.clearBoard()
        }
        if (rescan || sample?.interrupted == true) {
            if (sample?.interrupted == true) {
                trackerLog?.invoke("auto5 interrupted video=${sample.sequence} reacquiring " +
                    "tickGapMs=${sample.tickGapMs} lostAlignment=${sample.lostAlignment}")
                videoSample = sample.copy(pose = null, onset = null)
            }
            diagnostics?.reset()
            arrival?.reset(clearDarts = rescan)
            missedLooks = 0
            lastCapture = null
            sharedCorners = null
            if (auto5 && !rescan) tracker.interruptVideo() else tracker.rescan()
            detector2?.reset()
            boardCalibrator?.reset()
            jointCalibrator?.reset()
            comparison?.rescan()
        }
        lastLook = now
        val colour = rgb ?: requireNotNull(camera).color()
        val convMs = System.currentTimeMillis() - now
        lastColor = colour
        frameSize = colour.width to colour.height
        resetRequested.set(false)
        startRequested.set(false)
        while (true) {
            val move = tipMoves.poll() ?: break
            if (move.generation == generation && tracker.moveReviewedTip(move.from, move.to)) recheck?.reset()
        }
        while (true) tracker.ignoreAt(ignores.poll() ?: break)
        val beforeFrame = tracker.referenceFrame
        val beforeFit = tracker.referenceFit
        val detected = tracker.process(colour, now).map { withSection(it, beforeFrame, beforeFit, colour, tracker) }
        if (released || !mlActive) return
        val pulled = detected.any { it is TrackerEvent.DartsRemoved && it.remaining == 0 }
        if (pulled) arrival?.reset(clearDarts = true)
        val earlier = arrival?.finish(now, sharedCorners != null && !tracker.handInWay && !tracker.cameraMoved &&
            tracker.state == TrackerState.READY && detected.none { it is TrackerEvent.DartsRemoved },
            tracker.hasPendingDart, detected.filterIsInstance<TrackerEvent.DartLanded>().map { it.board })
        val dart = detected.singleOrNull() as? TrackerEvent.DartLanded
        val events = if (earlier != null && dart != null) listOf(dart.copy(earlierImpact = earlier)) else detected
        video?.urgent = tracker.checkingRemoval || arrival?.pending == true || tracker.wantsFreshLook || tracker.handInWay || tracker.state != TrackerState.READY
        // Serial in opt-in debug runs so both trackers see every frame selected by the analyzer.
        // Queue before the game events so a board clear closes the same visit for both.
        comparison?.let { other ->
            val pair = runCatching { other.compare(colour, now, sharedCorners, events) }.getOrNull()
            if (pair == null) comparison = null
            main.post { if (!released) onComparison(pair) }
        }
        if (joint != null) events.forEach { if (it is TrackerEvent.DartLanded) dartNetLog?.invoke("dart ${it.hit} tip=(${"%.1f".format(it.board.x)},${"%.1f".format(it.board.y)})") }
        if (wholeBoard != null) events.forEach { if (it is TrackerEvent.DartLanded) dartNetLog?.invoke("dart ${it.hit}") }
        val unsettled = (video != null && sharedCorners == null) || arrival?.pending == true || tracker.hasPendingDart || tracker.handInWay || tracker.state != com.opendarts.vision.TrackerState.READY
        lastCapture = tracker.cornerPixels?.let {
            Capture(colour, it, tracker.boardToPixel, if (unsettled) emptyList() else tracker.dartPixels, unsettled, sample?.sequence)
        }
        if (sample != null && recorder != null) {
            recorder.result(ImpactWindows.Hint(sample.sequence,
                sharedCorners?.takeUnless { boardCalibrator?.last?.state == BoardLook.State.HELD },
                detector2?.reflected, tracker.handInWay, tracker.cameraMoved,
                tracker.hasPendingDart || arrival?.pending == true,
                events.filterIsInstance<TrackerEvent.DartLanded>().map { it.hit.toString() },
                events.any { it is TrackerEvent.DartsRemoved }))
        }
        val snapshot = tracker.memory()
        val lookMs = System.currentTimeMillis() - now
        val spent = detector2?.spent
        if (spent != null) {
            lastTiming = "look $lookMs ms: frame $convMs, same? ${spent.changeMs}, detect ${spent.detectMs}, net ${spent.netMs}x${spent.runs}, warp ${spent.warpMs} (map +${spent.mapsBuilt}/=${spent.mapsReused}); skipped ${spent.skipped}/${spent.looks}; model $modelName auto=$autoSide reflected=${detector2?.reflected}, ${(net as? TfliteDartNet)?.backend ?: "?"}, zoom ${zoomPass}, far ${farPass}" + if (boardCalibrator != null) "; $boardTiming" else ""
            if (debuggable) {
                android.util.Log.i("OpenDartsLook", "$lastTiming; extra runs zoom=${spent.zoomRuns} far=${spent.farRuns}")
                if (events.any { it is TrackerEvent.DartLanded }) trackerLog?.invoke("scoring $lastTiming")
            }
        } else if (joint != null || wholeBoard != null) {
            lastTiming = "look $lookMs ms: frame $convMs; $jointTiming"
            if (debuggable) android.util.Log.i("OpenDartsLook", lastTiming!!)
        }
        val ready = tracker.state == com.opendarts.vision.TrackerState.READY
        missedLooks = if (ready) 0 else missedLooks + 1
        val phase = when {
            ready -> CameraPhase.TRACKING
            missedLooks >= NOT_FOUND_LOOKS -> CameraPhase.NOT_FOUND
            else -> CameraPhase.FINDING_BOARD
        }
        val stable = ready && !tracker.handInWay && !tracker.cameraMoved && (video == null || sharedCorners != null)
        if (events.isNotEmpty()) reviewStart = now
        // The motion signal lingers after landing. Only a later onset is
        // another impact. Also inspect the actual intervening grey frames.
        val review = if (sample == null || bullOff || video == null) {
            recheck?.reset()
            null
        } else recheck?.observe(now, events, snapshot.darts, reviewFrame, tracker.boardToPixel,
            stable && !sample.interrupted && boardCalibrator?.last?.state != BoardLook.State.HELD,
            sample.interrupted || (sample.onset ?: 0L) > reviewStart,
            tracker.hasPendingDart || arrival?.pending == true, tracker.cornerUncertaintyMm
        ) { previous, tip -> video.stableFrames(previous, sample, tip) }
        if (recheck?.confirming == true) video?.urgent = true
        val previousReview = currentReview
        currentReview = review.takeIf { generation == clearGeneration }
        if (review != null && generation == clearGeneration &&
            (previousReview == null || previousReview.firstSeenMillis != review.firstSeenMillis ||
                previousReview.automatic != review.automatic)) {
            trackerLog?.invoke("score review proposed=${review.hit} first=${review.firstSeenMillis} at=$now " +
                "was=${review.original} frames=${review.videoFrames} strong=${review.automatic} from=${review.from} to=${review.to}")
        }
        if (diagnostics != null && detector2 != null) {
            if (!collecting || !stable || sharedCorners == null) diagnostics.reset()
            else {
                val probe = arrival?.probe
                val target = if (probe == null) tracker.inspection else {
                    val decision = when {
                        events.any { it is TrackerEvent.DartLanded } -> "landed"
                        arrival?.pending == true || tracker.hasPendingDart -> "pending"
                        else -> "dropped"
                    }
                    MlDartTracker.Inspection(probe.personal ?: probe.estimate.board, probe.confidence ?: 0f,
                        if (probe.personal != null) "fusion" else "shaft", decision)
                }
                diagnostics.observe(detector2, target, unsettled, now, lastTiming, net as? TfliteDartNet, video != null, probe, auto5)
            }
        }
        val warning = health.check(tracker.boardToPixel.takeIf { stable }, colour.width, colour.height, tracker.cornerUncertaintyMm) { x, y ->
            val i = (y * colour.width + x) * 3
            fun channel(offset: Int) = colour.rgb[i + offset].toInt() and 255
            (77 * channel(0) + 150 * channel(1) + 29 * channel(2)) shr 8
        }
        publish(CameraStatus(phase, tracker.state, tracker.darts, tracker.boardToPixel, colour.width, colour.height,
            usingAi = true, view = tracker.view.takeIf { ready }, handInWay = tracker.handInWay, moved = tracker.cameraMoved,
            collected = collected, clipStatus = recorder?.status, lookMs = lookMs, confirming = stable && (tracker.hasPendingDart || arrival?.pending == true), warning = warning,
            scoreReview = review,
            auto5 = useVideo,
            reflected = detector2?.reflected?.takeIf { autoSide && ready && sharedCorners != null &&
                boardCalibrator?.last?.state != BoardLook.State.HELD }))
        if (collecting && !unsettled) events.forEach { collect(it, colour, tracker) }
        main.post {
            if (released || generation != clearGeneration) return@post
            // A replacement camera can only inherit a score or pull the game has received.
            remembered = snapshot
            events.forEach { event ->
                onEvent(event)
                if (event is TrackerEvent.DartLanded) event.firstSeenMillis?.let { first ->
                    val videoDetails = if (sample == null) "" else
                        " first=$first frameAt=$now video=${sample.sequence} session=${recorder?.session} onset=${sample.onset}"
                    trackerLog?.invoke("score-delivered ${event.hit} firstSeenToCallbackMs=${System.currentTimeMillis() - first}$videoDetails")
                }
            }
        }
        if (collecting && !unsettled && now - lastSample >= SAMPLE_MS) collect(null, colour, tracker)
    }

    /** Reads a landed dart with SectionNet when it is on; in hybrid mode the picture decides near a wire, otherwise the score is left as it is and only logged. */
    private fun withSection(event: TrackerEvent, before: com.opendarts.vision.ml.ColorFrame?, beforeFit: Homography?, after: com.opendarts.vision.ml.ColorFrame, tracker: MlDartTracker): TrackerEvent {
        val reader = sectionReader ?: return event
        val mode = sectionMode
        if (mode == SectionMode.OFF || event !is TrackerEvent.DartLanded) return event
        val afterFit = tracker.boardToPixel
        if (before == null || beforeFit == null || afterFit == null) { sectionLog?.invoke("dart yolo=${event.hit} section=no-before"); return event }
        val reading = runCatching { reader.read(before, beforeFit, after, afterFit, event.board) }.getOrNull()
        val spent = reader.spent
        val time = "ms=${spent.totalMs} (warp ${spent.warpMs}, net ${spent.netMs}, decode ${spent.decodeMs}) ${(sectionNet as? TfliteSectionNet)?.backend ?: "?"}"
        if (reading == null) { sectionLog?.invoke("dart yolo=${event.hit} section=none $time"); return event }
        val wire = SectionRead.wireDistanceMm(event.board)
        val margin = if (sectionMarginMm < 0) tracker.cornerUncertaintyMm.coerceAtMost(AUTO_MARGIN_MAX_MM) else sectionMarginMm
        val hybrid = SectionRead.hybrid(event.hit, reading.read, event.board, margin)
        sectionLog?.invoke("dart yolo=${event.hit} section=${reading.read} hybrid=$hybrid mode=${mode.name} wire=${"%.1f".format(wire)}mm margin=${"%.1f".format(margin)}mm${if (sectionMarginMm < 0) " (auto)" else ""} strength=${"%.2f".format(reading.strength)} tip=(${"%.1f".format(event.board.x)},${"%.1f".format(event.board.y)}) $time")
        return if (mode == SectionMode.HYBRID && hybrid != event.hit) event.copy(hit = hybrid) else event
    }

    private fun collect(event: TrackerEvent?, colour: com.opendarts.vision.ml.ColorFrame, tracker: MlDartTracker) {
        val corners = tracker.cornerPixels ?: return
        val note = when {
            event == null -> "sample"
            event is TrackerEvent.DartLanded -> "dart-${event.hit.multiplier.name}-${event.hit.base}"
            event is TrackerEvent.DartsRemoved && event.remaining == 0 -> "empty"
            else -> return
        }
        lastSample = System.currentTimeMillis()
        collector?.save(colour, corners, tracker.dartPixels, note, timing = lastTiming,
            sequenceSession = recorder?.session, sequenceFrame = videoSample?.sequence) { n ->
            if (n >= 0) {
                collected = n
                lastStatus?.let { publish(it.copy(collected = n)) }
            }
        }
    }

    private fun tryStored(frame: GrayFrame) {
        val normalised = store.load(frame.height >= frame.width)
        if (normalised == null) { failedAttempts = NOT_FOUND_AFTER; return }
        val pixels = normalised.map { Point(it.x * frame.width, it.y * frame.height) }
        install(Homography.fromFourPoints(BoardGeometry.CALIBRATION_POINTS, pixels), frame.width, frame.height)
    }

    private fun search(frame: GrayFrame) {
        try {
            val found = runCatching { BoardDetector.detect(frame) }.getOrNull()
            if (tracker != null) return
            if (found == null) {
                pending.clear()
                failedAttempts++
            } else if (pending.any { found.differenceTo(it) < AGREEMENT }) {
                failedAttempts = 0
                store.save(frame.height >= frame.width, found.normalisedCorners)
                install(found.boardToPixel, frame.width, frame.height)
                pending.clear()
            } else {
                pending.add(found)
                if (pending.size > 3) pending.removeAt(0)
                failedAttempts++
            }
        } finally {
            detecting.set(false)
        }
    }
    private fun install(boardToPixel: Homography, width: Int, height: Int) {
        if (width == 0) return
        val created = runCatching { DartTracker(boardToPixel.inverse(), width, height) }.getOrNull() ?: return
        fit = boardToPixel
        resetRequested.set(true)
        startRequested.set(false)
        tracker = created
    }

    private fun publish(status: CameraStatus) {
        if (status == lastStatus) return
        lastStatus = status
        main.post { if (!released) onStatus(status) }
    }

    fun release() {
        if (released) return
        released = true
        detector.shutdown()
        if (video == null) closeModels() else video.close(::closeModels)
    }

    private fun closeModels() {
        shaft?.close()
        (net as? AutoCloseable)?.close()
        (candidateNet as? AutoCloseable)?.close()
        (sectionNet as? AutoCloseable)?.close()
        (boardNet as? AutoCloseable)?.close()
        (joint as? AutoCloseable)?.close()
        wholeBoard?.close()
        refiner?.close()
        capture?.release()
        collector?.release()
    }

    private companion object {
        /** The refiner drops a mark only when it is this sure there is no tip under it. */
        const val REFINER_MIN_LOGIT = -2f
        /** Two detections must agree to within this share of the frame's shorter side. */
        const val AGREEMENT = 0.012
        const val NOT_FOUND_AFTER = 6
        const val LOOK_INTERVAL_MS = 200L
        const val SAMPLE_MS = 6000L
        const val NOT_FOUND_LOOKS = 14
        const val AUTO_MARGIN_MAX_MM = 12.0
    }
}
