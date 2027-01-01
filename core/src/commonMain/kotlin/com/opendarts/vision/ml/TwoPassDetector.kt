package com.opendarts.vision.ml

import com.opendarts.geometry.BoardGeometry
import com.opendarts.geometry.Homography
import com.opendarts.geometry.Point
import kotlin.math.hypot
import kotlin.time.TimeSource

/** Board millimetres. A review needs a second matching pair before it can move a score. */
data class ContactAdvice(val personal: Point, val contact: Point, val review: Boolean, val adjacent: Boolean = false,
                         val remote: Boolean = false)

/** Independent shaft evidence from two fresh, registered video frames. */
data class TemporalArrival(
    val board: Point, val firstSeen: Long, val crossChecked: Boolean = false,
    /** A Personal tip matched to this earlier dart after independently observing a second shaft. */
    val revealedBehind: Point? = null,
)

/**
 * Where the network found the four calibration points (in frame pixels; null where one is missing) and the darts.
 * The corners are in the order of [BoardGeometry.MODEL_CALIBRATION_POINTS]. [strengths] are the network's scores of the darts, in the same order
 * (empty when they are not known: every dart then counts as sure).
 */
class FrameDetections(
    val corners: List<Point?>,
    val darts: List<Point>,
    val strengths: List<Float> = emptyList(),
    /** False when the darts are a repeat of an earlier network run (the picture had not changed), so they are no new evidence. */
    val fresh: Boolean = true,
    /** Old tips from secondary passes. They can keep a match alive but never provide a new sighting. */
    val heldDarts: List<Point> = emptyList(),
    /** Auto only. Borrowed until the next detect call, for motion comparison in board coordinates. */
    val aligned: ColorFrame? = null,
    val temporal: TemporalArrival? = null,
    val advice: ContactAdvice? = null,
    /** True when the borrowed aligned view was reflected for inference. */
    val reflected: Boolean = false,
) {
    init { require(corners.size == 4) { "exactly four corners expected" } }

    /** The same answer again, marked as not a new network run. */
    fun repeated() = FrameDetections(corners, darts, strengths, fresh = false, heldDarts, aligned, reflected = reflected)

    fun withCorners(points: List<Point>, view: ColorFrame? = aligned, mirrored: Boolean = reflected) =
        FrameDetections(points, darts, strengths, fresh, heldDarts, view, reflected = mirrored)

    /** How sure the network was of dart [index] (0..1). */
    fun strengthOf(index: Int): Float = strengths.getOrNull(index) ?: 1f

    val found: Int get() = corners.count { it != null }

    /** All four corners, or null if any is missing. */
    val calibration: List<Point>? get() = if (found == 4) corners.filterNotNull() else null

    companion object {
        val NOTHING = FrameDetections(List(4) { null }, emptyList())
    }
}

/**
 * The network was trained on boards that were flattened to a square-on view, but a phone beside the board sees
 * it from the side. So the board is found in the raw frame first (coarse), then the frame is warped square-on
 * using those corners and the network runs again on the flat board, which gives precise corners and dart tips.
 * Once the board is known the first pass is skipped and the previous corners are used to flatten the next frame.
 * Results are mapped back to frame pixels.
 */
