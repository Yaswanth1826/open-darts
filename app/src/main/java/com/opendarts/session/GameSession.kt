package com.opendarts.session

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import com.opendarts.billing.Access
import com.opendarts.billing.EntitlementProvider
import com.opendarts.game.bot.DartBot
import com.opendarts.game.engine.BullOff
import com.opendarts.game.engine.BullOffState
import com.opendarts.game.engine.DartGame
import com.opendarts.game.engine.DartTrace
import com.opendarts.game.engine.GameAction
import com.opendarts.game.engine.GameLog
import com.opendarts.game.engine.TurnTrace
import com.opendarts.game.engine.Outcome
import com.opendarts.game.engine.Toss
import com.opendarts.game.engine.VisitCall
import com.opendarts.game.model.DartHit
import com.opendarts.game.x01.X01Game
import com.opendarts.game.x01.X01State
import com.opendarts.geometry.BoardGeometry
import com.opendarts.geometry.Point
import com.opendarts.vision.TrackerEvent
import com.opendarts.vision.ml.ScoreReview
import com.opendarts.vision.ml.MlTrackerConfig
import com.opendarts.vision.ml.MlDartTracker
import kotlin.math.hypot
import kotlin.random.Random

enum class CalloutKind { PLAIN, GOOD, BUST }

/** A short sound played with the flash for the moments that are shown rather than spoken. */
enum class SoundEffect { BUST, GAME_SHOT }

/** The big word flashed over the board when a visit ends, e.g. NO SCORE, 60, 180 or GAME SHOT. A bust is shown as NO SCORE, as a referee calls it. */
data class Callout(val player: String, val text: String, val kind: CalloutKind, val id: Int) {
    /** A bust and the game shot are only shown (with a sound effect), never read out; scores and the 180 are spoken. */
    val spoken: Boolean get() = kind == CalloutKind.PLAIN || text == "180"
    val effect: SoundEffect? get() = when {
        kind == CalloutKind.BUST -> SoundEffect.BUST
        text == "GAME SHOT" -> SoundEffect.GAME_SHOT
        else -> null
    }

    companion object {
        fun of(player: String, call: String, id: Int): Callout {
            val kind = when (call) {
                "Bust" -> CalloutKind.BUST
                "Game shot", "One hundred and eighty" -> CalloutKind.GOOD
                else -> CalloutKind.PLAIN
            }
            val text = when (call) {
                "One hundred and eighty" -> "180"
                "Bust" -> "NO SCORE"
                else -> call.uppercase()
            }
            return Callout(player, text, kind, id)
        }
    }
}

/** Holds the running game across configuration changes and exposes a revision counter for Compose. */
class GameSession : ViewModel() {
    var setup by mutableStateOf(GameSetup())
        private set
    /** The setup being edited on the setup screen. */
    var draft by mutableStateOf(GameSetup())

    var game: DartGame<*>? by mutableStateOf(null)
        private set
    var revision by mutableIntStateOf(0)
        private set
    var message by mutableStateOf("")
        private set
    var dismissedResult by mutableStateOf(false)
    /** Set once the user calibrated by hand; the camera then uses that instead of searching for the board. */
    var manualCalibration by mutableStateOf(false)

    /** Where each dart of the turn on screen was seen, and which ones hide behind another. */
    private val trace = TurnTrace()
    var cameraReport = CameraReport()
        private set

    /** Everything played so far, saved after every change so an unfinished game survives the app being closed. */
    private val log = GameLog()
    private var saver: GameSaver? = null

    /** Connects the place unfinished games are kept and picks up the game that was saved there, if none is running. */
    fun attach(saver: GameSaver) {
        this.saver = saver
        if (game != null) return
        val (saved, savedLog, counted) = saver.load() ?: return
        val restored = runCatching { saved.buildGame().also { savedLog.replay(it) } }.getOrNull()
        if (restored == null) { saver.clear(); return }
        setup = saved
        cameraCounted = counted
        cancelScoreReview()
        game = restored
        // The latest history entry is taken to be this game, finished or not, so it is updated rather than counted twice.
        val last = history?.all()?.firstOrNull()
        recorded = restored.hasDarts && last != null && last.finished == restored.isFinished
        recordedFinished = recorded && restored.isFinished
        gameId = if (recorded) last!!.id else System.currentTimeMillis()
        log.clear()
        savedLog.actions.forEach(log::add)
        trace.sync(restored.turnHits.size)
        cameraReport = CameraReport().also { it.restore(restored.turnHits) }
        message = "Welcome back \u2013 ${restored.currentPlayer.name} to throw"
        dismissedResult = false
        revision++
    }

    // Only the accepted camera event may arm a recheck. Every intervening
    // scorecard change invalidates it, including an edit back to the original.
    private var reviewFirstSeen by mutableStateOf<Long?>(null)
    internal var revealedDart by mutableStateOf<RevealedDart?>(null)
        private set
    internal fun dismissReveal() { revealedDart = null }
    internal var reversibleReview by mutableStateOf<ScoreReview?>(null)
        private set
    internal fun cancelScoreReview() {
        reviewFirstSeen = null
        reversibleReview = null
    }

