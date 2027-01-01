package com.opendarts.vision.ml

import com.opendarts.geometry.BoardGeometry
import com.opendarts.geometry.Homography
import com.opendarts.geometry.Point
import com.opendarts.vision.TrackerEvent
import com.opendarts.vision.TrackerState
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.sqrt

private const val WOBBLE_DECAY = 0.95
private const val MOVED_FLOOR_MM = 4.0

data class MlTrackerConfig(
    /** A new dart must be seen in this many consecutive looks before it counts. */
    val confirmLooks: Int = 2,
    /** While a hand is moving in front of the board a new dart has to be seen this many looks in a row, because a hand can fool the network. */
    val confirmLooksWithHand: Int = 3,
    /** A known dart that is not seen for this many consecutive looks, after a hand has been in front of the board, has been pulled out. */
    val removeAfterMisses: Int = 3,
    /** When every dart that was known is gone at once (and a hand has been about) the board has been emptied: that is certain much sooner than a single missing dart. */
    val removeAllAfterMisses: Int = 2,
    /**
     * Nobody pulls a dart without a hand reaching in. A dart that vanishes with no hand about is the network losing it, so it is only given up after this many looks,
     * unless the picture around its tip visibly changed when it went (a hand can be too quick to be caught between two looks): then it counts as pulled like any other.
     */
    val removeAfterMissesNoHand: Int = 16,
    /** A dart that is no longer seen where it was, with no hand about, and a detection this close to it (mm): the tip is read a little differently, it is still the same dart. */
    val driftMm: Double = 16.0,
    /** Match radius for a known dart in mm. Each reading can match only one dart, even when two tips are closer. */
    val sameDartMm: Double = 8.0,
    /** Detections further than this from the bull are not darts in the board (the bezel, the logo, a hand), so they never count as a miss. */
    val ignoreBeyondMm: Double = 320.0,
    val maxDartsOnBoard: Int = 3,
    /** Corner positions are blended with the previous ones unless they jump by more than this share of the frame diagonal. */
    val smoothing: Double = 0.4,
    val jumpFraction: Double = 0.04,
    val jumpLooksToReset: Int = 2,
    /** When the board cannot be found (a hand in front of it, a blurred frame) the last fit is kept for this many looks. */
    val holdLooks: Int = 16,
    /**
     * After the camera (or the mat under the board) moved, darts cannot be taken as pulled out for this many looks (they are matched again at their board
     * positions first). Darts sit in the board and move with it, so their board positions do not change: the new fit can be trusted quickly.
     */
    val graceLooks: Int = 3,
    /** While the picture is catching up with a small camera shift, darts are placed with the exact corners of the look when they differ by more than this share of the frame diagonal. */
    val trustRawFraction: Double = 0.008,
    /** A look where more than this share of the picture changed since the last one has a hand or arm in it (a landing dart changes far less). */
    val handChangeShare: Double = 0.05,
    /** Darts are only taken as pulled out after the scene has been still for this many looks, so a hand reaching in cannot pass the turn. */
    val calmLooksToRemove: Int = 2,
    /** A new dart that has visibly changed the picture around its tip (compared with the calm picture from before) counts after this many looks. */
    val confirmLooksWithChange: Int = 1,
    /** Darts the game already has but a new tracker never saw land are taken from the board within this many calm looks, without being scored again. */
    val adoptLooks: Int = 15,
    /** After the camera moved, a known dart that is not back at its board position is the same dart if one is seen this close (mm) to where it was. */
    val reanchorMm: Double = 60.0,
    /** A dart that is not seen while another is seen this close to it (mm) may be hidden behind it, so its missing tip is no sign that it was pulled. */
    val hiddenByMm: Double = 40.0,
    /** The network is less sure of a doubtful dart than this (0..1). Real darts score well above it (nearly all above 0.75); dust, a barrel and a second copy of a dart score lower. */
    val doubtfulScore: Float = 0.6f,
    /** A new mark this close (mm) to a dart that is already known, or to a stronger mark arriving with it, may be that dart's barrel, a copy of it or dust beside it: it is doubtful too. */
    val nearDartMm: Double = 12.0,
    /** A doubtful mark counts at once when the picture visibly changed at its tip (a dart really landed there). Otherwise it needs this many looks in a row when the calm picture shows no change there... */
    val confirmLooksStatic: Int = 10,
    /** ...and this many when there is no calm picture to compare with. A weak mark beside a known dart never counts when the calm picture shows nothing new there. */
    val confirmLooksDoubtful: Int = 4,
    /** A weak mark beside a dart that was confirmed only this many looks ago is that dart seen twice, not a second dart: the next one cannot land that fast. */
    val copyLooks: Int = 4,
    /** Change 1: a look whose detections repeat an earlier network run (the picture had not changed) is no new evidence: it adds no sighting and no miss. False = the old behaviour. */
    val independentLooks: Boolean = false,
    /** Change 2 (tested, not adopted: it cost recall in the replay): the picture around a tip counts as changed when enough blocks within this many pixels changed. */
    val tipChangeRadiusPx: Double = 40.0,
    /** Change 3: a new dart is only reported after this many independent sightings, as the median of them (1 = the first look decides, as before)... */
    val commitSightings: Int = 1,
    /** ...but only for a dart whose best network score is below this (a sure mark, scored at or above it, is trusted from its first look). */
    val commitScore: Float = 1.1f,
    /** ...and when the sightings still scatter by more than this (mm from their median) it waits for more, up to [commitSightings] + [commitExtraSightings]. */
    val stableMm: Double = 3.0,
    val commitExtraSightings: Int = 2,
    /** While a new dart waits for confirmation the detector is asked for a fresh network run, even when the picture looks unchanged. */
    val freshWhilePending: Boolean = false,
    /** A corner the detector missed is moved along with the three it saw, instead of staying where the last fit had it (which freezes it when the camera or board moved). */
    val followMissingCorner: Boolean = false,
    /** A mark outside the scoring area (a Miss) needs this many sightings whatever its score: a dart still in flight, blurred above the board, reads as one on its first look. */
    val missSightings: Int = 1,
    /**
     * Accuracy-first mode: no dart is reported on its first sighting, whatever its score or the picture change at its tip. It needs [minFreshSightings]
     * sightings from real network runs on distinct frames (at least [minSightingGapMs] apart, none with a hand in the way, cached answers never count),
     * the last of them agreeing within [settleMm] of their median (a dart still in flight or wobbling does not). A tip closer to a wire than
     * [wireK] times its uncertainty (tip scatter, corner wobble and a [geometryFloorMm] floor) keeps collecting up to [maxSightings], then the
     * median is reported only once the dart settles.
     * The doubtful-mark rules (weak marks, marks beside a known dart) and hidden-dart recovery apply as before.
     */
    val accuracyFirst: Boolean = false,
    val minFreshSightings: Int = 3,
    val minSightingGapMs: Long = 250,
    val settleMm: Double = 3.0,
    val wireK: Double = 2.0,
    val geometryFloorMm: Double = 1.0,
    val maxSightings: Int = 5,
    /** Opt in only for the Auto 3 tracker. */
    val auto3: Boolean = false,
    val videoRecovery: Boolean = false,
    val fusion: Boolean = false,
    val verifyPulls: Boolean = false,
) {
    companion object {
        /** The tracker as it was before the replay-tested changes (also the default), for comparing against or switching back. */
        val LEGACY = MlTrackerConfig()
        /** Accuracy-first, opt-in: see [accuracyFirst]. */
        val ACCURACY_FIRST = MlTrackerConfig(independentLooks = true, freshWhilePending = true, followMissingCorner = true, accuracyFirst = true)
        /** Auto checks two settled sightings, with a third for uncertain wire calls. */
        val AUTO_ACCURACY = ACCURACY_FIRST.copy(minFreshSightings = 2, maxSightings = 3, settleMm = 1.5)
        /**
         * Experimental, off by default until live-validated: the best replay configuration (legacy sightings, a dart whose best score is below 0.75 needs 2 sightings),
         * fresh network runs while a dart is pending, and the missing-corner follow with its reliability refusal.
         * Repeats never confirm a dart. Removal still uses the standard timing.
         */
        val EXPERIMENTAL = MlTrackerConfig(commitSightings = 2, commitScore = 0.75f, freshWhilePending = true, followMissingCorner = true, missSightings = 2)
        val AUTO4 = EXPERIMENTAL.copy(auto3 = true, videoRecovery = true)
        val AUTO5 = AUTO4.copy(fusion = true)
        val VERIFIED = AUTO5.copy(verifyPulls = true)
    }
}