class TwoPassDetector(
    private val net: DartNet,
    private val dartScore: Float = 0.35f,
    private val calibrationScore: Float = 0.3f,
    /** Two tips only a few millimetres apart read as one dart: the second one only gets a weak score. Such a mark counts when a sure dart is this close (mm) to it. */
    private val weakDartScore: Float = YoloDecoder.WEAK_SCORE,
    private val weakReachMm: Double = 16.0,
    /** Look for a second tip beside each sure dart in a magnified window, see [zoomedMarks]. */
    private val zoomPass: Boolean = true,
    /** Also read darts that landed beyond the flattened view from the whole-frame pass, see [withFar]. */
    private val farPass: Boolean = true,
) {
    /** Corner positions (share of the image) of the flattened board, the layout the network was trained on. */
    private val flatCorners: List<Point> = BoardGeometry.MODEL_CALIBRATION_POINTS.map {
        Point(net.inputSize * (0.5 + FLAT_SCALE * it.x), net.inputSize * (0.5 - FLAT_SCALE * it.y))
    }

    /** Borrowed RGB, valid only until the next detect. Never populated on cached looks. */
    data class FlatObservation(val image: ColorFrame, val matrix: DoubleArray, val mirrored: Boolean, val marks: List<Detection>)
    var videoWarp = false
    var recordFlat = false
    var flatObservation: FlatObservation? = null
        private set

    // A mirrored crop has different named wires. Only use it with independent BoardNet calibration.
    var reflected = false
        private set

    private var hintMisses = 0

    private val change = FrameChange()
    private var cached: FrameDetections? = null
    private var cachedLooks = 0

    /** Where the time of the latest [detect] went, in milliseconds (for the test-build display). */
    class Spent {
        var changeMs = 0L
        var netMs = 0L
        var warpMs = 0L
        var runs = 0
        /** Time of the whole [detect] call, so what is not the network or warp (decoding, bookkeeping) shows as the difference. */
        var detectMs = 0L
        var mapsBuilt = 0
        var mapsReused = 0
        /** Looks so far, and how many of them reused the last answer because the picture had not changed. */
        var looks = 0
        var skipped = 0
        /** Cumulative extra network runs, excluding whole-frame runs already needed for calibration. */
        var zoomRuns = 0
        var farRuns = 0
        internal fun clear() { changeMs = 0; netMs = 0; warpMs = 0; runs = 0; detectMs = 0; mapsBuilt = 0; mapsReused = 0 }
    }
    val spent = Spent()

    /** Discard previous inferences and force a new search on the next look without reloading the network. */
    fun reset() {
        flatObservation = null
        reflected = false
        cached = null
        cachedLooks = 0
        hintMisses = 0
        zoomedDarts = emptyList()
        deferredZooms = emptyList()
        checkFarAgain = false
        farLooks = 0
        if (!videoWarp) warpMap = null
        warpFlat = null
        warpCorners = emptyList()
    }

    private fun runNet(image: ColorFrame): List<Detection> {
        val start = TimeSource.Monotonic.markNow()
        return net.run(image).also { spent.netMs += start.elapsedNow().inWholeMilliseconds; spent.runs++ }
    }

    /**
     * [hint] is where the corners were last time, if known. A frame that shows the same scene as the last one reuses the last answer (the
     * network is skipped), but never for more than [MAX_REUSED_LOOKS] looks in a row.
     */
    fun detect(
        frame: ColorFrame,
        hint: List<Point>? = null,
        forceFresh: Boolean = false,
        autoBoard: List<Point>? = null,
    ): FrameDetections {
        flatObservation = null
        // Compare projected horizontal radii through the bull. Hysteresis avoids alternating
        // orientations on small changes in the fit. Never infer the side from dart positions.
        val mirror = autoBoard != null && oppositeSide(autoBoard)
        if (mirror != reflected) {
            reset()
            reflected = mirror
        }
        spent.clear()
        spent.looks++
        val before = cached
        val start = TimeSource.Monotonic.markNow()
        val changed = change.changed(frame)
        spent.changeMs = start.elapsedNow().inWholeMilliseconds
        // A small impact can leave all motion blocks below threshold. Auto spends a
        // little more idle compute to retry after two skipped looks instead of ten.
        val reuseLimit = if (autoBoard != null) 2 else MAX_REUSED_LOOKS
        val moved = autoBoard != null && (warpCorners.size != 4 || autoBoard.indices.any {
            hypot(autoBoard[it].x - warpCorners[it].x, autoBoard[it].y - warpCorners[it].y) > WARP_REUSE_PX
        })
        if (!forceFresh && !changed && !moved && before != null && before.found >= 3 && cachedLooks < reuseLimit) {
            cachedLooks++
            spent.skipped++
            spent.detectMs = start.elapsedNow().inWholeMilliseconds
            return before.repeated()
        }
        cachedLooks = 0
        val result = if (autoBoard != null) {
            val flat = flattened(frame, autoBoard, mirror, deferNewZoom = changed || forceFresh)
            if (flat == null) FrameDetections.NOTHING else {
                val view = ColorFrame(net.inputSize, net.inputSize, requireNotNull(warpBuffer))
                withFar(frame, flat.withCorners(autoBoard), null).withCorners(autoBoard, view, mirror)
            }
        } else detectNow(frame, hint)
        return result.also { cached = it; spent.detectMs = start.elapsedNow().inWholeMilliseconds }
    }

    private var reversed: ByteArray? = null

    /** A second orientation of the same flat RGB image, only for isolated
     * contacts where the flight can cover the point. Never feed these marks
     * into ordinary dart discovery, calibration or the primary cache. */
    fun reversedTips(view: ColorFrame, mirrored: Boolean): List<Point> {
        val size = net.inputSize
        require(view.width == size && view.height == size)
        val source = view.rgb
        val out = reversed ?: ByteArray(size*size*3).also { reversed = it }
        // Flip vertically so the trained camera side stays the same.
        val stride = size*3
        for (row in 0 until size) {
            source.copyInto(out, (size-1-row)*stride, row*stride, (row+1)*stride)
        }
        return runNet(ColorFrame(size, size, out)).mapNotNull { mark ->
            if (mark.cls != DartClass.DART || mark.score !in .6f..1f) null
            else Point((if (mirrored) .5 - mark.x else mark.x - .5) / FLAT_SCALE,
                (mark.y - .5) / FLAT_SCALE)
        }
    }

    private fun oppositeSide(corners: List<Point>): Boolean {
        val fit = runCatching { Homography.fromFourPoints(BoardGeometry.MODEL_CALIBRATION_POINTS, corners) }.getOrNull() ?: return false
        val bull = fit.apply(0.0, 0.0)
        fun radius(x: Double) = fit.apply(x, 0.0).let { hypot(it.x - bull.x, it.y - bull.y) }
        val ratio = radius(-BoardGeometry.DOUBLE_OUTER_RADIUS) / radius(BoardGeometry.DOUBLE_OUTER_RADIUS)
        // Moderate opposite views measured 1.07?1.14, well below the old 1.20 gate.
        // Leave nearly frontal views alone and avoid flapping at the entry threshold.
        return ratio.isFinite() && ratio > (if (reflected) 1.02 else 1.04)
    }

    private fun detectNow(frame: ColorFrame, hint: List<Point>?): FrameDetections {
        if (hint != null) {
            val again = flattened(frame, hint)
            if (again != null && again.found >= 3) { hintMisses = 0; return withFar(frame, again, null) }
            // A single bad look (a hand over a corner) is not worth two more network runs; the tracker holds the last board.
            if (again != null && ++hintMisses < HINT_MISSES_BEFORE_SEARCH) return again
        }
        hintMisses = 0

        val whole = look(frame)
        val rough = completeCorners(whole.corners) ?: return whole
        val refined = flattened(frame, rough)
        return if (refined != null && refined.found >= 3) withFar(frame, refined, whole) else whole
    }

    private var farLooks = 0
    private var checkFarAgain = false

    /**
     * The flattened view only reaches about 226 mm from the bull, so a dart that missed the board far out is not in it. The whole-frame pass sees
     * the whole picture (at a lower resolution, enough for a far miss), so its darts beyond [FAR_MM] are added. It is run only every [FAR_EVERY_LOOKS] looks
     * or whenever the board is searched anyway. Once a far tip appears, verify it on each new inference until it disappears.
     */
    private fun withFar(frame: ColorFrame, result: FrameDetections, whole: FrameDetections?): FrameDetections {
        if (!farPass) return result
        val corners = result.calibration ?: return result
        val toFlat = runCatching { Homography.fromFourPoints(corners, flatCorners) }.getOrNull() ?: return result
        val perMm = net.inputSize * FLAT_SCALE
        val centre = net.inputSize / 2.0
        fun mmOf(p: Point) = toFlat.apply(p).let { hypot(it.x - centre, it.y - centre) / perMm }

        val source = whole ?: run {
            if (!checkFarAgain && ++farLooks < FAR_EVERY_LOOKS) return result
            spent.farRuns++
            look(frame)
        }
        farLooks = 0
        val own = result.darts.map { toFlat.apply(it) }
        val extra = source.darts.mapIndexed { i, p -> p to source.strengthOf(i) }.filter { (p, _) ->
            val f = toFlat.apply(p)
            mmOf(p) >= FAR_MM && own.none { hypot(it.x - f.x, it.y - f.y) / perMm < FAR_DUPLICATE_MM }
        }
        checkFarAgain = extra.isNotEmpty()
        if (extra.isEmpty()) return result
        val strengths = if (result.strengths.size == result.darts.size) result.strengths + extra.map { it.second } else emptyList()
        return FrameDetections(result.corners, result.darts + extra.map { it.first }, strengths, heldDarts = result.heldDarts)
    }

    private fun look(frame: ColorFrame): FrameDetections {
        val side = maxOf(frame.width, frame.height).toDouble()
        val cx = frame.width / 2.0
        val cy = frame.height / 2.0
        val found = runNet(frame.window(cx, cy, side, net.inputSize))
        return read(found, { Point(cx - side / 2 + it.x * side, cy - side / 2 + it.y * side) })
    }

    private var warpMap: WarpMap? = null
    private var warpCorners: List<Point> = emptyList()
    private var warpFlat: Homography? = null
    private var warpBuffer: ByteArray? = null

    /** The flattening of a board that has not moved is worked out once; corners within [WARP_REUSE_PX] of the last ones reuse it. */
    private fun warpMapFor(frame: ColorFrame, corners: List<Point>, flatToFrame: Homography, size: Int): WarpMap {
        val old = warpMap
        if (old != null && old.srcWidth == frame.width && old.srcHeight == frame.height && old.outSize == size &&
            warpCorners.size == corners.size && corners.indices.all { hypot(corners[it].x - warpCorners[it].x, corners[it].y - warpCorners[it].y) <= WARP_REUSE_PX }) {
            spent.mapsReused++
            return old
        }
        spent.mapsBuilt++
        warpFlat = flatToFrame
        if (videoWarp && old != null && old.srcWidth == frame.width && old.srcHeight == frame.height && old.outSize == size) {
            old.rebuild(flatToFrame)
            warpCorners = corners
            return old
        }
        return WarpMap(flatToFrame, size, frame.width, frame.height, fast = videoWarp).also { warpMap = it; warpCorners = corners }
    }

    private fun flattened(
        frame: ColorFrame,
        corners: List<Point>,
        mirror: Boolean = false,
        deferNewZoom: Boolean = false,
    ): FrameDetections? {
        // WarpMap samples pixel centres at x + 0.5. Reflect in the warp itself, so tip and
        // zoom coordinates return through the same map with no second inference or bitmap.
        val source = if (mirror) flatCorners.map { Point(net.inputSize - it.x, it.y) } else flatCorners
        val fresh = runCatching { Homography.fromFourPoints(source, corners) }.getOrNull() ?: return null
        val size = net.inputSize
        val warpStart = TimeSource.Monotonic.markNow()
        val map = warpMapFor(frame, corners, fresh, size)
        // A reused map is read back through the homography it was made with, so the flat picture and the way back always match.
        val flatToFrame = warpFlat ?: fresh
        val flat = frame.warp(map, warpBuffer).also { warpBuffer = it.rgb }
        spent.warpMs += warpStart.elapsedNow().inWholeMilliseconds
        val found = runNet(flat)
        if (recordFlat) flatObservation = FlatObservation(flat, flatToFrame.matrix, mirror, found)
        fun pixel(d: Detection) = flatToFrame.apply(d.x * size, d.y * size)
        val zoom = if (zoomPass) {
            val tips = found.filter { it.cls == DartClass.DART && it.score >= minOf(weakDartScore, dartScore) }
            zoomedMarks(flat, tips.filter { it.score >= dartScore }, ::pixel, tips, deferNewZoom)
        } else null
        return read(found, ::pixel, withWeak = true, zoom = zoom)
    }

    private class Zoomed(val dart: Detection, val marks: List<Detection>)
    private class ZoomMarks(val fresh: List<Detection>, val held: List<Detection>)
    private var zoomedDarts: List<Zoomed> = emptyList()
    private var deferredZooms: List<Detection> = emptyList()

    /**
     * A second tip that nearly touches a sure dart only gets a weak score on the whole flat board, but is found clearly in a magnified
     * window around that dart. Check one window per look. Remember empty windows, rotate positive ones
     * to the back of the queue, and keep their old tips separate until they get a real reading.
     */
    private fun zoomedMarks(
        flat: ColorFrame,
        sure: List<Detection>,
        pixel: (Detection) -> Point,
        tips: List<Detection>,
        deferNew: Boolean,
    ): ZoomMarks {
        fun same(a: Detection, b: Detection) = hypot(a.x - b.x, a.y - b.y) < SAME_DART_SHARE
        val kept = zoomedDarts.filter { z ->
            // A second dart can land beside an unmoved anchor long after its first empty zoom.
            sure.any { same(it, z.dart) } && (z.marks.isNotEmpty() || pixel(z.dart).let { !change.changedNear(it.x, it.y) })
        }
        // In Auto a newly landed isolated dart can score before its first zoom.
        // Revisit on the next inference. Nearby evidence or a reopened window needs a zoom now.
        val unexamined = sure.filter { s -> kept.none { same(it.dart, s) } }
        val waitingForZoom = unexamined.filter { s ->
            deferNew && zoomedDarts.none { same(it.dart, s) } &&
                deferredZooms.none { same(it, s) } &&
                tips.none { it !== s && hypot(it.x - s.x, it.y - s.y) <= ZOOM_REACH_MM * FLAT_SCALE }
        }
        deferredZooms = waitingForZoom
        val target = unexamined.firstOrNull { it !in waitingForZoom }
            ?: kept.firstOrNull { it.marks.isNotEmpty() }?.let { old -> sure.first { same(it, old.dart) } }
        if (target == null) {
            zoomedDarts = kept
            return ZoomMarks(emptyList(), emptyList())
        }
        val waiting = kept.filterNot { same(it.dart, target) }
        val fresh = zoomAround(flat, target, sure)
        zoomedDarts = waiting + Zoomed(target, fresh)
        val held = waiting.flatMap { it.marks }.filter { m ->
            sure.none { hypot(it.x - m.x, it.y - m.y) < YoloDecoder.TIP_SEPARATION * 1.5 }
        }
        return ZoomMarks(fresh, held)
    }

    private fun zoomAround(flat: ColorFrame, dart: Detection, sure: List<Detection>): List<Detection> {
        val size = net.inputSize
        val found = ArrayList<Detection>()
        for (zoom in ZOOMS) {
            spent.zoomRuns++
            val side = size / zoom
            val cx = (dart.x * size).coerceIn(side / 2, size - side / 2)
            val cy = (dart.y * size).coerceIn(side / 2, size - side / 2)
            for (d in runNet(flat.window(cx, cy, side, size))) {
                if (d.cls != DartClass.DART || d.score < ZOOM_SCORE) continue
                val mark = Detection(d.cls, d.score, (cx - side / 2 + d.x * side) / size, (cy - side / 2 + d.y * side) / size)
                if (hypot(mark.x - dart.x, mark.y - dart.y) > ZOOM_REACH_MM * FLAT_SCALE) continue
                if ((sure + found).none { hypot(it.x - mark.x, it.y - mark.y) < YoloDecoder.TIP_SEPARATION * 1.5 }) found += mark
            }
        }
        return found
    }

    private fun read(found: List<Detection>, toFrame: (Detection) -> Point, withWeak: Boolean = false, zoom: ZoomMarks? = null): FrameDetections {
        val corners = (DartClass.CAL_FIRST..DartClass.CAL_LAST).map { cls ->
            found.filter { it.cls == cls && it.score >= calibrationScore }.maxByOrNull { it.score }?.let(toFrame)
        }
        val sure = found.filter { it.cls == DartClass.DART && it.score >= dartScore } + zoom?.fresh.orEmpty()
        val picked = (if (withWeak) sure + closeToSure(found, sure) else sure).sortedByDescending { it.score }
        return FrameDetections(corners, picked.map(toFrame), picked.map { it.score }, heldDarts = zoom?.held.orEmpty().map(toFrame))
    }

    /**
     * Weak dart marks right next to a sure dart: the second dart of a pair whose tips nearly touch. The weak mark often sits on the barrel
     * a little behind that tip, so it is pulled to at most [CLOSE_PAIR_MM] from the sure dart (flat-board shares of the image).
     */
    private fun closeToSure(found: List<Detection>, sure: List<Detection>): List<Detection> {
        val reach = weakReachMm * FLAT_SCALE
        val pull = CLOSE_PAIR_MM * FLAT_SCALE
        return found.filter { it.cls == DartClass.DART && it.score >= weakDartScore && it.score < dartScore }.mapNotNull { weak ->
            val next = sure.minByOrNull { hypot(it.x - weak.x, it.y - weak.y) } ?: return@mapNotNull null
            val gap = hypot(next.x - weak.x, next.y - weak.y)
            if (gap > reach) return@mapNotNull null
            val k = if (gap > pull) pull / gap else 1.0
            val moved = Detection(weak.cls, weak.score, next.x + (weak.x - next.x) * k, next.y + (weak.y - next.y) * k)
            moved.takeIf { m -> sure.none { hypot(it.x - m.x, it.y - m.y) < YoloDecoder.TIP_SEPARATION * 1.5 } }
        }
    }

    companion object {
        /** The flattened training images show the 170 mm outer edge of the board at 0.37628 of their size. */
        const val HINT_MISSES_BEFORE_SEARCH = 2
        const val CLOSE_PAIR_MM = 6.0
        const val FAR_MM = 215.0
        const val FAR_DUPLICATE_MM = 12.0
        const val FAR_EVERY_LOOKS = 24
        const val MAX_REUSED_LOOKS = 10
        const val WARP_REUSE_PX = 1.0
        val ZOOMS = listOf(2.0)
        const val ZOOM_SCORE = 0.6f
        const val ZOOM_REACH_MM = 16.0
        /** About 3 mm: darts closer than this between two looks are the same dart. */
        const val SAME_DART_SHARE = 3.0 * (0.37628 / BoardGeometry.DOUBLE_OUTER_RADIUS)
        const val FLAT_SCALE = 0.37628 / BoardGeometry.DOUBLE_OUTER_RADIUS
    }
}