    private fun changed(forceHistory: Boolean = false) {
        dismissReveal()
        cancelScoreReview()
        revision++
        if (game != null) {
            saveProgress()
            syncHistory(forceHistory)
        }
    }

    /** Where finished games are kept for the Stats tab; null in tests. */
    var history: MatchHistory? = null

    private var gameId = System.currentTimeMillis()
    private var recorded = false
    private var recordedFinished = false

    /**
     * Keeps this game's entry in the history up to date, so the Stats tab counts every dart even when the game is left unfinished.
     * It is rewritten when a visit ends, when the game finishes and when an undo reopens it; an edit after the end is picked up too.
     */
    private fun syncHistory(force: Boolean = false) {
        val g = game ?: return
        val book = history ?: return
        if (!g.hasDarts) {
            if (recorded) { book.remove(gameId); recorded = false }
            recordedFinished = false
            return
        }
        if (force || !recorded || g.isFinished || g.turnOver || g.turnHits.isEmpty() || recordedFinished) {
            book.add(MatchRecord.of(gameId, setup, g))
            recorded = true
            recordedFinished = g.isFinished
        }
    }

    val isRunning: Boolean get() = game != null

    /** What the camera knew about the darts on the board when its screen went away, so a turned phone or a pause does not score them again. */
    var cameraMemory: MlDartTracker.Memory? = null

    /** Set by the camera screen: the dart seen at this spot (mm) was undone, so the camera must not count it towards the three on the board. */
    var onForget: ((Point) -> Unit)? = null

    /** NEXT can advance before the camera has verified a pull. */
    var onManualHandover: (() -> Unit)? = null

    /** The player explicitly confirmed a clear board during the bull-off. */
    var onBullOffClear: (() -> Unit)? = null

    /** Set by the screen while it is showing: a dart was scored (from the camera or the keypad), and what to say when a visit ends. */
    var onDart: ((DartHit) -> Unit)? = null
    var onVisit: ((String) -> Unit)? = null
    var onCancelSpeech: (() -> Unit)? = null
    var onEffect: ((SoundEffect) -> Unit)? = null

    /** Set by the screen: said after the visit call, as the next player steps up (queued behind it). */
    var onTurn: ((String) -> Unit)? = null

    /** Set by the screen from the settings: the caller tells a player in checkout range what they require, for premium players. */
    var fullCaller = false

    /** The latest visit call, for the screen to flash; the screen clears it once shown. */
    var callout by mutableStateOf<Callout?>(null)
        private set
    private var calloutId = 0

    fun clearCallout(id: Int) { if (callout?.id == id) callout = null }

    private fun visitEnded(g: DartGame<*>, call: String) {
        val flash = Callout.of(g.currentPlayer.name, call, ++calloutId)
        callout = flash
        if (flash.spoken) onVisit?.invoke(call)
        flash.effect?.let { onEffect?.invoke(it) }
    }

    private fun turnStarted(g: DartGame<*>) {
        if (g.isFinished || g.currentPlayer.isBot || !fullCaller || entitlements?.access()?.premium == false) return
        VisitCall.requirement(g)?.let { onTurn?.invoke(it) }
    }

    /** After a bust or a leg won with fewer than three darts, further darts do not count; the camera still sees them until the board is cleared. */
    private var turnEndedEarly = false

    /** A verified pull can outlive the editor if Android recreates the camera screen. */
    internal var pullPending by mutableStateOf(false)
        private set

    fun cameraDartsRemoved(whileEditing: Boolean = false) {
        turnEndedEarly = false
        pullPending = whileEditing && game?.turnHits?.isNotEmpty() == true
    }

    internal fun finishCameraEdit() {
        if (pullPending) dartsPulled()
    }

    private fun completedCall(g: DartGame<*>): String? =
        if (g.turnOver) VisitCall.of(g, g.lastOutcome) else null

    private fun cancelCall() {
        callout = null
        onCancelSpeech?.invoke()
    }

    /** Replaying an edit may change the result of a later dart. Only a new throw gets a beep. */
    private fun scored(g: DartGame<*>, newDart: DartHit?, previousCall: String? = null) {
        turnEndedEarly = g.turnOver && g.turnHits.size < g.dartsPerTurn
        if (newDart != null) onDart?.invoke(newDart)
        val call = completedCall(g)
        if (call == previousCall) return
        if (previousCall != null) cancelCall()
        if (call != null) visitEnded(g, call)
    }

    /** Decides who may use the camera; null means everything is allowed (tests, keypad-only builds). */
    var entitlements: EntitlementProvider? = null

    /** Set when a camera request was refused, so the screen can offer the subscription. */
    var paywall by mutableStateOf(false)

