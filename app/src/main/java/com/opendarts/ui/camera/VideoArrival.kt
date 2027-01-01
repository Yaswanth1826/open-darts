package com.opendarts.ui.camera

import com.opendarts.geometry.BoardGeometry
import com.opendarts.geometry.Homography
import com.opendarts.geometry.Point
import com.opendarts.vision.TrackerEvent
import com.opendarts.vision.ml.ColorFrame
import com.opendarts.vision.ml.ContactAdvice
import com.opendarts.vision.ml.FrameDetections
import com.opendarts.vision.ml.RememberedDart
import com.opendarts.vision.ml.TemporalArrival
import com.opendarts.vision.ml.TwoPassDetector
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Search the whole aligned board when pixels change without a new Personal tip.
 * Auto 5 can review an isolated Personal mark with a local crop. Two independent frames must support the
 * same isolated contact against the same pre-impact image before proposing it.
 */
internal class VideoArrival(
    private val infer: (ByteArray, ByteArray) -> ShaftContact.Estimate?,
    private val log: ((String) -> Unit)?,
    private val cropNet: ((ShaftContact.Crop) -> ShaftContact.Estimate?)? = null,
) {
    var reversedTips: ((ColorFrame, Boolean) -> List<Point>)? = null
    var motionSearch = false
    var targeted = false
    // Reuse a successful search window on the confirmation frame only.
    private var retryCentre: Point? = null
    private val locator by lazy { ImpactLocator() }
    private val mirrorValues by lazy { FloatArray(160 * 160 * 2) }
    private val cropValues by lazy { FloatArray(160 * 160 * 2) }
    private var cropFailed = false
    private val before = ByteArray(640*640)
    private val current = ByteArray(before.size)
    private val silhouette = DartSilhouette(before, current)
    private data class ShaftPair(val tip: Point, val body: Point)
    private var shaftPair: ShaftPair? = null
    private var referenceTime: Long? = null
    private var referenceCorners: List<Point>? = null
    private var currentCorners: List<Point>? = null
    private var previousSide = false
    private var proposal: TemporalArrival? = null
    private var attempted: TemporalArrival? = null
    private var signature: Signature? = null
    private var overlap: CloseOverlap? = null
    private var observedOverlap: CloseOverlap? = null
    private var hidden: HiddenThrow? = null
    private var observed: HiddenThrow? = null
    private var visible = emptyList<Point>()
    data class Probe(val before: ByteArray, val estimate: ShaftContact.Estimate, val eligible: Boolean,
        val origin: Pair<Int, Int>? = null, val personal: Point? = null, val confidence: Float? = null)
    var probe: Probe? = null
        private set
    private var disabled = false
    private val recovered = mutableListOf<Signature>()
    val pending get() = proposal != null || overlap?.pending == true

    /** A local changed-pixel signature can retain a known dart, never add one. */
    private class Signature(val board: Point, val indices: List<Int>, val values: ByteArray) {
        fun present(image: ByteArray): Boolean {
            var matches = 0
            indices.forEachIndexed { i, at ->
                if (abs((image[at].toInt() and 255) - (values[i].toInt() and 255)) < 32) matches++
            }
            return matches * 5 >= indices.size * 3
        }
    }

    fun reset(clearDarts: Boolean = false) {
        probe = null
        shaftPair = null
        observedOverlap = null
        overlap?.interrupt()
        if (clearDarts) {
            overlap = null
            recovered.clear()
            hidden = null
        }
        observed = null
        visible = emptyList()
        referenceTime = null
        referenceCorners = null
        currentCorners = null
        proposal = null
        retryCentre = null
        attempted = null
    }

    fun read(found: FrameDetections, known: List<RememberedDart>, mirrored: Boolean, now: Long): FrameDetections =
        read(found, known, mirrored, now, capture = false)

    fun read(found: FrameDetections, known: List<RememberedDart>, mirrored: Boolean, now: Long,
             capture: Boolean, hints: List<Point> = emptyList()): FrameDetections {
        probe = null
        val aligned = found.aligned
        val corners = found.calibration
        if (disabled || aligned == null || aligned.width != 640 || aligned.height != 640 ||
            corners == null || !found.fresh) {
            reset()
            return found
        }
        if (mirrored != previousSide) reset(true)
        previousSide = mirrored
        currentCorners = corners
        attempted = null
        val rgb = aligned.rgb
        var k = 0
        for (row in 0 until 640) for (col in 0 until 640) {
            val i = (row * 640 + if (mirrored) 639-col else col) * 3
            val luma = 299*(rgb[i].toInt() and 255) + 587*(rgb[i+1].toInt() and 255) + 114*(rgb[i+2].toInt() and 255)
            current[k++] = ((luma + 500) / 1000).toByte()
        }
        val fit = Homography.fromFourPoints(BoardGeometry.MODEL_CALIBRATION_POINTS, corners)
        val inverse = fit.inverse()
        val tips = found.darts.map { inverse.apply(it) }
        observed = null
        observedOverlap = null
        if (known.any { it.ignored } || overlap?.valid(now, corners, known.map { it.board }) == false) overlap = null
        val waiting = hidden
        if (waiting != null && (!waiting.valid(now, corners) || known.any { it.ignored } ||
                known.size != (if (waiting.waitingForReveal) 2 else 1))) hidden = null
        visible = if (hidden != null && tips.size == 2 && found.found == 4 &&
            tips.indices.all { found.strengthOf(it) >= .75f }) tips else emptyList()
        recovered.removeAll { sig -> known.none { !it.ignored && distance(it.board, sig.board) <= 8 } }
        val retained = recovered.filter { it.present(current) }.map { it.board }
        fun matches(dart: RememberedDart, tip: Point) =
            distance(dart.board, tip) <= 8 || dart.personal?.let { distance(it, tip) <= 3 } == true
        val old = known.map { it.board } + known.mapNotNull { it.personal }
        val newMarks = tips.indices.filter { i -> known.none { matches(it, tips[i]) } }
        val missing = known.any { dart -> !dart.ignored && (tips + retained).none { matches(dart, it) } }
        val previous = referenceCorners
        val comparable = previous != null && previous.indices.all { distance(previous[it], corners[it]) <= 5 }
        val at = referenceTime
        val ready = at != null && now-at in 65..2500 && comparable && !missing && known.size < 3
        val first = proposal
        // A rejected barrel can reappear after the true tip is scored. Keep
        // the exclusion local to this unchanged view of this particular dart.
        shaftPair = shaftPair?.takeIf { pair ->
            ready && first == null && known.none { it.ignored } && found.heldDarts.isEmpty() && retained.isEmpty() &&
                known.any { distance(it.board, pair.tip) <= 3 } && tips.any { distance(it, pair.tip) <= 3 } &&
                silhouette.unchangedAt(pair.body)
        }
        shaftPair?.let { pair ->
            val i = newMarks.singleOrNull()
            if (i != null && found.strengthOf(i) < .75f && distance(tips[i], pair.body) <= 3)
                return found.withoutBody(i, null)
        }
        val accounted = !missing && known.size in 1..2 && known.size == tips.size &&
            found.heldDarts.isEmpty() && retained.isEmpty() && newMarks.isEmpty() &&
            found.strengths.size == tips.size && found.strengths.all { it in .75f..1f } &&
            known.none { it.ignored || it.personal != null }
        val fronts = if (accounted && !motionSearch && cropNet != null && !cropFailed)
            known.map { it.board }.filter { p -> tips.any { distance(p, it) <= 2 } } else emptyList()
        val next = when {
            !ready || newMarks.isNotEmpty() -> null
            motionSearch && !cropFailed && cropNet != null -> locate(now, old, capture, first, mirrored, hints)
            !changed() -> null
            // A small registration error can move hundreds of bright wire
            // pixels. Only filter the initial Auto 5 search, never a retry.
            first == null && cropNet != null && !cropFailed && !locator.hasNewStructure(before, current) -> null
            else -> search(now, old, capture, first, known.singleOrNull()?.takeIf {
                !it.ignored && tips.size == 1 && found.found == 4 && !motionSearch
            }?.board, fronts)
        }
        val index = newMarks.singleOrNull()
        val ordinary = when {
            cropNet == null || cropFailed -> null
            ready && index != null -> review(tips[index], found.strengthOf(index), old, capture)
            targeted && known.size < 3 && comparable && at != null && now-at in 65..2500 &&
                newMarks.size in 1..2 -> {
                // A weak mark far from the landing can be an old dart read
                // differently. It must not block checking an isolated wire call.
                val strong = newMarks.singleOrNull { found.strengthOf(it) >= .8f }
                if (strong != null && newMarks.all { i -> i == strong ||
                        found.strengthOf(i) < .6f && distance(tips[i], tips[strong]) > 40 } &&
                    old.none { distance(it, tips[strong]) <= 40 })
                    review(tips[strong], found.strengthOf(strong), old, capture, remote = true)
                else null
            }
            else -> null
        }
        // A foreshortened dart can point at the camera. One earlier tip may
        // now be hidden, so check separation from every remembered position.
        val verify = reversedTips
        val advice = ordinary ?: if (verify != null && index != null && found.strengthOf(index) in .8f..1f &&
            cropNet != null && !cropFailed && !motionSearch && first == null && comparable &&
            at != null && now-at in 65..2500 && known.size < 3 && known.none { it.ignored } &&
            found.heldDarts.isEmpty() && retained.isEmpty()) {
            val raw = tips[index]
            val alternative = CompactContact.review(before, current, raw, old, cropValues, mirrorValues,
                ::local) { verify(aligned, mirrored) }
            if (alternative != null) {
                log?.invoke("auto5 compact review at=$now raw=$raw contact=$alternative")
                ContactAdvice(raw, alternative, review = true, remote = true)
            } else null
        } else null
        proposal = next
        if (first != null && next != null && now-first.firstSeen in 100..1200 &&
            distance(first.board, next.board) <= 2 &&
            BoardGeometry.hitInPicture(first.board) == BoardGeometry.hitInPicture(next.board)) {
            attempted = if (first.crossChecked && !next.crossChecked) first.copy(crossChecked = false) else first
            proposal = null
        }
        overlap?.let { evidence ->
            val tip = if (accounted && next == null && first == null && advice == null)
                tips.singleOrNull { t -> known.none { distance(it.board, t) <= 2 } } else null
            val exposed = evidence.reveal(tip, now, current)
            if (exposed != null) attempted = exposed
        }
        // A barrel can produce a second persistent Personal peak. Only compare
        // two new marks from the same look, never an old tip and a reveal.
        if (ready && !motionSearch && verify != null && first == null && found.found == 4 &&
            known.size <= 1 && known.none { it.ignored } && found.heldDarts.isEmpty() && retained.isEmpty() &&
            newMarks.size == 2 && newMarks.all { found.strengthOf(it) in .35f..<.75f }) {
            val (a, b) = newMarks
            val behindA = silhouette.onShaft(tips[a], tips[b])
            val behindB = silhouette.onShaft(tips[b], tips[a])
            val body = when {
                behindA && !behindB -> b
                behindB && !behindA -> a
                else -> null
            }
            if (body != null) {
                val tip = tips[if (body == a) b else a]
                val otherView = verify(aligned, mirrored)
                if (otherView.any { distance(it, tip) <= 3 } && otherView.none { distance(it, tips[body]) <= 8 }) {
                    log?.invoke("auto5 shaft duplicate at=$now tip=$tip body=${tips[body]}")
                    shaftPair = ShaftPair(tip, tips[body])
                    // Keep the original reading. Two fresh, stable views still
                    // have to agree, including for a tip beside an older dart.
                    return found.withoutBody(body, ContactAdvice(tip, tip, review = true, adjacent = true))
                }
            }
        }
        if (retained.isEmpty() && attempted == null && advice == null) return found
        return FrameDetections(found.corners, found.darts, found.strengths, true,
            found.heldDarts + retained.map { fit.apply(it) }, aligned, attempted, advice, mirrored)
    }

    private fun FrameDetections.withoutBody(index: Int, contact: ContactAdvice?) =
        FrameDetections(corners, darts.filterIndexed { i, _ -> i != index },
            strengths.filterIndexed { i, _ -> i != index }, aligned = aligned,
            advice = contact, reflected = reflected)

    /** Called after the normal hand, motion, removal and capacity checks. */
    fun finish(now: Long, stable: Boolean, pendingPersonal: Boolean, scored: List<Point>): TrackerEvent.EarlierImpact? {
        val corners = currentCorners
        if (!stable || corners == null) {
            if (scored.isNotEmpty()) {
                hidden = null
                overlap = null
            }
            reset()
            return null
        }
        val evidence = overlap
        val exposed = attempted?.takeIf { it.revealedBehind != null && scored.singleOrNull() == it.board }
        if (scored.isNotEmpty()) {
            if (exposed != null || scored.size != 1 || evidence?.follow(scored.single(), now) != true) overlap = null
        } else if (!pendingPersonal && !pending && evidence == null) {
            overlap = observedOverlap
            if (overlap != null) log?.invoke("auto5 close shaft at=$now")
        }
        val earlier = when {
            exposed != null -> {
                hidden = null
                evidence?.earlier()
            }
            scored.isNotEmpty() -> checkOrder(now, scored)
            else -> {
                if (!pendingPersonal && !pending && hidden == null) hidden = observed
                null
            }
        }
        val contact = attempted?.board
        if (attempted?.revealedBehind == null && contact != null && scored.any { distance(contact, it) < 1 }) {
            signature?.let { recovered += it }
        }
        if (pendingPersonal || pending) return earlier
        current.copyInto(before)
        referenceCorners = corners
        referenceTime = now
        return earlier
    }

    private fun checkOrder(now: Long, scored: List<Point>): TrackerEvent.EarlierImpact? {
        val evidence = hidden ?: return null
        hidden = null
        val tip = scored.singleOrNull() ?: return null
        if (visible.size != 2 || visible.none { distance(it, tip) <= 3 }) return null
        val other = visible.singleOrNull { distance(it, tip) > 3 } ?: return null
        val first = !evidence.waitingForReveal
        val earlier = evidence.confirm(now, tip, other, current)
        if (first && evidence.waitingForReveal) hidden = evidence
        return earlier
    }

    private fun changed(limit: Int = 1150): Boolean {
        var count = 0
        // Sparse prefilter prevents running the auxiliary network on idle frames,
        // full-frame exposure changes and large occlusions.
        for (y in 40 until 600 step 4) for (x in 40 until 600 step 4) {
            val i = y * 640 + x
            if (difference(i) >= 40 && ++count > limit) return false
        }
        return count >= 18
    }

    private fun local(crop: ShaftContact.Crop): ShaftContact.Estimate? = try {
        cropNet?.invoke(crop)
    } catch (e: Exception) {
        cropFailed = true
        log?.invoke("auto5 crop disabled ${e.javaClass.simpleName}")
        null
    }

    private fun review(raw: Point, score: Float, old: List<Point>, capture: Boolean, remote: Boolean = false): ContactAdvice? {
        // A displacement of 12 mm along the shaft and 3 mm across it cannot
        // change a score more than 12.5 mm from a wire. Skip clear singles.
        val margin = BoardGeometry.wireMarginMm(raw)
        val adjacent = old.any { distance(raw, it) <= 20 }
        if (score < .35f || hypot(raw.x, raw.y) > 182 || (adjacent && (!motionSearch || score < .75f)) ||
            (score >= .75f && margin > 12.5) || !changed(if (motionSearch) 2600 else 1150)) return null
        val start = System.currentTimeMillis()
        val crop = ShaftContact.videoCrop(before, current, raw, cropValues)
        val hit = local(crop) ?: return null
        val p = hit.board
        val support = hit.tip + hit.shaft
        // Axis coordinates are image pixels (y down), board coordinates have y up.
        val dx = raw.x - p.x
        val dy = p.y - raw.y
        val along = dx*hit.axisX + dy*hit.axisY
        val across = abs(dx*hit.axisY - dy*hit.axisX)
        val different = BoardGeometry.hitInPicture(raw) != BoardGeometry.hitInPicture(p)
        // Clear high-confidence agreements need no shaft corridor scan.
        if (targeted && !different && score !in .55f..<.75f && !adjacent) return null
        val clear = support >= 10 && hit.shaft >= 1.5 && hit.axisLength >= 10 &&
            hypot(p.x, p.y) <= 170 && old.none { distance(p, it) <= (if (adjacent) 8 else 20) } &&
            shaftChanges(hit).size >= 32
        val marginAtContact = BoardGeometry.wireMarginMm(p)
        // A near-wire correction outside Auto 5's gate needs agreement in
        // both orientations on each of the two fresh observations.
        val corroborated = !remote && motionSearch && !adjacent && clear && different && support >= 12 &&
            along in 5.0..12.0 && across <= 2 && marginAtContact >= .25 &&
            (along < 6 || marginAtContact < 1) && agrees(crop, hit, 1.5)
        val advice = when {
            !clear -> null
            remote && different && along in 6.0..12.0 && across <= 2 && support >= 13 &&
                marginAtContact >= .5 && agrees(crop, hit, 1.25) ->
                ContactAdvice(raw, p, review = true, remote = true)
            remote -> null
            // A second tip beside an existing dart can land inside the old
            // change window. Require both the old mark and a distinct shaft.
            adjacent && support >= 12 && hit.shaft >= 3 && !different && distance(raw, p) <= 3 ->
                ContactAdvice(raw, raw, review = true, adjacent = true)
            adjacent && support >= 12 && hit.shaft >= 3 && different && along in 6.0..12.0 &&
                across <= 2 && marginAtContact >= 1 && agrees(crop, hit, 2.0) ->
                ContactAdvice(raw, p, review = true, adjacent = true)
            adjacent -> null
            corroborated -> ContactAdvice(raw, p, review = true)
            // Small offsets can be a wire or registration error. Require
            // roughly a barrel width of separation along the predicted axis.
            different && along in 6.0..12.0 && across <= 3 && BoardGeometry.wireMarginMm(p) >= 1.0 ->
                ContactAdvice(raw, p, review = true)
            !different && score in .55f..<.75f && support >= 12 && distance(raw, p) <= 2 &&
                margin >= 3 && BoardGeometry.wireMarginMm(p) >= 3 -> ContactAdvice(raw, p, review = false)
            else -> null
        }
        if (capture && (different || advice != null))
            probe = Probe(before.copyOf(), hit, advice != null, crop.x to crop.y, raw, score)
        val decision = if (advice == null) "retain" else if (different) "review" else "agree"
        log?.invoke("auto5 crop $decision personal=${BoardGeometry.hitInPicture(raw)} shaft=${BoardGeometry.hitInPicture(p)} score=$score support=$support along=$along across=$across ms=${System.currentTimeMillis()-start}")
        return advice
    }

    private fun agrees(crop: ShaftContact.Crop, hit: ShaftContact.Estimate, tolerance: Double): Boolean {
        val reflected = local(ShaftContact.reflect(crop, mirrorValues)) ?: return false
        val other = ShaftContact.unreflect(crop, reflected)
        return other.tip + other.shaft >= 10 && other.shaft >= 1.5 && other.axisLength >= 10 &&
            hit.axisX*other.axisX + hit.axisY*other.axisY >= .85 &&
            distance(hit.board, other.board) <= tolerance &&
            BoardGeometry.hitInPicture(hit.board) == BoardGeometry.hitInPicture(other.board)
    }

    /** Motion locates a crop, never a score. A second fresh view is still required. */
    private fun locate(now: Long, old: List<Point>, capture: Boolean, first: TemporalArrival?,
                       mirrored: Boolean, hints: List<Point>): TemporalArrival? {
        val start = System.currentTimeMillis()
        val retry = first?.takeIf { now-it.firstSeen in 100..1200 }
        val region = locator.locate(before, current, mirrored)
        if (locator.broad || locator.residual < 8) return null
        val previous = retryCentre.takeIf { retry != null }
        retryCentre = null
        // Faint motion blur may resemble a complete shaft. Require a
        // footprint of at least two dozen registration-resistant grid sites
        // before letting weaker evidence augment the Auto 6 path.
        val canRetry = targeted && locator.residual >= 24
        if (canRetry) {
            // A sub-threshold Personal mark only aims a new shaft search.
            // It is never passed to the tracker as a detected dart.
            val hint = hints.filter { h -> old.none { distance(it, h) <= 20 } }.singleOrNull()
            if (hint != null) hinted(hint, old, capture, now, mirrored)?.let { return it }
            if (previous != null) return refine(previous, old, capture, now, mirrored)
        }
        val centre = retry?.board ?: region
        if (centre != null) {
            val crop = ShaftContact.videoCrop(before, current, centre, cropValues)
            val hit = local(crop)
            if (hit != null) {
                val p = hit.board
                val support = hit.tip + hit.shaft
                // A disjoint flight can have a convincing local peak at the
                // wrong end. In that case consult the entire board.
                val facesCamera = if (mirrored) hit.axisX > .2 else hit.axisX < -.2
                val eligible = (retry != null || locator.concentrated && facesCamera) && support >= 9 && hit.shaft >= 1.5 && hit.axisLength >= 10 &&
                    hypot(p.x, p.y) <= 170 && BoardGeometry.wireMarginMm(p) >= 2 &&
                    old.none { distance(p, it) <= 20 } && distance(centre, p) <= 44
                val indices = if (eligible) shaftChanges(hit) else emptyList()
                val allow = indices.size >= 32 && (support >= 12 || agrees(crop, hit, 2.0))
                if (capture && support >= 8) probe = Probe(before.copyOf(), hit, allow, crop.x to crop.y)
                log?.invoke("auto6 local ${BoardGeometry.hitInPicture(p)} support=$support eligible=$allow ms=${System.currentTimeMillis()-start}")
                if (allow) {
                    signature = Signature(p, indices, ByteArray(indices.size) { current[indices[it]] })
                    return TemporalArrival(p, now)
                }
                if (canRetry && support >= 6 && hit.shaft >= 1 && facesCamera && distance(p, centre) <= 48) {
                    refine(p, old, capture, now, mirrored)?.let { return it }
                }
                if (retry != null) return null
            }
        }
        if (!changed()) return null
        return search(now, old, capture, null)
    }

    /** Raw Personal peaks can guide a crop, but cannot create or retain a dart.
     * Use the original detector orientation only to map the aim point. */
    fun weakHints(flat: TwoPassDetector.FlatObservation?): List<Point> {
        if (!targeted || flat == null) return emptyList()
        return flat.marks.filter { it.cls == com.opendarts.vision.ml.DartClass.DART && it.score in .12f..<.35f }
            .map {
                val x = if (flat.mirrored) 1.0 - it.x else it.x
                Point((x-.5)/TwoPassDetector.FLAT_SCALE, (.5-it.y)/TwoPassDetector.FLAT_SCALE)
            }
    }

    private fun hinted(hint: Point, old: List<Point>, capture: Boolean, now: Long, mirrored: Boolean): TemporalArrival? {
        val crop = ShaftContact.videoCrop(before, current, hint, cropValues)
        val hit = local(crop) ?: return null
        val p = hit.board
        if (hit.axisLength < 10 || hit.shaft < .5 || hit.tip < 3 || hit.tip+hit.shaft < 4 ||
            (if (mirrored) hit.axisX < .3 else hit.axisX > -.3) ||
            distance(hint, p) > 3 || hypot(p.x, p.y) > 170 || old.any { distance(p,it) <= 20 } ||
            BoardGeometry.wireMarginMm(p) < 2 || BoardGeometry.hitInPicture(p) != BoardGeometry.hitInPicture(hint)) return null
        return proposalFrom(crop, hit, capture, now, "hint", 64)
    }

    /** Retry a displaced or uncertain peak at a different sampling phase.
     * Both time channels are flipped together for the orientation check.
     * They are still one observation. Only a new frame can confirm it. */
    private fun refine(aim: Point, old: List<Point>, capture: Boolean, now: Long, mirrored: Boolean): TemporalArrival? {
        val crop = ShaftContact.centered(before, current, aim, cropValues)
        val hit = local(crop) ?: return null
        val p = hit.board
        if (distance(p,aim) > 14 || hypot(p.x,p.y) > 170 || old.any { distance(p,it) <= 20 } ||
            hit.axisLength < 10 || hit.tip+hit.shaft < 8 || hit.shaft < 1.5 ||
            (if (mirrored) hit.axisX < .2 else hit.axisX > -.2)) return null
        val margin = BoardGeometry.wireMarginMm(p)
        if (margin < 1 || margin < 2 && hit.tip+hit.shaft < 12) return null
        val reverse = local(ShaftContact.reflect(crop, mirrorValues)) ?: return null
        val second = ShaftContact.unreflect(crop, reverse)
        if (second.axisLength < 10 || second.shaft < 1.5 || second.tip+second.shaft < 8 ||
            hit.axisX*second.axisX + hit.axisY*second.axisY < .9 ||
            distance(p,second.board) > 1.5 || BoardGeometry.wireMarginMm(second.board) < 1 ||
            BoardGeometry.hitInPicture(p) != BoardGeometry.hitInPicture(second.board)) return null
        val result = proposalFrom(crop, hit, capture, now, "phase", 40) ?: return null
        retryCentre = aim
        return result.copy(crossChecked = true)
    }

    private fun proposalFrom(crop: ShaftContact.Crop, hit: ShaftContact.Estimate, capture: Boolean,
                             now: Long, source: String, required: Int): TemporalArrival? {
        val indices = shaftChanges(hit)
        if (indices.size < required) return null
        if (capture) probe = Probe(before.copyOf(), hit, true, crop.x to crop.y)
        signature = Signature(hit.board, indices, ByteArray(indices.size) { current[indices[it]] })
        log?.invoke("auto7 $source ${BoardGeometry.hitInPicture(hit.board)} pixels=${indices.size} support=${hit.tip+hit.shaft}")
        return TemporalArrival(hit.board, now)
    }

    private fun search(now: Long, old: List<Point>, capture: Boolean, first: TemporalArrival?,
                       front: Point? = null, fronts: List<Point> = emptyList()): TemporalArrival? {
        val start = System.currentTimeMillis()
        val crop = if (cropNet != null && !cropFailed && first != null && now-first.firstSeen in 100..1200)
            ShaftContact.videoCrop(before, current, first.board, cropValues) else null
        val estimate = try {
            if (crop == null) infer(before, current) else local(crop)
        } catch (e: Exception) {
            disabled = true
            log?.invoke("auto4 shaft disabled ${e.javaClass.simpleName}")
            return null
        }
        val elapsed = System.currentTimeMillis() - start
        if (estimate == null) {
            log?.invoke("auto4 shaft none ms=$elapsed")
            return null
        }
        val p = estimate.board
        val support = estimate.tip + estimate.shaft
        val eligible = support >= 12 && estimate.shaft >= 1.5 && estimate.axisLength >= 10 &&
            hypot(p.x, p.y) <= 170 && BoardGeometry.wireMarginMm(p) >= 2 &&
            old.none { distance(p, it) <= 20 }
        val indices = if (eligible) shaftChanges(estimate) else emptyList()
        val flight = indices.size >= 32 && crop != null && !motionSearch &&
            silhouette.isFlight(estimate, previousSide) { aim ->
                local(ShaftContact.videoCrop(before, current, aim, cropValues))
            }
        // A conflicting opposite endpoint can prove the flight is wrong.
        // It cannot tell us the score of a buried tip. Leave the slot open.
        if (flight) log?.invoke("auto5 rejected flight at=$now board=$p")
        val allow = indices.size >= 32 && !flight
        if (!allow && first == null && overlap == null) {
            val anchor = fronts.singleOrNull { distance(it, p) <= 11 }
            if (anchor != null) observedOverlap = CloseOverlap.observe(anchor, estimate, now,
                requireNotNull(currentCorners), before, current)
        }
        if (!allow && hidden == null && first == null && front != null && cropNet != null && !cropFailed) {
            observed = HiddenThrow.observe(front, estimate, now, requireNotNull(currentCorners), before, current)
        }
        if (capture && (support >= 8 || observedOverlap != null))
            probe = Probe(before.copyOf(), estimate, allow, crop?.let { it.x to it.y })
        signature = if (allow) Signature(p, indices, ByteArray(indices.size) { current[indices[it]] }) else null
        log?.invoke("auto4 shaft ${BoardGeometry.hitInPicture(p)} board=$p support=$support barrel=${estimate.shaft} eligible=$allow ms=$elapsed")
        return if (allow) TemporalArrival(p, now) else null
    }

    /** Check the visible barrel out to 64 pixels along its predicted direction.
     * A buried contact may have no changed pixels at the entry point itself. */
    private fun shaftChanges(hit: ShaftContact.Estimate): List<Int> {
        val x = (320 + hit.board.x * 640 * TwoPassDetector.FLAT_SCALE).roundToInt()
        val y = (320 - hit.board.y * 640 * TwoPassDetector.FLAT_SCALE).roundToInt()
        val indices = mutableListOf<Int>()
        for (dy in -68..68 step 2) for (dx in -68..68 step 2) {
            val along = dx*hit.axisX + dy*hit.axisY
            if (along !in 0.0..64.0 || abs(dy*hit.axisX - dx*hit.axisY) > 10) continue
            val i = (y + dy) * 640 + x + dx
            if (difference(i) >= 40) indices.add(i)
        }
        return indices
    }

    private fun difference(i: Int) = abs((current[i].toInt() and 255) - (before[i].toInt() and 255))
    private fun distance(a: Point, b: Point) = hypot(a.x-b.x, a.y-b.y)
}