/** A dart the tracker knew about, kept so a new tracker (the screen was rebuilt, the phone turned) carries on where the old one stopped. */
data class RememberedDart(val board: Point, val ignored: Boolean, val personal: Point?) {
    constructor(board: Point, ignored: Boolean) : this(board, ignored, null)
}

/**
 * Turns network detections into dart events. Every call to [process] is one "look" at the board: darts are
 * confirmed after being seen twice in a row and removed after being missing several looks in a row, which
 * absorbs hands, flickering detections and single bad frames.
 */
class MlDartTracker(
    private val detect: (ColorFrame, List<Point>?) -> FrameDetections,
    private val config: MlTrackerConfig = MlTrackerConfig(),
) {
    /** An [ignored] mark is still matched, so it is not scored again, but it is not a dart: it takes no place of the three and is never reported. */
    private class Known(var board: Point, var pixel: Point, var seenAt: Long, var misses: Int = 0, var ignored: Boolean = false, var rematched: Boolean = true, var vanished: Boolean = false, var personal: Point? = null) {
        /** The look where the dart became known. */
        val since: Long = seenAt
        // A conflict belongs to this visit. A brief tracking loss must not
        // make either of the disputed marks a new throw.
        var disputed: List<Point> = emptyList()
    }
    /** [born] is the look where the dart was first seen, so darts confirmed together are scored in the order they landed. [best] is the highest score the network gave it. */
    private class Candidate(var board: Point, var pixel: Point, val born: Long, var seen: Int = 1, var best: Float = 1f, var bornMs: Long = 0L) {
        /** How many of the sightings came from a fresh network run and how many from a cached (repeated) one; logged for live analysis. */
        var freshSightings = 0
        var cachedSightings = 0
        var lastCountMs = bornMs
        // At most one missed inference per candidate. Neither a gap nor a cached frame is a sighting.
        var retryLook: Long? = null
        var usedRetry = false
        var ambiguous = false
        var simultaneous = false
        var nearFrameEdge = false
        var review: ContactAdvice? = null
        var correction: Point? = null
        var newImpactAfterClear = false
        fun count(fresh: Boolean) { if (fresh) freshSightings++ else cachedSightings++ }
        private val boards = arrayListOf(board)
        private val pixels = arrayListOf(pixel)

        /** The last [n] sightings all lie within [mm] of their median (the dart has stopped moving). */
        fun settled(n: Int, mm: Double): Boolean {
            if (boards.size < n) return false
            val last = boards.takeLast(n)
            val mid = median(last)
            return last.all { hypot(it.x - mid.x, it.y - mid.y) <= mm }
        }

        /** Scatter (mm) of the recent sightings around their median, as a standard-error-like figure for [n] looks. */
        fun tipSigma(): Double = spread() / sqrt(boards.size.toDouble())
        fun margin(): Double = BoardGeometry.wireMarginMm(board)
        fun sigma(cornerMm: Double, floorMm: Double): Double = sqrt(tipSigma().pow(2) + cornerMm.pow(2) + floorMm.pow(2))

        /** Another sighting: the tip is the median of the last few, so one jittery look cannot move a dart across a wire. */
        fun see(newBoard: Point, newPixel: Point) {
            boards += newBoard
            pixels += newPixel
            if (boards.size > 5) { boards.removeAt(0); pixels.removeAt(0) }
            board = median(boards)
            pixel = median(pixels)
        }

        /** The largest distance (mm) of a recent sighting from the median tip. */
        fun spread(): Double = boards.maxOf { hypot(it.x - board.x, it.y - board.y) }

        private fun median(points: List<Point>): Point {
            fun mid(values: List<Double>): Double {
                val s = values.sorted()
                return if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2]) / 2
            }
            return Point(mid(points.map { it.x }), mid(points.map { it.y }))
        }
    }
    /** A dart as read in one look: its place on the board and in the picture, and how sure the network was. */
    private data class Reading(val first: Point, val second: Point, val score: Float)

    /** Both tips must be present in this frame. A lone mark moving between
     * two nearby holes cannot prove that a second dart arrived. */
    private fun separateTips(anchor: Point, original: Reading, added: Reading): Boolean {
        val gap = minOf(dist(anchor, added.first), dist(original.first, added.first))
        val margin = BoardGeometry.wireMarginMm(added.first)
        if (gap >= TwoPassDetector.CLOSE_PAIR_MM && margin >= maxOf(2.0, cornerUncertaintyMm)) return true

        // A tight pair in the same bed can share the normal 8 mm tracking
        // radius. Require stronger evidence and agreement on the score of
        // the stationary point. The usual three fresh looks still apply.
        if (gap < 3.5 || minOf(original.score, added.score) < .80f ||
            dist(anchor, original.first) > 1.5 || margin < maxOf(1.0, cornerUncertaintyMm)) return false
        val hit = BoardGeometry.hitInPicture(anchor)
        return BoardGeometry.hitInPicture(original.first) == hit && BoardGeometry.hitInPicture(added.first) == hit
    }

    private val known = ArrayList<Known>()
    private var candidates = ArrayList<Candidate>()
    private var corners: List<Point>? = null
    private var jumps = 0
    private var jumpCorners: List<Point>? = null
    private var lost = 0
    /** Live-test diagnostics: one line per confirmed dart (fresh or cached sightings, delay) and per calibration outage; null = silent. */
    var log: ((String) -> Unit)? = null
    /** A later camera tick can veto a one-frame score, never create one. Input is a full-frame pixel. */
    var settledOnVideo: ((Point) -> Boolean)? = null
    var calibrationFailures = 0
        private set
    private var outageSince: Long? = null
    private var outageLooks = 0L
    private fun fmt(v: Double, digits: Int = 1): String { val k = 10.0.pow(digits); return (kotlin.math.round(v * k) / k).toString() }
    private var settling = false
    private var graceLooks = 0
    private var scene = SceneMotion(config.handChangeShare)
    private var calmLooks = 0
    private var interruptedWithDarts = false
    private val proof = if (config.verifyPulls) VisitProof() else null
    private val visiblePair = if (config.verifyPulls && !config.accuracyFirst) VisiblePair() else null
    private var rejectedBlanks = 0
    private var lastMeasurementRequest = 0L
    private var checkMethod = VisitProof.Method.BOARD
    // A distant miss may remain above the crop after the scoring face clears.
    // It takes no slot in a new visit and cannot score again on camera motion.
    private var croppedMiss: VisitProof.RetainedMiss? = null
    private var visibleBlankAt = -1L
    /** Request a new BoardNet fit on the next look, leaving the visit intact. */
    var remeasureBoard = false
        private set
    private var vacantLooks = 0
    private var vacantSince = 0L
    val checkingRemoval: Boolean get() = config.fusion &&
        (vacantLooks > 0 || interruptedWithDarts || rejectedBlanks in 1..3)

    /** Tracking can be interrupted by the very hand that is pulling the darts.
     * Forget tentative scores, retain the last stable picture and hand evidence.
     * A real pose shift will invalidate the raw reference in process(). */
    fun interruptVideo() {
        visiblePair?.reset()
        visibleBlankAt = -1L
        proof?.forgetClearedSpots()
        if (proof != null) vacantLooks = 0
        candidates.clear()
        history?.clear()
        if (darts > 0) interruptedWithDarts = true
    }

    private fun stopRetrying() {
        rejectedBlanks = 0
        remeasureBoard = false
    }

    private fun retryRemoval(now: Long, check: VisitProof.Check?) {
        rejectedBlanks++
        // An optical-flow anchor can remain slightly misregistered indefinitely.
        // Request a full measurement, then limit repeated attempts on a static view.
        if (rejectedBlanks == 2 || (rejectedBlanks > 2 && now - lastMeasurementRequest !in 0..2499)) {
            remeasureBoard = true
            lastMeasurementRequest = now
            log?.invoke("auto5 pull retry at=$now darts=$darts rejected=$rejectedBlanks " +
                "remaining=${check?.remaining} removed=${check?.removed} method=${check?.method}")
        }
    }

    private fun finishClearCheck() {
        visiblePair?.reset()
        stopRetrying()
        interruptedWithDarts = false
        vacantLooks = 0
    }
    private var looks = 0L
    private var lastHandLook = -1L
    private var adoptNext = 0
    private var adoptLooksLeft = 0
    private var movedLooks = 0
    data class Inspection(val board: Point, val score: Float, val reason: String, val decision: String = "dropped")
    var inspection: Inspection? = null
        private set

    private val history = if (config.auto3 && !config.accuracyFirst) ImpactHistory() else null
    private val reference = ChangeReference(radius = config.tipChangeRadiusPx)

    var state = TrackerState.WAITING_FOR_BOARD
        private set
    var boardToPixel: Homography? = null
        private set
    var view: BoardView? = null
        private set
    val darts: Int get() = known.count { !it.ignored }

    /** The camera switches to regular visits as soon as the bull-off ends. */
    var bullOff = false

    /** Accuracy-first: has this candidate earned a score? Enough fresh sightings, stopped moving, and clear of every wire (or out of patience: then it is flagged ambiguous). */
    private fun accuracyReady(c: Candidate, doubtfulLooks: Int): Boolean {
        val settleLooks = minOf(config.minFreshSightings, 5)
        if (c.seen < maxOf(doubtfulLooks, config.minFreshSightings) || c.freshSightings < config.minFreshSightings) return false
        if (!c.settled(settleLooks, config.settleMm)) return false
        if (c.margin() >= config.wireK * c.sigma(cornerUncertaintyMm, config.geometryFloorMm)) return true
        if (c.seen < config.maxSightings) return false
        c.ambiguous = true
        return true
    }

    /** True while a new dart waits to be confirmed (it may still be in flight): a photo taken now must not label it as a contact point. */
    val hasPendingDart: Boolean get() = candidates.isNotEmpty()

    /** True while a new dart waits to be confirmed: the next look should be a real network run, not a reused answer. */
    val wantsFreshLook: Boolean get() = config.freshWhilePending && candidates.isNotEmpty()

    /** The last calm picture of the board with no dart arriving, and the board fit of that look (board mm to frame pixels): the "before" for reading a dart that lands next. Read it before [process], which may replace it. */
    var referenceFrame: ColorFrame? = null
        private set
    var referenceFit: Homography? = null
        private set

    /** True from the moment the board jumped in the picture (the phone was knocked) until the new position has been checked. */
    val cameraMoved: Boolean get() = settling || movedLooks > 0

    /** True while the last look had a hand or arm moving in front of the board. */
    var handInWay = false
        private set

    private var wobblePx = 0.0

    /**
     * How far the board position may be off right now, in mm on the board: the largest recent look-to-look shift of a corner
     * (decaying), 1.3 times over, at the smallest pixel scale of the board. A knocked phone counts at least [MOVED_FLOOR_MM].
     */
    val cornerUncertaintyMm: Double
        get() {
            val fit = boardToPixel ?: return 0.0
            val centre = fit.apply(Point(0.0, 0.0))
            val pixelsPerMm = BoardGeometry.MODEL_CALIBRATION_POINTS.minOf { dist(fit.apply(it), centre) } / BoardGeometry.DOUBLE_OUTER_RADIUS
            if (pixelsPerMm <= 0.0) return 0.0
            val mm = 1.3 * wobblePx / pixelsPerMm
            return if (cameraMoved) maxOf(mm, MOVED_FLOOR_MM) else mm
        }

    /** The four calibration points (cal1..cal4) as last found, in frame pixels. */
    val cornerPixels: List<Point>? get() = corners

    /** The darts counted on the board, in frame pixels. */
    val dartPixels: List<Point> get() = known.filter { !it.ignored }.map { boardToPixel?.apply(it.board) ?: it.pixel }

    /** Where the darts known now are, for [remember] on a later tracker. */
    fun remembered(): List<RememberedDart> = known.map { RememberedDart(it.board, it.ignored, it.personal) }

    /** Move the exact reviewed anchor on the inference thread. A queued
     * correction must not attach to a later throw or revive a deleted tip. */
    fun moveReviewedTip(from: Point, to: Point): Boolean {
        val dart = known.lastOrNull() ?: return false
        if (dart.board != from || dart.ignored || dart.personal != null ||
            dist(from, to) !in 0.0..config.sameDartMm || known.dropLast(1).any { dist(it.board, to) <= config.driftMm }) return false
        dart.board = to
        boardToPixel?.let { dart.pixel = it.apply(to) }
        visiblePair?.reset()
        return true
    }

    /** In-memory only. A replacement camera needs the pre-pull view if all darts
     * were taken out during a pause. Pending scores and blank votes never transfer. */
    class Memory internal constructor(
        val darts: List<RememberedDart>, internal val images: VisitProof.Snapshot?,
        internal val croppedMiss: VisitProof.RetainedMiss?,
    ) {
        fun retired() = Memory(darts.map { it.copy(ignored = true) }, images, croppedMiss)
    }

    fun memory() = Memory(remembered(), proof?.snapshot(), croppedMiss)

    fun restore(memory: Memory) {
        remember(memory.darts)
        memory.images?.let { proof?.restore(it) }
        if (proof != null) croppedMiss = memory.croppedMiss
    }

    /** Carries on where an earlier tracker stopped: these darts are on the board and already scored, so they are matched, not scored again. */
    fun remember(darts: List<RememberedDart>) {
        finishClearCheck()
        croppedMiss = null
        visibleBlankAt = -1L
        proof?.reset()
        known.clear()
        history?.clear()
        candidates.clear()
        darts.forEach { known += Known(it.board, Point(0.0, 0.0), looks, ignored = it.ignored, personal = it.personal) }
        graceLooks = config.graceLooks
    }

    /**
     * The game has [count] darts of this turn that this tracker never saw land (the game was reopened, or switched over from the
     * keypad). The next [count] darts it confirms in the first calm looks are those darts: counted as on the board, not scored.
     */
    fun adopt(count: Int) {
        adoptNext = count
        adoptLooksLeft = if (count > 0) config.adoptLooks else 0
    }

    private fun clearObservations() {
        visiblePair?.reset()
        history?.clear()
        candidates.clear()
        reference.clear()
        referenceFrame = null
        referenceFit = null
    }

    /** Reacquire the camera fit. Scored and ignored tips belong to the board, even if its pixels change. */
    fun rescan() {
        finishClearCheck()
        visibleBlankAt = -1L
        if (darts == 0) proof?.lostView()
        clearObservations()
        state = TrackerState.WAITING_FOR_BOARD
        corners = null
        boardToPixel = null
        view = null
        jumpCorners = null
        jumps = 0
        lost = 0
        settling = false
        movedLooks = 0
        wobblePx = 0.0
        scene = SceneMotion(config.handChangeShare)
        handInWay = false
        lastHandLook = -1L
        calmLooks = 0
        graceLooks = if (known.isEmpty()) 0 else config.graceLooks
        known.forEach { it.misses = 0; it.vanished = false }
    }

    /** Forgets the darts and takes the board as empty. */
    fun markBoardEmpty() {
        finishClearCheck()
        croppedMiss = null
        visibleBlankAt = -1L
        proof?.reset()
        adopt(0)
        known.clear()
        clearObservations()
    }

    /** NEXT is a game decision. Continue matching the last player's darts until
     * they disappear, without charging them to the new player's three slots. */
    fun manualHandover() {
        finishClearCheck()
        adopt(0)
        known.forEach { it.ignored = true }
        proof?.forgetClearedSpots()
        clearObservations()
    }

    /**
     * The player says the mark at [board] is no dart (a second mark on the barrel, a bright spot): it stays known, so it is not
     * scored again, but it no longer counts towards the three darts on the board. Returns false if no mark was known there.
     */
    fun ignoreAt(board: Point): Boolean {
        val mark = known.filter { !it.ignored }.minByOrNull { dist(it.board, board) }?.takeIf { dist(it.board, board) <= config.sameDartMm * 2 } ?: return false
        mark.ignored = true
        if (darts == 0) stopRetrying()
        return true
    }

    /** One look at the board. [nowMillis] is the time of the look, used to tell a moving hand from a settled scene. */
    fun process(frame: ColorFrame, nowMillis: Long = looks * 450): List<TrackerEvent> {
        inspection = null
        remeasureBoard = false
        looks++
        val found = detect(frame, corners)
        // Camera motion moves the entire raw image. On a calibrated crop the board stays put.
        handInWay = scene.moved(found.aligned ?: frame, nowMillis)
        if (handInWay) lastHandLook = looks
        calmLooks = if (handInWay) 0 else calmLooks + 1
        val cal = completeCorners(found.corners, boardToPixel, config.followMissingCorner) ?: return lostBoard(nowMillis, "corners ${found.corners.count { it != null }}/4 or unreliable fill")
        val rawShift = corners?.let { prev -> cal.indices.maxOf { dist(cal[it], prev[it]) } } ?: 0.0
        val aligned = found.aligned != null
        val moving = aligned && rawShift > config.trustRawFraction * hypot(frame.width.toDouble(), frame.height.toDouble())
        if (moving) {
            if (darts == 0) proof?.lostView()
            // Previous raw pixels cannot prove an impact or removal after a camera shift.
            reference.clear()
            referenceFrame = null
            referenceFit = null
            graceLooks = config.graceLooks
            known.forEach { it.misses = 0; it.vanished = false }
        }
        wobblePx = if (moving) 0.0 else maxOf(rawShift, wobblePx * WOBBLE_DECAY)
        val smoothed = fit(cal, frame, aligned) ?: return lostBoard(nowMillis, "implausible corners")
        if (outageSince != null) {
            log?.invoke("calibration restored after ${looks - outageLooks} looks, ${nowMillis - outageSince!!}ms; ${known.size} darts kept")
            outageSince = null
        }
        lost = 0
        if (settling) return emptyList()
        if (graceLooks > 0) graceLooks--
        var closing = false
        if (movedLooks > 0) { movedLooks--; closing = movedLooks == 0 }
        val holding = movedLooks > 0
        if (adoptLooksLeft > 0 && !handInWay && --adoptLooksLeft == 0) adoptNext = 0
        val diagonal = hypot(frame.width.toDouble(), frame.height.toDouble())
        val off = cal.indices.maxOf { dist(cal[it], corners!![it]) } / diagonal
        val fit = if (off > config.trustRawFraction) runCatching { Homography.fromFourPoints(BoardGeometry.MODEL_CALIBRATION_POINTS, cal) }.getOrNull() ?: smoothed else smoothed
        state = TrackerState.READY
        val toBoard = fit.inverse()
        boardToPixel = fit
        view = PlacementAdvisor.assess(fit, frame.width, frame.height)

        val seenNow = found.darts.mapIndexedNotNull { i, pixel ->
            val board = toBoard.apply(pixel)
            if (hypot(board.x, board.y) <= config.ignoreBeyondMm) Reading(board, pixel, found.strengthOf(i)) else null
        }.toMutableList()

        val events = ArrayList<TrackerEvent>()
        val unmatched = seenNow.toMutableList()
        croppedMiss?.let { miss ->
            unmatched.removeAll { dist(it.first, miss.board) <= config.driftMm }
        }

        var removed = 0
        val unseen = ArrayList<Known>()
        // The closest pairs are matched first. Going dart by dart would let a dart take the reading of its neighbour a few mm away,
        // and when that first dart is pulled its mark would live on in the neighbour's reading while the neighbour itself was dropped.
        // A corrected contact and the visible barrel end are one physical dart.
        // Match a repeat of that specific barrel without increasing the normal match radius.
        val pairs = known.flatMap { dart -> unmatched.map {
            val raw = dart.personal?.let { p -> dist(p, it.first) } ?: Double.MAX_VALUE
            val distance = dist(it.first, dart.board)
            Triple(dart, it, if (raw <= 3.0) minOf(distance, raw) else distance)
        } }.filter { it.third <= config.sameDartMm }.sortedBy { it.third }
        val taken = HashSet<Known>()
        for ((dart, reading, _) in pairs) {
            if (dart in taken || reading !in unmatched) continue
            taken += dart
            unmatched.remove(reading)
            dart.misses = 0
            if (proof == null || !handInWay) dart.seenAt = looks
            dart.rematched = true
            dart.vanished = false
        }
        // A shaft correction saved two coordinates for one throw. If both turn
        // up together, neither is an exposed second tip. Match real tracks first.
        if (proof != null && unmatched.isNotEmpty()) unmatched.removeAll { mark ->
            taken.any { dart -> dart.personal?.let { raw ->
                dist(mark.first, raw) <= 3.0 || dist(mark.first, dart.board) <= 3.0
            } == true }
        }
        val held = found.heldDarts.map { toBoard.apply(it) }.toMutableList()
        fun hold(board: Point): Boolean {
            val tip = held.minByOrNull { dist(it, board) } ?: return false
            return dist(tip, board) <= config.sameDartMm && held.remove(tip)
        }
        val independent = found.fresh || !config.independentLooks
        for (dart in known.toList()) if (dart !in taken) {
            if (hold(dart.board)) continue
            if (!handInWay && independent) dart.misses++
            unseen += dart
        }
        val steady = !handInWay && !settling && graceLooks == 0 && off <= config.trustRawFraction
        if (!aligned || !steady || moving) proof?.forgetClearedSpots()
        if (!aligned || !steady || moving) history?.clear()
        val retry = aligned && steady && found.fresh && candidates.isNotEmpty()
        val change = if (steady && (retry || unmatched.isNotEmpty() || unseen.isNotEmpty())) reference.compare(frame) else null
        // No hand has been near a dart that is suddenly read somewhere else a little further off: the same dart, not a new one.
        // Unless the picture changed there: a dart that has just landed next to it also shows up as a new mark, and it is not the old dart moving.
        var shiftedContacts = emptyList<Point>()
        if (!handInWay && (proof == null || !moving && found.fresh)) for (dart in unseen) {
            if (lastHandLook > dart.seenAt) continue
            val near = unmatched.minByOrNull { dist(it.first, dart.board) } ?: continue
            if (dist(near.first, dart.board) > config.driftMm) continue
            if (change?.around(near.second) == true) continue
            unmatched.remove(near)
            // A single off-centre mark can be either tip while the pair overlaps.
            // Preserve the scored anchor until separate marks resolve their identities.
            if (proof == null) {
                dart.personal = null
                dart.board = near.first
                dart.pixel = near.second
            } else if (unmatched.isNotEmpty()) {
                // A second mark close to this provisional match could be the
                // same shaft. Keep the usual neighbour guard at both positions.
                shiftedContacts = shiftedContacts + near.first
            }
            dart.misses = 0
            dart.seenAt = looks
            dart.rematched = true
            dart.vanished = false
        }

        val needed = if (handInWay) config.confirmLooksWithHand else config.confirmLooks
        // A dart that is not seen and whose tip has visibly left the picture is gone, hand or no hand. Not when another dart is
        // right beside it: one that landed there may just be hiding it.
        for (dart in unseen) {
            if (dart.seenAt == looks) continue
            if (seenNow.any { dist(it.first, dart.board) <= config.hiddenByMm }) dart.vanished = false
            else if (change != null && change.around(fit.apply(dart.board))) dart.vanished = true
        }
        fun fresh(pixel: Point) = change != null && change.around(pixel)
        // A doubtful mark (the network is unsure of it, or it sits right beside a dart that is already known) is dust, a barrel or a copy of that dart
        // unless the picture changed at its tip. Without that proof it has to be seen for many looks in a row, and a weak mark beside a dart never
        // counts while the calm picture shows nothing new there: a dart that really lands changes the picture.
        fun looksNeeded(board: Point, best: Float): Int {
            val weak = best < config.doubtfulScore
            val beside = known.any { dist(it.board, board) <= config.nearDartMm } ||
                shiftedContacts.any { dist(it, board) <= config.nearDartMm }
            return when {
                !weak && !beside -> needed
                change == null -> maxOf(needed, config.confirmLooksDoubtful)
                weak && beside -> Int.MAX_VALUE
                else -> maxOf(needed, config.confirmLooksStatic)
            }
        }
        // Change 3: the score is provisional until enough independent sightings agree; it is then the median of them, not the first prediction.
        fun stable(c: Candidate): Boolean {
            val outside = hypot(c.board.x, c.board.y) > BoardGeometry.DOUBLE_OUTER_RADIUS
            // A hand can carry a dart along the very edge of the camera view.
            // It must actually settle before it can consume a slot as a miss.
            if (c.nearFrameEdge && (c.freshSightings < 3 || !c.settled(3, 1.5) ||
                    nowMillis - c.bornMs < 350)) return false
            val sightings = maxOf(if (c.best < config.commitScore) config.commitSightings else 1, if (outside) config.missSightings else 1)
            if (config.auto3 && aligned) {
                // A weak echo beside a scored tip must settle. Repeating an
                // oscillating barrel mark must never bypass the spread check.
                if (c.best < config.doubtfulScore && known.any { dist(it.board, c.board) <= config.driftMm } &&
                    (!c.settled(2, 1.5) || c.spread() > config.stableMm)) return false
                if (c.simultaneous && (c.freshSightings < 3 || !c.settled(2, 1.5))) return false
                // Spend another look only for an on-board wire call.
                if (!outside && c.margin() < .8 && c.freshSightings < 2) return false
            }
            return c.seen >= sightings && (sightings <= 1 || c.seen >= sightings + config.commitExtraSightings || c.spread() <= config.stableMm)
        }
        fun copyOfNewDart(board: Point, best: Float) = best < config.doubtfulScore && known.any { looks - it.since <= config.copyLooks && dist(it.board, board) <= config.nearDartMm }
        val next = ArrayList<Candidate>()
        val confirmed = ArrayList<Candidate>()
        if (log != null && !handInWay && (unmatched.isNotEmpty() || unseen.isNotEmpty())) {
            val fresh = if (found.fresh) "fresh" else "cached"
            val read = unmatched.joinToString(" ") { (b, p, s) ->
                val near = known.minByOrNull { dist(it.board, b) }?.let { " near=${fmt(dist(it.board, b))}mm${if (it.ignored) "(ignored)" else ""}" } ?: ""
                "new(${fmt(b.x)},${fmt(b.y)} s=${fmt(s.toDouble(), 2)}$near${if (candidates.any { dist(it.board, b) <= config.sameDartMm }) " pending" else ""})"
            }
            val gone = unseen.joinToString(" ") { "unseen(${fmt(it.board.x)},${fmt(it.board.y)} misses=${it.misses})" }
            log?.invoke("look $fresh known=${known.size} $read $gone".trimEnd())
        }
        val obscured = proof != null && aligned && (handInWay || moving)
        if (obscured) candidates.clear()
        val awaitingPull = bullOff && darts > 0
        if (awaitingPull) candidates.clear()
        val canCount = !awaitingPull && !obscured && independent && (found.fresh || !config.freshWhilePending)
        // With one slot left, two distant weak peaks are competing explanations
        // for the same throw. Persistence or list order cannot choose a winner.
        val lastSlot = if (proof != null && !bullOff && known.size == config.maxDartsOnBoard - 1 &&
            known.none { it.ignored } && adoptNext == 0) known.lastOrNull() else null
        if (lastSlot != null && lastSlot.disputed.isEmpty() && canCount && aligned && steady &&
            taken.size == known.size && unmatched.size >= 2 && unmatched.none { it.score >= config.commitScore }) {
            val weak = unmatched.filter { it.score >= .35f && hypot(it.first.x, it.first.y) <= BoardGeometry.DOUBLE_OUTER_RADIUS &&
                known.none { dart -> dist(dart.board, it.first) <= 20 } }
            if (weak.any { a -> weak.any { b -> dist(a.first, b.first) > 20 } }) {
                lastSlot.disputed = weak.map { it.first }
                candidates.clear()
                history?.clear()
                log?.invoke("auto5 conflicting last dart at=$nowMillis marks=${lastSlot.disputed}")
            }
        }
        val disputed = lastSlot?.disputed.orEmpty()
        val resolving = disputed.isNotEmpty()
        if (resolving) {
            // A previously disputed mark becoming stronger during a pull is
            // insufficient. A distinct exposed tip can still earn the slot.
            val single = unmatched.singleOrNull { it.score >= .35f }
            if (single == null || single.score < config.commitScore || !steady || !canCount ||
                taken.size < known.size && disputed.any { dist(it, single.first) <= config.sameDartMm }) {
                candidates.clear()
                unmatched.clear()
            } else unmatched.retainAll { it === single }
        }
        // Keep the normal fast path for a visible impact. A newly exposed tip
        // can instead prove itself alongside the original on three fresh looks.
        val reveal = if (visiblePair != null && steady && aligned && !moving && found.fresh &&
            found.found == 4 && found.heldDarts.isEmpty() && found.temporal == null &&
            found.strengths.size == found.darts.size && found.darts.size == known.size + 1 &&
            known.size in 1 until config.maxDartsOnBoard && taken.size == known.size &&
            known.none { it.ignored } && adoptNext == 0) {
            unmatched.singleOrNull()?.takeIf { mark ->
                mark.score in .75f..1f && hypot(mark.first.x, mark.first.y) <= BoardGeometry.DOUBLE_OUTER_RADIUS
            }
        } else null
        val front = reveal?.let { mark ->
            known.singleOrNull { dist(it.board, mark.first) <= config.nearDartMm }?.takeIf { dart ->
                dart.personal == null &&
                    seenNow.any { it !== mark && it.score in .75f..1f && dist(it.first, dart.board) <= 2.0 &&
                        separateTips(dart.board, it, mark) }
            }
        }
        val pairReady = if (front != null)
            visiblePair?.observe(front.board, reveal.first, nowMillis) == true
        else {
            visiblePair?.reset()
            false
        }
        // Auto can lose a real tip for one frame when the shaft wobbles. Require the
        // local impact to remain visible and the tip to reappear on the very next look.
        for ((board, pixel, score) in unmatched) {
            if (!canCount) break
            if (config.auto3 && aligned && steady && !moving && !holding && found.fresh && inspection == null) {
                val reason = when {
                    known.any { dist(it.board, board) <= 20.0 } -> "adjacent"
                    unmatched.any { it.first !== board && dist(it.first, board) <= 20.0 } -> "pair"
                    BoardGeometry.wireMarginMm(board) < 2.0 -> "wire"
                    score < .75f -> "weak"
                    else -> null
                }
                if (reason != null) inspection = Inspection(board, score, reason)
            }
            val candidate = candidates.firstOrNull { c ->
                if (c.retryLook == null) dist(c.board, board) <= config.sameDartMm
                else retry && c.retryLook == looks && nowMillis - c.lastCountMs in 0..1200 &&
                    score >= 0.35f && dist(c.board, board) <= config.stableMm && fresh(pixel)
            }
            if (candidate != null) candidates.remove(candidate)
            val best = maxOf(score, candidate?.best ?: 0f)
            val nearFrameEdge = proof != null && aligned && hypot(board.x, board.y) >= 190 &&
                minOf(pixel.x, pixel.y, frame.width - pixel.x, frame.height - pixel.y) <
                    minOf(frame.width, frame.height) * .01
            // Same target again immediately after a pull. Require a real change
            // at the tip in two consecutive views against the calm empty image.
            val repeatImpact = proof?.recentlyEmptied(board, nowMillis) == true &&
                !config.accuracyFirst && aligned && steady && !moving && !holding && found.fresh &&
                found.found == 4 && found.darts.size == 1 && found.heldDarts.isEmpty() &&
                known.isEmpty() && adoptNext == 0 && score in .75f..1f && fresh(pixel) &&
                hypot(board.x, board.y) <= BoardGeometry.DOUBLE_OUTER_RADIUS
            if (copyOfNewDart(board, best)) {
                if (config.auto3) log?.invoke("auto3 rejected close echo")
                continue
            }
            val advice = found.advice?.takeIf {
                config.fusion && !config.accuracyFirst && aligned && found.fresh && steady && !moving && !holding &&
                    (unmatched.size == 1 && unseen.isEmpty() || it.remote && it.review && score >= .8f &&
                        unmatched.none { other -> other.first !== board && dist(other.first, board) <= 40 } &&
                        known.none { d -> dist(d.board, board) <= 40 }) && adoptNext == 0 &&
                    dist(it.personal, board) <= .25 && known.none { d ->
                        val clearance = if (it.adjacent) config.sameDartMm else 20.0
                        dist(d.board, board) <= clearance || dist(d.board, it.contact) <= clearance
                    }
            }
            val isolated = history != null && aligned && steady && !moving && found.fresh &&
                hypot(board.x, board.y) <= BoardGeometry.DOUBLE_OUTER_RADIUS &&
                known.none { dist(it.board, board) <= 20.0 } &&
                unmatched.none { it.first !== board && dist(it.first, board) <= 20.0 }
            val recoveredAt = if (isolated) history?.observe(board, score, nowMillis, fresh(pixel)) else null
            if (recoveredAt != null) log?.invoke("auto3 recurrent impact at ${fmt(board.x)},${fmt(board.y)}")
            // A weak mark beside a visible dart can be a point on its barrel.
            // Repeating the same static view cannot settle a sub-mm wire call.
            // A visible impact, shaft evidence or a stronger tip can still score.
            if (proof != null && !config.accuracyFirst && aligned && best < config.commitScore &&
                change != null && !fresh(pixel) && advice == null && recoveredAt == null &&
                BoardGeometry.wireMarginMm(board) < .8 &&
                taken.any { !it.ignored && dist(it.board, board) <= config.hiddenByMm }) continue
            fun recover(c: Candidate): Boolean {
                if (recoveredAt == null || c.spread() > 2.0) return false
                c.bornMs = minOf(c.bornMs, recoveredAt)
                return true
            }
            if (candidate != null) {
                candidate.nearFrameEdge = candidate.nearFrameEdge || nearFrameEdge
                if (config.accuracyFirst && (handInWay || nowMillis - candidate.lastCountMs < config.minSightingGapMs)) { next += candidate; continue }
                if (candidate.retryLook != null) {
                    candidate.retryLook = null
                    log?.invoke("recovered pending tip after one missing look")
                }
                val first = candidate.review
                candidate.newImpactAfterClear = candidate.newImpactAfterClear && repeatImpact &&
                    looks == candidate.born + 1 && nowMillis - candidate.bornMs in 100..1100 &&
                    dist(candidate.board, board) <= 1.5 &&
                    BoardGeometry.hitInPicture(candidate.board) == BoardGeometry.hitInPicture(board)
                val verified = advice?.takeIf {
                    first != null && it.review && nowMillis - candidate.lastCountMs in 100..1200 &&
                        dist(first.personal, board) <= 3.0 && dist(first.contact, it.contact) <= 2.0 &&
                        BoardGeometry.hitInPicture(first.contact) == BoardGeometry.hitInPicture(it.contact)
                }
                // Agreement on the original tip must preserve its median and
                // leave it eligible to anchor a later hidden-dart reveal.
                candidate.correction = verified?.takeUnless { it.contact == it.personal }?.contact
                candidate.review = advice?.takeIf { it.review }
                candidate.lastCountMs = nowMillis
                candidate.see(board, pixel)
                candidate.seen++
                candidate.count(found.fresh)
                candidate.best = best
                val verifiedPair = verified?.adjacent == true && first?.adjacent == true && candidate.settled(2, 1.5)
                val exposed = pairReady && candidate.settled(3, 1.5) &&
                    BoardGeometry.hitInPicture(candidate.board) == BoardGeometry.hitInPicture(board)
                val ready = if (config.accuracyFirst) accuracyReady(candidate, if (fresh(pixel)) 0 else looksNeeded(candidate.board, best))
                    else exposed || verifiedPair || candidate.seen >= looksNeeded(board, best) || (candidate.seen >= config.confirmLooksWithChange && fresh(pixel))
                if (!holding && (!resolving || candidate.settled(2, 1.5)) &&
                    (recover(candidate) || (ready && (config.accuracyFirst || stable(candidate))))) {
                    if (exposed) log?.invoke("auto5 visible pair first=${candidate.bornMs} at=$nowMillis")
                    confirmed += candidate
                } else next += candidate
            } else {
                if (config.accuracyFirst && handInWay) continue
                val dart = Candidate(board, pixel, looks, best = score, bornMs = nowMillis).also { it.count(found.fresh) }
                dart.nearFrameEdge = nearFrameEdge
                dart.newImpactAfterClear = repeatImpact
                dart.simultaneous = config.auto3 && aligned && unmatched.any {
                    it.score > score && dist(it.first, board) <= 18.0
                }
                dart.review = advice?.takeIf { it.review }
                val fast = advice != null && !advice.review && !dart.simultaneous && fresh(pixel)
                if (fast) log?.invoke("auto5 agreement ${BoardGeometry.hitInPicture(board)} score=$score")
                // A fleeting tip as the hand withdraws must survive a second look.
                val defer = resolving || repeatImpact || nearFrameEdge || (proof != null && calmLooks == 1 && lastHandLook >= 0) ||
                    (dart.review != null && !(advice?.adjacent == true && advice.personal == advice.contact))
                val immediate = !defer && (fast || (!holding && recover(dart)) ||
                    (!config.accuracyFirst && config.confirmLooksWithChange <= 1 && fresh(pixel) && stable(dart)))
                if (immediate && proof != null && settledOnVideo?.invoke(pixel) == false) {
                    log?.invoke("auto5 waiting for settled tip at=$nowMillis hit=${BoardGeometry.hitInPicture(board)}")
                    next += dart
                } else if (immediate) confirmed += dart else next += dart
            }
        }
        // A hand, a repeated frame or a queued zoom supplies no evidence either way.
        for (candidate in candidates) {
            if (candidate.retryLook != null) continue
            if (handInWay || !canCount || hold(candidate.board)) next += candidate
            else if (retry && !candidate.usedRetry && candidate.best >= 0.35f &&
                hypot(candidate.board.x, candidate.board.y) <= BoardGeometry.DOUBLE_OUTER_RADIUS &&
                known.none { dist(it.board, candidate.board) <= config.nearDartMm } &&
                fresh(fit.apply(candidate.board))) {
                candidate.usedRetry = true
                candidate.retryLook = looks + 1
                next += candidate
            }
        }
        candidates = next
        // A shaft-only recovery needs isolation. A close reveal must instead
        // match exactly one uncorrected anchor and one strong current reading.
        fun temporalStrength(arrival: TemporalArrival): Float? {
            val p = arrival.board
            if (resolving && arrival.revealedBehind == null) return null
            val front = arrival.revealedBehind ?: return 0f.takeIf { known.none { dist(it.board, p) <= 20.0 } }
            if (proof == null || found.found != 4 || found.heldDarts.isNotEmpty() ||
                known.size != seenNow.size || taken.size != known.size || known.any { it.ignored }) return null
            val anchor = known.singleOrNull { dist(it.board, p) <= config.sameDartMm } ?: return null
            if (anchor.board != front || anchor.personal != null || dist(front, p) < 3.5) return null
            return seenNow.singleOrNull { it.score in .75f..1f && dist(it.first, p) < .25 }?.score
        }
        val temporal = found.temporal
        if (!awaitingPull && config.videoRecovery && !config.accuracyFirst && temporal != null && aligned && found.fresh &&
            steady && !moving && !holding && adoptNext == 0 && candidates.isEmpty() && confirmed.isEmpty() &&
            unmatched.isEmpty() && unseen.isEmpty() && darts < config.maxDartsOnBoard &&
            nowMillis - temporal.firstSeen in 100..1200) {
            val p = temporal.board
            val strength = temporalStrength(temporal)
            val clearance = when {
                temporal.revealedBehind != null -> maxOf(1.0, cornerUncertaintyMm)
                config.fusion && temporal.crossChecked -> 1.0
                else -> 2.0
            }
            if (strength != null && hypot(p.x, p.y) <= BoardGeometry.DOUBLE_OUTER_RADIUS &&
                BoardGeometry.wireMarginMm(p) >= clearance) {
                if (temporal.revealedBehind != null)
                    log?.invoke("auto5 close reveal first=${temporal.firstSeen} at=$nowMillis hit=${BoardGeometry.hitInPicture(p)}")
                val recovered = Candidate(p, fit.apply(p), looks, seen = 2, best = strength, bornMs = temporal.firstSeen)
                recovered.freshSightings = 2
                confirmed += recovered
                log?.invoke("auto4 recovered ${BoardGeometry.hitInPicture(p)} first=${temporal.firstSeen} at=$nowMillis")
            }
        }
        val arrived = confirmed.sortedBy { if (config.auto3) it.bornMs else it.born }.toMutableList()
        if (closing) reanchor(arrived)
        // A weak mark arriving together with a stronger one right beside it is the same dart seen twice (its barrel, its flights).
        val copies = arrived.filter { c -> c.best < config.doubtfulScore && arrived.any { it !== c && it.best > c.best && dist(it.board, c.board) <= config.nearDartMm } }
        arrived.removeAll(copies)
        // Whole-visit removal is different from briefly losing a single occluded tip.
        // In the verified modes even a long run of misses cannot end a visit.
        // The legacy fusion path below remains available for baseline replay.
        var cleared = false
        var emptied = emptyList<Point>()
        var retainMiss: VisitProof.RetainedMiss? = null
        if (proof != null) {
            val counted = known.filterNot { it.ignored }
            // After NEXT the previous darts still protect against duplicate scores.
            // Release those positions promptly once their removal is verified.
            val contacts = counted.ifEmpty { known }
            val missing = contacts.isNotEmpty() && contacts.all { it in unseen && it.misses > 0 }
            val stable = aligned && found.fresh && steady && !moving
            val blank = stable && found.darts.isEmpty() && found.heldDarts.isEmpty() &&
                arrived.isEmpty() && candidates.isEmpty() && temporal == null
            croppedMiss?.let { miss ->
                if (!blank || found.found != 4 || !proof.missGone(found, miss)) visibleBlankAt = -1L
                else if (visibleBlankAt < 0 || nowMillis - visibleBlankAt !in 0..2500) visibleBlankAt = nowMillis
                else if (nowMillis - visibleBlankAt >= 100) {
                    croppedMiss = null
                    visibleBlankAt = -1L
                }
            }
            if (blank && known.isEmpty() && adoptNext == 0 &&
                (calmLooks >= 2 || bullOff && found.found == 4 && lastHandLook < 0)) proof.baseline(found)
            if (stable && !proof.hasOccupied && taken.any { !it.ignored }) proof.landed(found, bullOff)
            val check = if (blank && missing) proof.check(
                found, contacts.map { it.board },
                bullOff = bullOff && known.size == 1,
                allowCroppedMiss = counted.size == 3 && known.size == 3 && adoptNext == 0 && croppedMiss == null,
            ) else null
            // Neither elapsed time nor repeated misses can clear the visit.
            if (counted.isEmpty() || taken.any { !it.ignored } || check?.accepted == true) stopRetrying()
            else if (check?.accepted == false || (stable && missing && arrived.isNotEmpty() &&
                    counted.size >= config.maxDartsOnBoard)) retryRemoval(nowMillis, check)
            if (check?.accepted == true) {
                val changedView = checkMethod != check.method &&
                    (checkMethod == VisitProof.Method.RELOCATED || check.method == VisitProof.Method.RELOCATED ||
                        checkMethod == VisitProof.Method.CROPPED_MISS || check.method == VisitProof.Method.CROPPED_MISS)
                if (vacantLooks == 0 || nowMillis - vacantSince !in 0..2500 || changedView) {
                    checkMethod = check.method
                    vacantSince = nowMillis
                    vacantLooks = 0
                    log?.invoke("auto5 blank start at=$nowMillis darts=$darts interrupted=$interruptedWithDarts")
                } else if (check.method == VisitProof.Method.CONTACT) {
                    // A thin shaft can alternate across the whole-board threshold.
                    // Keep the stricter three-look rule throughout such a run.
                    checkMethod = check.method
                }
                vacantLooks++
                val required = if (checkMethod == VisitProof.Method.BOARD) 2 else 3
                cleared = vacantLooks >= required && nowMillis - vacantSince in 100..2500
                if (cleared) retainMiss = check.retainedMiss
                if (cleared && checkMethod == VisitProof.Method.BOARD) emptied = counted.map { it.board }
            } else {
                vacantLooks = 0
            }
            if (stable) interruptedWithDarts = false
            if (check != null && log != null && (check.accepted || contacts.minOf { it.misses } in listOf(1, 2, 4, 8, 16))) {
                log?.invoke("pull check at=$nowMillis darts=$darts remaining=${check.remaining} removed=${check.removed} accepted=${check.accepted} blanks=$vacantLooks relocated=${check.method == VisitProof.Method.RELOCATED} method=${check.method}")
            }
        } else if (config.fusion) {
            val counted = known.filterNot { it.ignored }
            val allGone = counted.isNotEmpty() && counted.all { it in unseen && it.misses > 0 }
            if (!aligned || !found.fresh || moving || handInWay || !allGone) {
                vacantLooks = 0
                if (found.fresh && !handInWay && !moving && !allGone) interruptedWithDarts = false
            } else {
                if (found.darts.isEmpty()) {
                    if (vacantLooks == 0 || nowMillis - vacantSince !in 0..2500) {
                        vacantSince = nowMillis
                        vacantLooks = 0
                        log?.invoke("auto5 blank start at=$nowMillis darts=$darts interrupted=$interruptedWithDarts")
                    }
                    vacantLooks++
                }
                val evidence = counted.any { it.vanished || lastHandLook > it.seenAt }
                val required = when {
                    evidence -> 2
                    interruptedWithDarts && counted.size >= 2 && found.darts.isNotEmpty() &&
                        arrived.size == 1 && counted.none { dist(it.board, arrived[0].board) <= config.driftMm } -> 2
                    interruptedWithDarts && counted.size >= 2 -> 3
                    else -> Int.MAX_VALUE
                }
                cleared = vacantLooks >= required && nowMillis - vacantSince in 100..2500
                // Keep two proven blanks while a single distant new mark waits
                // for its second sighting. It cannot itself count as a blank.
                val awaiting = interruptedWithDarts && counted.size >= 2 && vacantLooks >= 2 &&
                    found.darts.size == 1 && arrived.isEmpty() && candidates.singleOrNull()?.let { c ->
                        c.retryLook == null && counted.none { dist(it.board, c.board) <= config.driftMm }
                    } == true
                if (found.darts.isNotEmpty() && !cleared && !awaiting) vacantLooks = 0
            }
        }
        if (calmLooks >= config.calmLooksToRemove && graceLooks == 0) {
            if (retainMiss != null) {
                croppedMiss = retainMiss
                visibleBlankAt = -1L
                log?.invoke("auto5 cropped miss retained at=$nowMillis")
            }
            val boardEmptied = known.isNotEmpty() && known.all { it.misses > 0 }
            val afterHand = if (boardEmptied) config.removeAllAfterMisses else config.removeAfterMisses
            known.removeAll {
                val partialLoss = config.auto3 && aligned && known.size >= config.maxDartsOnBoard &&
                    !boardEmptied && lastHandLook <= it.seenAt
                val limit = if (!partialLoss && (lastHandLook > it.seenAt || it.vanished)) afterHand else config.removeAfterMissesNoHand
                // A per-tip timer must never bypass the whole-visit proof. Keep
                // partially hidden tips so a second dropout cannot end this visit.
                val expired = (proof == null || it.ignored) && it.misses >= limit
                (cleared || expired).also { gone -> if (gone && !it.ignored) removed++ }
            }
        }
        if (cleared && proof != null && removed == 0 && known.isEmpty()) {
            // Only ignored tracks were released. The player has already changed.
            proof.cleared()
            history?.clear()
            finishClearCheck()
            log?.invoke("auto5 retired darts removed at=$nowMillis")
        }
        if (removed > 0) history?.clear()
        if ((config.fusion || proof != null) && removed > 0 && darts == 0) {
            // Only rotate images once removal actually commits (including the calm-look gate).
            if (cleared) proof?.cleared(emptied, nowMillis)
            // GameSession must receive the empty board before the new player's throw.
            events += TrackerEvent.DartsRemoved(0)
            log?.invoke("auto5 visit cleared at=$nowMillis blanks=$vacantLooks elapsedMs=${if (vacantLooks > 0) nowMillis-vacantSince else -1}")
            finishClearCheck()
            removed = 0
        }
        // Two confirmed candidates in the same frame are still just one bull-off throw.
        if (bullOff) arrived.sortByDescending { it.best }
        for (candidate in arrived) {
            if (bullOff && darts > 0) break
            history?.forget(candidate.board)
            if (darts >= config.maxDartsOnBoard) {
                if (proof != null) continue
                // Three darts are on the board, so a new one cannot be. A dart that is gone since a hand was about is either that
                // dart moved (a hand nudged it) or one that was pulled out: the new dart takes its place, it is never refused.
                val gone = unseen.filter { it in known && !it.ignored && lastHandLook > it.seenAt }
                val moved = gone.minByOrNull { dist(it.board, candidate.board) }
                if (moved == null) continue
                unseen.remove(moved)
                if (dist(moved.board, candidate.board) <= config.reanchorMm) {
                    events += TrackerEvent.DartMoved(moved.board, boardToPixel?.apply(moved.board) ?: moved.pixel, BoardGeometry.hitInPicture(candidate.board), candidate.board, candidate.pixel)
                    moved.personal = null
                    moved.board = candidate.board
                    moved.pixel = candidate.pixel
                    moved.misses = 0
                    moved.seenAt = looks
                    moved.rematched = true
                    continue
                }
                known.remove(moved)
                if (darts > 0) events += TrackerEvent.DartsRemoved(darts)
            }
            val spread = candidate.spread()
            val original = candidate.board
            val correction = candidate.correction?.takeIf { candidate.settled(2, 1.5) && dist(it, original) > .01 }
            if (correction != null) {
                log?.invoke("auto5 corrected ${BoardGeometry.hitInPicture(original)} to ${BoardGeometry.hitInPicture(correction)}")
                candidate.board = correction
                candidate.pixel = fit.apply(correction)
            }
            stopRetrying()
            if (aligned && found.fresh) proof?.landed(found, bullOff)
            known += Known(candidate.board, candidate.pixel, looks, personal = original.takeIf { correction != null })
            if (adoptNext > 0) { adoptNext--; continue }
            val hit = BoardGeometry.hitInPicture(candidate.board)
            log?.invoke("confirm $hit tip=(${fmt(candidate.board.x)},${fmt(candidate.board.y)}) sightings=${candidate.seen} fresh=${candidate.freshSightings} cached=${candidate.cachedSightings} best=${fmt(candidate.best.toDouble(), 2)} spread=${fmt(spread)}mm delay=${nowMillis - candidate.bornMs}ms looks=${looks - candidate.born}${if (candidate.best < config.commitScore && config.commitSightings > 1) " gated" else ""}${if (config.accuracyFirst) " margin=${fmt(candidate.margin())}mm sigma=${fmt(candidate.sigma(cornerUncertaintyMm, config.geometryFloorMm))}mm${if (candidate.ambiguous) " ambiguous" else ""}" else ""}")
            events += TrackerEvent.DartLanded(hit, candidate.board, candidate.pixel, candidate.bornMs,
                newImpactAfterClear = candidate.newImpactAfterClear && candidate.freshSightings == 2 && correction == null)
        }

        inspection?.let { sample ->
            val decision = when {
                events.filterIsInstance<TrackerEvent.DartLanded>().any { dist(it.board, sample.board) <= config.sameDartMm } -> "landed"
                candidates.any { dist(it.board, sample.board) <= config.sameDartMm } -> "pending"
                known.any { dist(it.board, sample.board) <= config.sameDartMm } -> "matched"
                else -> "dropped"
            }
            inspection = sample.copy(decision = decision)
            log?.invoke("auto3 $nowMillis ${sample.reason} $decision at ${fmt(sample.board.x)},${fmt(sample.board.y)}")
        }
        if (removed > 0) events += TrackerEvent.DartsRemoved(darts)
        if (steady && candidates.isEmpty() && calmLooks >= 2) {
            reference.capture(frame)
            referenceFrame = frame
            referenceFit = fit
        }
        return events
    }

    /**
     * The camera moved and the window for checking the new position is over. Darts that are not back at their board position,
     * but have a newly seen dart close to where they were, are the same darts seen through a slightly different fit: they move
     * there and the new sightings are not scored again. Darts with nothing near them stay and are judged by the usual rules.
     */
    private fun reanchor(arrived: MutableList<Candidate>) {
        val lost = known.filter { !it.ignored && !it.rematched }.toMutableList()
        while (lost.isNotEmpty() && arrived.isNotEmpty()) {
            val pair = lost.flatMap { dart -> arrived.map { Triple(dart, it, dist(dart.board, it.board)) } }.minByOrNull { it.third }!!
            if (pair.third > config.reanchorMm) break
            val (dart, candidate) = pair
            lost.remove(dart)
            arrived.remove(candidate)
            dart.board = candidate.board
            dart.pixel = candidate.pixel
            dart.seenAt = looks
            dart.rematched = true
        }
        lost.forEach { it.misses = 0 }
    }

    /** A look without a usable board: keep the last fit for a while so a passing hand does not lose the game. */
    private fun lostBoard(nowMillis: Long, why: String): List<TrackerEvent> {
        vacantLooks = 0
        visibleBlankAt = -1L
        if (darts == 0) proof?.lostView()
        if (config.videoRecovery) clearObservations() else history?.clear()
        if (outageSince == null) {
            outageSince = nowMillis
            outageLooks = looks
            calibrationFailures++
            log?.invoke("calibration lock failed #$calibrationFailures: $why; scoring paused, ${known.size} darts kept")
        }
        if (boardToPixel == null || ++lost > config.holdLooks) state = TrackerState.WAITING_FOR_BOARD
        return emptyList()
    }

    /** Returns the board-to-pixel fit for the corners, smoothed against previous looks, or null if they make no sense. */
    private fun fit(cal: List<Point>, frame: ColorFrame, aligned: Boolean): Homography? {
        val diagonal = hypot(frame.width.toDouble(), frame.height.toDouble())
        val previous = corners
        // Auto already fitted this exact image. A second smoothing or jump gate would
        // combine current tips with a previous camera pose while the phone swings.
        if (aligned) {
            settling = false
            jumps = 0
            jumpCorners = null
            movedLooks = 0
        }
        val used = if (aligned || previous == null) {
            cal
        } else {
            val jump = cal.indices.maxOf { dist(cal[it], previous[it]) } / diagonal
            if (jump > config.jumpFraction) {
                settling = true
                reference.clear()
                // A new position counts once looks agree on it: a hand over a corner or a blurred frame reads differently every time.
                val agreed = jumpCorners?.let { last -> cal.indices.maxOf { dist(cal[it], last[it]) } / diagonal <= config.jumpFraction / 2 } ?: false
                jumpCorners = cal
                jumps = if (agreed) jumps + 1 else 1
                if (jumps >= config.jumpLooksToReset) {
                    jumpCorners = null
                    jumps = 0
                    settling = false
                    // The darts are kept: they are stored at board positions, which a moved camera does not change.
                    candidates.clear()
                    known.forEach { it.misses = 0; it.rematched = false }
                    graceLooks = config.graceLooks
                    movedLooks = config.graceLooks
                    cal
                } else previous
            } else {
                jumps = 0
                jumpCorners = null
                settling = false
                cal.indices.map {
                    Point(previous[it].x + (cal[it].x - previous[it].x) * config.smoothing, previous[it].y + (cal[it].y - previous[it].y) * config.smoothing)
                }
            }
        }
        if (!isPlausible(used)) return null
        val homography = runCatching { Homography.fromFourPoints(BoardGeometry.MODEL_CALIBRATION_POINTS, used) }.getOrNull() ?: return null
        corners = used
        return homography
    }

    /** The four corners, taken around the board, must form a convex quadrilateral that is not wildly squashed. */
    private fun isPlausible(c: List<Point>): Boolean {
        // cal_1, cal_4, cal_2, cal_3 are in order around the board.
        val ring = listOf(c[0], c[3], c[1], c[2])
        val signs = ring.indices.map {
            val a = ring[it]; val b = ring[(it + 1) % 4]; val d = ring[(it + 2) % 4]
            (b.x - a.x) * (d.y - b.y) - (b.y - a.y) * (d.x - b.x)
        }
        if (!(signs.all { it > 0 } || signs.all { it < 0 })) return false
        val diagonalA = dist(c[0], c[1])
        val diagonalB = dist(c[2], c[3])
        return diagonalA > 1.0 && diagonalB > 1.0 && diagonalA / diagonalB in 0.25..4.0
    }

    private fun dist(a: Point, b: Point) = hypot(a.x - b.x, a.y - b.y)
}