    /** What the paywall is about when it is not the camera, e.g. "the dart bot". */
    var paywallFeature by mutableStateOf<String?>(null)

    // Coverage belongs to the match, even after undo, restart, or a switch to keypad.
    private var cameraCounted = false
    val hasCameraReport: Boolean get() = cameraCounted || setup.input == InputMode.CAMERA

    private fun saveProgress() { saver?.save(SavedGame(setup, log, cameraCounted)) }

    private fun cameraAllowed(access: Access? = entitlements?.access()): Boolean {
        if (access?.canUseCamera != false) return true
        paywallFeature = null
        paywall = true
        return false
    }

    /** Called only after the game has accepted a camera throw for scoring or measurement. */
    private fun claimCamera(): Boolean {
        if (setup.input != InputMode.CAMERA) return false
        if (cameraCounted) return true
        val access = entitlements?.access()
        if (!cameraAllowed(access)) {
            switchInput(InputMode.MANUAL)
            return false
        }
        if (access?.premium == false) entitlements?.useFreeGame()
        cameraCounted = true
        return true
    }

    /** Whether [s] may be started, raising the [paywall] when not; uses up nothing, so it can run before a bull-off. */
    fun preflight(s: GameSetup): Boolean {
        if (s.botLevel > 0 && entitlements?.access()?.premium == false) { paywallFeature = "the dart bot"; paywall = true; return false }
        if (s.kind == GameKind.WEAK_SPOTS && entitlements?.access()?.premium == false) { paywallFeature = "weak-spot drills"; paywall = true; return false }
        paywallFeature = null
        return s.input != InputMode.CAMERA || cameraAllowed()
    }

    /** Starts a game; returns false (and raises [paywall]) when it needs the camera and the player may not use it. */
    fun start(requested: GameSetup): Boolean {
        val newSetup = requested.copy(seed = Random.nextInt())
        if (!preflight(newSetup)) return false
        cameraCounted = false
        begin(newSetup)
        return true
    }

    private fun begin(newSetup: GameSetup) {
        setup = newSetup
        game = newSetup.buildGame()
        cameraReport = CameraReport()
        gameId = System.currentTimeMillis()
        recorded = false
        recordedFinished = false
        turnEndedEarly = false
        pullPending = false
        cameraMemory = null
        callout = null
        bullOff = null
        bullOffWait = false
        log.clear()
        trace.sync(0)
        message = "${game!!.currentPlayer.name} to throw"
        dismissedResult = false
        changed()
    }

    /** The camera bull-off that is running before the game, or null. While it runs the camera's darts go to it, not to the game. */
    var bullOff by mutableStateOf<BullOffState?>(null)
        private set

    /** A bull-off dart is still in the board. It has to come out before the next player throws, so nobody can hit it. */
    var bullOffWait by mutableStateOf(false)
        private set

    /** Right after [start]: has the players throw at the bull first. The game begins, with the winner first, in [bullOffStart]. */
    fun beginBullOff() {
        val g = game ?: return
        if (g.players.size < 2) return
        bullOff = BullOffState(g.players.size, setup.botIndex)
        bullOffWait = false
        message = "Bull-off: the closest to the bull throws first"
    }

    val bullOffPlayer: Int? get() = if (bullOffWait) bullOff?.tosses?.keys?.lastOrNull() else null

    /** The overlay and distance are projections of the same accepted throw. */
    val bullOffSpot: Point? get() {
        val player = bullOffPlayer ?: return null
        val toss = bullOff?.tosses?.get(player) ?: return null
        return Point(toss.x ?: return null, toss.y ?: return null)
    }

    private fun bullOffDart(hit: DartHit, spot: Point?): Boolean {
        val s = bullOff ?: return false
        val player = s.next ?: return false
        if (bullOffWait || player == s.bot || spot == null || !hypot(spot.x, spot.y).isFinite()) return false
        if (!cameraCounted) {
            if (!claimCamera()) return false
            // A bull-off measurement does not go through the normal game log.
            saveProgress()
        }
        bullOff = s.thrown(player, Toss(hit, spot.x, spot.y))
        bullOffWait = true
        return true
    }

    /** The bot's turn at the bull. */
    fun bullOffBot() {
        val s = bullOff ?: return
        val player = s.next ?: return
        if (player == s.bot && !bullOffWait) bullOff = s.thrown(player, BullOff.botToss(setup.botLevel))
    }

    fun bullOffAgain() { bullOff = bullOff?.again() }

    fun bullOffCloser(player: Int) { bullOff = bullOff?.closer(player) }

    fun bullOffDelete(player: Int) {
        val state = bullOff ?: return
        applyBullOffEdit(state.delete(player))
    }

    fun bullOffUndo() {
        val state = bullOff ?: return
        applyBullOffEdit(state.undone())
    }

    private fun applyBullOffEdit(edited: BullOffState) {
        val active = bullOffPlayer
        if (active != null && active !in edited.tosses) {
            // Invalidate queued readings and keep matching the deleted dart until it leaves.
            onManualHandover?.invoke()
            bullOffWait = false
        }
        bullOff = edited
    }

    /** A confirmed empty board also releases a repeat at exactly the old position. */
    fun bullOffDartOut() {
        if (bullOff == null || !bullOffWait) return
        onBullOffClear?.invoke()
        dartsPulled()
    }

    /** Starts the game with the bull-off winner throwing first. [forget] when the darts are still in the board, so the camera does not count them. */
    fun bullOffStart(forget: Boolean) {
        val s = bullOff ?: return
        if (s.winner == null) return
        if (forget) s.tosses.filterKeys { it != s.bot }.values.forEach { if (it.x != null && it.y != null) onForget?.invoke(Point(it.x!!, it.y!!)) }
        begin(setup.inOrder(s.order))
    }

    fun rematch() { start(setup) }

    /** The camera must not count the darts of the turn on screen once the game goes back, so they are forgotten while they are still in the board. */
    private fun forgetTurnDarts(g: DartGame<*>) {
        for (i in 0 until g.turnHits.size) trace.spotOf(i)?.let { onForget?.invoke(it) }
    }

    /** Whether the game has legs to restart one by one. */
    val canRestartLeg: Boolean get() = (game as? X01Game)?.config?.let { it.legsToWin > 1 || it.setsToWin > 1 } == true

    /** Starts the same game again from the first dart. What was played is dropped from the stats, as if it never happened. */
    fun restartMatch() {
        val g = game ?: return
        if (bullOff != null) return
        forgetTurnDarts(g)
        if (recorded) history?.remove(gameId)
        begin(setup)
        message = "Match restarted \u2013 ${game!!.currentPlayer.name} to throw"
    }

    /** Throws away the leg in play (and any darts of it) and starts it again with the same player first; earlier legs stay. */
    fun restartLeg() {
        val g = game ?: return
        if (bullOff != null || !canRestartLeg) return
        val keep = log.actions.take(legStart()).toMutableList()
        val fresh = setup.buildGame()
        GameLog(keep).replay(fresh)
        if ((fresh.gameState as? X01State)?.legPending == true) { fresh.endTurn(); keep += GameAction.NextTurn }
        forgetTurnDarts(g)
        game = fresh
        cameraReport = CameraReport()
        log.clear()
        keep.forEach(log::add)
        turnEndedEarly = false
        pullPending = false
        callout = null
        cameraMemory = null
        trace.sync(0)
        dismissedResult = false
        message = "Leg restarted \u2013 ${fresh.currentPlayer.name} to throw"
        changed()
    }

    /** How many actions of the log came before the leg in play: the point in the replay where the legs played last went up. */
    private fun legStart(): Int {
        val replay = setup.buildGame()
        val starts = mutableListOf(0)
        var level = 0
        log.actions.forEachIndexed { i, action ->
            GameLog(listOf(action)).replay(replay)
            val now = (replay.gameState as? X01State)?.legsPlayed ?: 0
            // A leg ends when play moves on: with the next turn, or with the first dart of the next leg, which already belongs to the new one.
            while (now > level) { level++; starts += if (action is GameAction.Throw) i else i + 1 }
            while (now < level) { level--; starts.removeAt(starts.lastIndex) }
        }
        return starts[level]
    }

    /** Switches between camera and keypad scoring in the middle of a game; the camera may be refused. */
    fun switchInput(mode: InputMode) {
        if (mode == InputMode.CAMERA && !cameraCounted && !cameraAllowed()) return
        bullOff = null
        bullOffWait = false
        setup = setup.copy(input = mode)
        pullPending = false
        cameraMemory = null
        changed()
    }

    /** Quits for good: the unfinished game is thrown away. (Leaving the screen with Back keeps it for Resume.) */
    fun leave() {
        cancelScoreReview()
        syncHistory(force = true)
        game = null
        cameraCounted = false
        pullPending = false
        bullOff = null
        bullOffWait = false
        cameraMemory = null
        callout = null
        log.clear()
        saver?.clear()
        revision++
    }

    internal data class RevealedDart(val slot: Int, val front: Int, val spot: Point, val hit: DartHit,
                                     val first: Long, val revision: Int)

    /**
     * "Behind" already consumed a slot. Bind a nearby camera contact to that
     * slot once, preserving the player's score until they choose to change it.
     * A normal unreported hidden dart needs no special handling.
     */
    private fun bindHiddenDart(hit: DartHit, spot: Point, first: Long): Int? {
        val g = game ?: return null
        if (setup.input != InputMode.CAMERA || bullOff != null || g.isFinished || g.currentPlayer.isBot ||
            hit != BoardGeometry.hitInPicture(spot)) return null
        val slot = g.turnHits.indices.singleOrNull { index ->
            val front = trace.behindOf(index)?.let { trace.spotOf(it) } ?: return@singleOrNull false
            hypot(spot.x - front.x, spot.y - front.y) <= MlTrackerConfig.VERIFIED.driftMm
        } ?: return null
        val front = requireNotNull(trace.behindOf(slot))
        trace.revealed(slot, spot)
        cancelScoreReview()
        revision++
        revealedDart = RevealedDart(slot, front, spot, hit, first, revision)
        message = "Dart ${slot + 1} visible: ${hit.label}. Kept ${g.turnHits[slot].label}."
        return slot
    }

    internal enum class CameraDecision { SCORED, REVEALED, REJECTED, BULL_OFF }

    // Ordering evidence belongs only to two uninterrupted automatic scores.
    // Editing, undo, NEXT and a restored game invalidate the revision.
    private var autoRevision = -1
    private var frontTime = 0L
    private var followingTime = 0L

    internal fun acceptAutoTip(hit: DartHit, spot: Point, first: Long?, newImpactAfterClear: Boolean = false,
                               earlier: TrackerEvent.EarlierImpact? = null): CameraDecision {
        val g = game ?: return CameraDecision.REJECTED
        if (bullOff != null) return if (bullOffDart(hit, spot)) CameraDecision.BULL_OFF else CameraDecision.REJECTED
        if (first != null && bindHiddenDart(hit, spot, first) != null) return CameraDecision.REVEALED
        val before = g.turnHits.size
        val continuous = autoRevision == revision
        if (continuous && earlier != null && first != null &&
            insertRevealedTip(g, hit, spot, first, earlier)) return CameraDecision.SCORED
        recordDart(hit, fromCamera = true, spot = spot, behind = null, byBot = false, firstSeenMillis = first,
            newImpactAfterClear = newImpactAfterClear && first != null && before == 0 && setup.input == InputMode.CAMERA)
        if (first != null && g.turnHits.size == before + 1) {
            if (before == 0) {
                frontTime = first
                autoRevision = revision
            } else if (before == 1 && continuous) {
                followingTime = first
                autoRevision = revision
            }
        }
        return if (g.turnHits.size > before) CameraDecision.SCORED else CameraDecision.REJECTED
    }

    private fun insertRevealedTip(g: DartGame<*>, hit: DartHit, spot: Point, first: Long,
                                  earlier: TrackerEvent.EarlierImpact): Boolean {
        if (setup.input != InputMode.CAMERA || g.isFinished || g.turnOver || g.currentPlayer.isBot ||
            g.dartsPerTurn != 3 || g.turnHits.size != 2 || trace.spotOf(0) != earlier.front ||
            trace.spotOf(1) != earlier.following || earlier.atMillis <= frontTime ||
            followingTime - earlier.atMillis < 350 || first <= followingTime || first - earlier.atMillis > 12000 ||
            hit != BoardGeometry.hitInPicture(spot) || hit == DartHit.MISS || staleContact(spot)) return false

        // One transaction, with a single save, beep and visit call. Replay the
        // third throw only if the real second throw left the visit open.
        val third = g.turnHits[1]
        if (!g.editDart(1, hit)) return false
        log.add(GameAction.Edit(1, hit))
        trace.moved(1, spot)
        if (!g.turnOver && !g.isFinished) {
            g.throwDart(third)
            log.add(GameAction.Throw(third))
            trace.landed(g.turnHits.size, DartTrace(earlier.following))
        }
        cameraReport.landed(g.turnHits, true, System.currentTimeMillis() - first, insertBeforeLast = true)
        message = "Dart 2 was hidden. Scored ${hit.label}."
        changed()
        scored(g, hit)
        return true
    }

    private fun staleContact(spot: Point) = System.currentTimeMillis() - lastTurnAt < STALE_MS &&
        lastTurnSpots.any { hypot(it.x - spot.x, it.y - spot.y) <= STALE_MM }

    internal fun resolveReveal(proposal: RevealedDart, asNew: Boolean): Boolean {
        val g = game ?: return false
        if (revealedDart !== proposal || revision != proposal.revision || setup.input != InputMode.CAMERA ||
            bullOff != null || g.isFinished || g.currentPlayer.isBot || trace.spotOf(proposal.slot) != proposal.spot ||
            proposal.slot !in g.turnHits.indices) return false
        if (!asNew) return editDart(proposal.slot, proposal.hit)
        if (g.turnOver || g.turnHits.size >= g.dartsPerTurn) return false
        trace.hideAgain(proposal.slot, proposal.front)
        // The player explicitly confirmed a separate throw, as in the score editor.
        val slot = g.turnHits.size
        if (!editDart(slot, proposal.hit)) {
            trace.revealed(proposal.slot, proposal.spot)
            return false
        }
        trace.moved(slot, proposal.spot)
        return true
    }

    fun throwDart(hit: DartHit, fromCamera: Boolean = false, spot: Point? = null, behind: Int? = null, byBot: Boolean = false, firstSeenMillis: Long? = null) {
        recordDart(hit, fromCamera, spot, behind, byBot, firstSeenMillis, newImpactAfterClear = false)
    }

    private fun recordDart(hit: DartHit, fromCamera: Boolean, spot: Point?, behind: Int?, byBot: Boolean,
                           firstSeenMillis: Long?, newImpactAfterClear: Boolean) {
        val g = game ?: return
        if (bullOff != null) { if (fromCamera) bullOffDart(hit, spot); return }
        if (g.isFinished) return
        if (!byBot) {
            if (g.currentPlayer.isBot) return
            // After a visit the next dart would hand over by itself; with a bot next in line it must not be thrown for it.
            if (g.turnOver && g.players.any { it.isBot }) {
                if (fromCamera) return
                advance()
                if (g.currentPlayer.isBot) return
            } else if (g.turnOver && !fromCamera) {
                // Keying the next score without pressing Next: hand over properly so the caller can speak for the new player.
                advance()
            }
        }
        if (fromCamera && g.turnOver) {
            // Only taking the darts out of the board (or NEXT) hands over; a dart seen before that is a repeat reading or a stray mark, not the next player's.
            message = if (turnEndedEarly) "${g.currentPlayer.name}: dart seen after the visit ended is not counted" else "Extra dart on the board is not counted \u2013 take the darts out for ${nextName(g)}"
            changed()
            return
        }
        if (fromCamera && spot != null && !byBot && !newImpactAfterClear) {
            if (staleContact(spot)) {
                // The camera lost a dart that was still in the board while the others came out and now sees it again: it belongs to the player who already threw it.
                onForget?.invoke(spot)
                message = "A dart from ${previousName(g)}'s turn is still in the board \u2013 not counted"
                changed()
                return
            }
        }
        if (fromCamera && !byBot && !claimCamera()) return
        val thrower = g.currentPlayer.name
        val outcome = g.throwDart(hit)
        cameraReport.landed(g.turnHits, fromCamera, firstSeenMillis?.let { System.currentTimeMillis() - it })
        log.add(GameAction.Throw(hit))
        trace.landed(g.turnHits.size, DartTrace(spot, behind))
        val source = if (fromCamera) "Camera: " else ""
        message = source + when (outcome) {
            Outcome.BUST -> "$thrower: ${hit.label} - NO SCORE"
            Outcome.NOT_IN -> "$thrower: ${hit.label} - not in yet"
            Outcome.LEG_WON -> if (setup.kind == GameKind.CHECKOUT_PRACTICE || setup.kind == GameKind.ONE_TWENTY_ONE) "$thrower checked out!" else "$thrower wins the leg!"
            Outcome.SET_WON -> "$thrower wins the set!"
            Outcome.GAME_WON -> "$thrower wins!"
            Outcome.NO_SCORE -> "$thrower: ${hit.label}"
            else -> "$thrower: ${hit.label}"
        }
        changed()
        if (fromCamera && !byBot && spot != null && behind == null)
            reviewFirstSeen = firstSeenMillis
        scored(g, hit)
    }

    internal fun canReviewScore(review: ScoreReview, automatic: Boolean, now: Long): Boolean {
        val g = game ?: return false
        if (reviewFirstSeen != review.firstSeenMillis || now - review.observedAt !in 0..1500 ||
            setup.input != InputMode.CAMERA || bullOff != null || g.isFinished || g.currentPlayer.isBot) return false
        val slot = g.turnHits.lastIndex
        if (!review.plausible() || g.turnHits.lastOrNull() != review.original || trace.spotOf(slot) != review.from ||
            trace.behindOf(slot) != null || trace.hasDartBehind(slot)) return false
        if (!automatic) return true
        // A normal third dart can update its visit call before the pull. Never
        // silently open a leg, trigger a bust or checkout, or change the turn.
        if (!review.automatic || review.videoFrames < 6 || setup.kind != GameKind.X01 ||
            g !is X01Game || g.lastOutcome != Outcome.SCORED || pullPending ||
            (g.turnOver && g.turnHits.size != g.dartsPerTurn)) return false
        val player = g.gameState.players[g.currentPlayerIndex]
        return player.turnStartIn && player.isIn && player.remaining + review.original.points - review.hit.points >= 2
    }

    internal fun applyScoreReview(review: ScoreReview, automatic: Boolean, now: Long): Boolean {
        if (!canReviewScore(review, automatic, now)) return false
        val slot = game!!.turnHits.lastIndex
        if (!editDart(slot, review.hit)) return false
        trace.moved(slot, review.to)
        if (automatic) reversibleReview = review
        message = "Dart ${slot + 1} corrected from ${review.original.label} to ${review.hit.label}"
        return true
    }

    /** Revert only our automatic edit. Ordinary undo would remove the throw. */
    internal fun restoreScore(review: ScoreReview): Boolean {
        if (reversibleReview != review) return false
        val g = game ?: return false
        val slot = g.turnHits.lastIndex
        if (g.isFinished || g.turnHits.lastOrNull() != review.hit || trace.spotOf(slot) != review.to) return false
        if (!editDart(slot, review.original)) return false
        trace.moved(slot, review.from)
        return true
    }

    private fun nextName(g: DartGame<*>): String = g.players[(g.currentPlayerIndex + 1) % g.players.size].name

    private fun previousName(g: DartGame<*>): String = g.players[(g.currentPlayerIndex - 1).mod(g.players.size)].name

    /** Where the darts of the visit that just ended sat in the board, and when it ended. */
    private var lastTurnSpots: List<Point> = emptyList()
    private var lastTurnAt = 0L

    fun undo() {
        val g = game ?: return
        if (bullOff != null) return
        turnEndedEarly = false
        val before = g.turnHits.size
        val reopensVisit = g.turnOver || before == 0
        val seenAt = if (before > 0) trace.spotOf(before - 1) else null
        val undone = g.undo()
        if (undone && before == 0) pullPending = false
        if (undone) cameraReport.undo(g.turnHits, crossedTurn = before == 0)
        if (undone && reopensVisit) cancelCall()
        if (undone && g.turnHits.size < before) seenAt?.let { onForget?.invoke(it) }
        message = if (undone) { log.add(GameAction.Undo); "Last dart removed" } else "Nothing to undo"
        trace.sync(g.turnHits.size)
        dismissedResult = false
        changed(forceHistory = undone)
    }

    /** The player to throw has finished (or leaves): hands over to the next one. Not while a bot is throwing. */
    fun nextPlayer() {
        if (bullOff != null || game?.currentPlayer?.isBot == true) return
        advance()
    }

    /** NEXT: the throw goes to the next player and the visit is closed (darts not thrown count as misses). */
    fun handOver() {
        val g = game ?: return
        if (bullOff != null || g.isFinished || g.currentPlayer.isBot) return
        onManualHandover?.invoke()
        advance()
    }

    /** PREVIOUS / BACK: at the start of a turn, returns to the previous player's darts so they can be corrected. */
    fun goBack() {
        val g = game ?: return
        if (bullOff != null || g.isFinished) return
        val previous = g.previousVisit()
        val refusal = when {
            g.turnHits.isNotEmpty() && !g.currentPlayer.isBot -> "Back only works before the first dart of a turn"
            previous == null -> "Already at the first turn"
            g.players[previous.first].isBot -> "The computer's turn cannot be changed"
            else -> null
        }
        if (refusal == null) previousPlayer() else { message = refusal; changed() }
    }

    /** Only rewind on save. A new dart arriving while the editor is open invalidates the shortcut. */
    fun correctPrevious(expectedRevision: Int, slot: Int, hit: DartHit?) {
        val g = game ?: return
        if (revision != expectedRevision || bullOff != null || g.isFinished || g.turnHits.isNotEmpty() || g.currentPlayer.isBot) return
        val (player, hits) = g.previousVisit() ?: return
        if (g.players[player].isBot || slot !in hits.indices || hits[slot] == hit) return
        previousPlayer()
        if (editDart(slot, hit) && g.turnOver && !g.isFinished) advance()
    }

    /** One step of the computer opponent: it throws its next dart, or hands over once its visit is over. */
    fun botStep() {
        val g = game ?: return
        if (g.isFinished || !g.currentPlayer.isBot) return
        if (g.turnOver) advance() else throwDart(DartBot.throwDart(g, g.currentPlayer.bot), byBot = true)
    }

    private fun advance() {
        val g = game ?: return
        if (g.isFinished) return
        if (!g.turnOver) {
            // A dart the camera never saw (it missed the board, bounced out or fell) was still thrown; without it the average and checkout counts would be wrong.
            while (!g.turnOver && g.turnHits.size < g.dartsPerTurn) { g.throwDart(DartHit.MISS); log.add(GameAction.Throw(DartHit.MISS)) }
            VisitCall.of(g, null)?.let { visitEnded(g, it) }
        }
        cameraReport.close(g.turnHits, setup.input == InputMode.CAMERA && !g.currentPlayer.isBot)
        g.endTurn()
        turnEndedEarly = false
        pullPending = false
        log.add(GameAction.NextTurn)
        trace.sync(0)
        message = "${g.currentPlayer.name} to throw"
        changed()
        turnStarted(g)
    }

    /** Goes back to the previous player's turn, keeping their darts so they can be corrected. */
    fun previousPlayer() {
        val g = game ?: return
        if (bullOff != null) return
        turnEndedEarly = false
        if (g.previousPlayer()) {
            pullPending = false
            cameraReport.back(g.turnHits)
            log.add(GameAction.Previous)
            trace.sync(0)
            trace.sync(g.turnHits.size)
            message = "Back to ${g.currentPlayer.name}"
            dismissedResult = false
        } else message = "Already at the first turn"
        changed()
    }

    /** Where on the board (mm) the camera saw dart [index] of the turn on screen, or null if it was not seen by the camera. */
    fun spotOf(index: Int): Point? = trace.spotOf(index)

    /**
     * Sets dart [index] of the turn on screen to [hit], deletes it ([hit] null), or adds it when it is the next empty slot.
     * Returns true if the scorecard changed. A hidden dart inherits the front dart's camera position.
     */
    fun editDart(index: Int, hit: DartHit?, moved: Boolean = false): Boolean {
        cancelScoreReview()
        val g = game ?: return false
        if (bullOff != null || g.currentPlayer.isBot || g.turnHits.getOrNull(index) == hit) return false
        val forget = if (hit == null && !trace.hasDartBehind(index)) trace.spotOf(index) else null
        val previousCall = completedCall(g)
        val adding = index == g.turnHits.size
        if (adding) {
            if (hit == null || g.turnOver || g.isFinished) return false
            g.throwDart(hit)
            log.add(GameAction.Throw(hit))
            trace.landed(g.turnHits.size, DartTrace(null))
        } else {
            if (!g.editDart(index, hit)) return false
            log.add(GameAction.Edit(index, hit))
            if (hit == null) trace.removed(index)
            trace.sync(g.turnHits.size)
        }
        cameraReport.edit(index, hit, g.turnHits, setup.input == InputMode.CAMERA, moved)
        message = when {
            hit == null -> "Dart ${index + 1} removed"
            else -> "${g.currentPlayer.name}: dart ${index + 1} is ${hit.label}"
        }
        dismissedResult = false
        changed(forceHistory = true)
        scored(g, if (adding) hit else null, previousCall)
        forget?.let { onForget?.invoke(it) }
        return true
    }

    /** Takes the player at [index] out of the game for good (their darts and score go with them); if it was their turn the next player is up. */
    fun removePlayer(index: Int) {
        val g = game ?: return
        if (bullOff != null) return
        val name = g.players.getOrNull(index)?.name ?: return
        val wasCurrent = g.currentPlayerIndex == index
        if (!g.removePlayer(index)) return
        cameraReport = CameraReport().also { it.restore(g.turnHits) }
        log.add(GameAction.Remove(index))
        if (wasCurrent) turnEndedEarly = false
        trace.sync(g.turnHits.size)
        message = if (wasCurrent) "$name removed \u2013 ${g.currentPlayer.name} to throw" else "$name removed"
        dismissedResult = false
        changed()
    }

    /** A hand moved the dart the camera saw at [from] to [to] (board mm): it keeps its place in the turn and takes the score of its new spot, unless the player corrected it. */
    fun dartMoved(from: Point, hit: DartHit, to: Point) {
        val g = game ?: return
        bullOff?.let {
            if (bullOffWait && hypot(to.x, to.y).isFinite() && from.x.isFinite() && from.y.isFinite()) {
                bullOff = it.moved(from.x, from.y, Toss(hit, to.x, to.y))
            }
            return
        }
        val index = (0 until g.turnHits.size).filter { trace.spotOf(it) != null }.minByOrNull { hypot(trace.spotOf(it)!!.x - from.x, trace.spotOf(it)!!.y - from.y) } ?: return
        val spot = trace.spotOf(index)!!
        if (hypot(spot.x - from.x, spot.y - from.y) > 12.0 || g.turnHits[index] != com.opendarts.geometry.BoardGeometry.hitInPicture(spot)) return
        editDart(index, hit, moved = true)
        trace.moved(index, to)
    }

    /** The next empty slot [slot] holds a dart that landed behind dart [front]: it scores the same, and the pair is remembered. */
    fun dartBehind(slot: Int, front: Int) {
        val g = game ?: return
        if (bullOff != null) return
        if (g.currentPlayer.isBot) return
        val hit = g.turnHits.getOrNull(front) ?: return
        if (slot != g.turnHits.size || g.turnOver || g.isFinished) return
        g.throwDart(hit)
        log.add(GameAction.Throw(hit))
        trace.landed(g.turnHits.size, DartTrace(null, behind = front))
        cameraReport.edit(slot, hit, g.turnHits, setup.input == InputMode.CAMERA)
        message = "${g.currentPlayer.name}: dart ${slot + 1} is ${hit.label}, behind dart ${front + 1}"
        dismissedResult = false
        changed()
        scored(g, hit)
    }

    /** Called when the camera sees the board cleared: hands over only if the current player actually threw. */
    fun dartsPulled() {
        pullPending = false
        val g = game ?: return
        bullOff?.let {
            bullOffWait = false
            if (it.winner != null) bullOffStart(forget = false)
            return
        }
        if (!g.isFinished && g.turnHits.isNotEmpty()) {
            lastTurnSpots = (0 until g.turnHits.size).mapNotNull { trace.spotOf(it) }
            lastTurnAt = System.currentTimeMillis()
            nextPlayer()
        }
    }
}

private const val STALE_MS = 5_000L
private const val STALE_MM = 4.0
