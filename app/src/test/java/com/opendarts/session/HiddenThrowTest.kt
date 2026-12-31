package com.opendarts.session

import com.opendarts.game.engine.GameLog
import com.opendarts.game.engine.Outcome
import com.opendarts.game.model.DartHit
import com.opendarts.game.x01.InOut
import com.opendarts.game.x01.X01Config
import com.opendarts.game.x01.X01Game
import com.opendarts.geometry.BoardGeometry
import com.opendarts.geometry.Point
import com.opendarts.ui.camera.ShaftContact
import com.opendarts.ui.camera.VideoArrival
import com.opendarts.vision.TrackerEvent
import com.opendarts.vision.ml.ColorFrame
import com.opendarts.vision.ml.FrameDetections
import com.opendarts.vision.ml.MlDartTracker
import com.opendarts.vision.ml.MlTrackerConfig
import com.opendarts.vision.ml.RememberedDart
import com.opendarts.vision.ml.TwoPassDetector
import org.junit.Assert.*
import org.junit.Test

class HiddenThrowTest {
    private val front = Point(-82.52, -57.38)
    private val hidden = Point(-52.15, -30.88)
    private val later = Point(-67.32, -106.81)
    private val estimate = Point(-29.55, -19.22)
    private val scale = 640 * TwoPassDetector.FLAT_SCALE
    private fun pixel(p: Point) = Point(320 + scale*p.x, 320 - scale*p.y)
    private fun hit(p: Point) = BoardGeometry.hitInPicture(p)
    private val corners = BoardGeometry.MODEL_CALIBRATION_POINTS.map(::pixel)
    private val still = ColorFrame(640, 640, ByteArray(640*640*3))
    private val changed = ColorFrame(640, 640, still.rgb.copyOf().also { bytes ->
        for (row in 335..360) bytes.fill(105, (row*640+261)*3, (row*640+299)*3)
    })

    private fun order(reveal: Point = hidden, visible: Point = later, last: ColorFrame = changed,
                      time: Long = 8000, reset: Boolean = false, shift: Double = 0.0,
                      axis: Point = Point(.93, -.367)): TrackerEvent.EarlierImpact? {
        val video = VideoArrival({ _, _ -> ShaftContact.Estimate(estimate, 7.25, 4.46, 25.54, axis.x, axis.y) },
            null, { null })
        fun look(image: ColorFrame, now: Long, known: List<Point>, seen: List<Point>, landed: Point? = null,
                 offset: Double = 0.0): TrackerEvent.EarlierImpact? {
            val found = FrameDetections(corners.map { Point(it.x + offset, it.y) },
                seen.map(::pixel).map { Point(it.x + offset, it.y) }, seen.map { .89f }, aligned = image)
            val read = video.read(found, known.map { RememberedDart(it, false) }, false, now)
            assertNull(read.temporal)
            assertFalse(video.pending)
            return video.finish(now, true, false, listOfNotNull(landed))
        }
        val old = listOf(front)
        assertNull(look(still, 1500, old, old))
        assertNull(look(changed, 2000, old, old))
        val pair = listOf(front, later)
        assertNull(look(changed, 3650, old, pair, later))
        video.reset(clearDarts = reset) // retrieval may interrupt alignment
        return look(last, time, pair, listOf(visible, reveal), reveal, shift)
    }

    @Test fun weakShaftNeverSuppliesAScoreOrReordersAnUnrelatedImpact() {
        assertNull(order(reveal = Point(0.0, 100.0)))
        assertNull(order(reveal = Point(-70.0, -35.0)))
        assertNull(order(last = still))
        assertNull(order(visible = front))
        assertNull(order(reset = true))
        assertNull(order(time = 15000))
        assertNull(order(shift = 8.0))
        assertNull(order(axis = Point(-.93, .367)))
        assertEquals(TrackerEvent.EarlierImpact(front, later, 2000), order())
    }

    private fun start(config: X01Config = X01Config(), saver: GameSaver? = null) = GameSession().also {
        if (saver != null) it.attach(saver)
        it.start(GameSetup(x01 = config, playerNames = listOf("Ann", "Bo"), input = InputMode.CAMERA))
        it.acceptAutoTip(hit(front), front, 1000)
        it.acceptAutoTip(hit(later), later, 3650)
    }

    @Test fun correctedOrderSurvivesSavingAndOneAutomaticHandover() {
        var saved: Pair<GameSetup, GameLog>? = null
        val saver = object : GameSaver {
            override fun save(setup: GameSetup, log: GameLog) { saved = setup to GameLog.decode(log.encode())!! }
            override fun load() = saved
            override fun clear() { saved = null }
        }
        val s = start(saver = saver)
        val g = s.game as X01Game
        val calls = mutableListOf<String>()
        val sounds = mutableListOf<DartHit>()
        s.onVisit = { calls += it }
        s.onDart = { sounds += it }
        assertEquals(GameSession.CameraDecision.SCORED, s.acceptAutoTip(hit(hidden), hidden, 7900, earlier = order()))
        assertEquals(listOf("T16", "S16", "S7"), g.turnHits.map { it.toString() })
        assertEquals(430, g.gameState.players[0].remaining)
        assertEquals(listOf(front, hidden, later), (0..2).map(s::spotOf))
        assertEquals(1, calls.size)
        assertEquals(listOf(hit(hidden)), sounds)
        assertEquals(3, s.cameraReport.totals().detected)
        assertEquals(0, s.cameraReport.totals().changed)
        val resumed = GameSession().apply { attach(saver) }
        assertEquals(g.turnHits, resumed.game!!.turnHits)
        assertEquals(g.gameState, (resumed.game as X01Game).gameState)
        s.cameraDartsRemoved(whileEditing = true)
        assertEquals(0, g.currentPlayerIndex)
        s.finishCameraEdit()
        s.finishCameraEdit()
        s.dartsPulled()
        assertEquals(1, g.currentPlayerIndex)
        assertTrue(g.turnHits.isEmpty())
        assertEquals(GameSession.CameraDecision.REJECTED, s.acceptAutoTip(hit(hidden), hidden, 9300))
        assertEquals(GameSession.CameraDecision.SCORED, s.acceptAutoTip(hit(hidden), hidden, 9700, true))
        assertEquals(listOf(hit(hidden)), g.turnHits)
    }

    @Test fun aRevealedCheckoutOrBustVoidsTheLaterThrow() {
        for (out in listOf(InOut.STRAIGHT, InOut.DOUBLE)) {
            val s = start(X01Config(startingScore = 64, outMode = out))
            val g = s.game as X01Game
            assertFalse(g.turnOver)
            assertEquals(GameSession.CameraDecision.SCORED, s.acceptAutoTip(hit(hidden), hidden, 7900, earlier = order()))
            assertEquals(listOf(hit(front), hit(hidden)), g.turnHits)
            assertEquals(if (out == InOut.STRAIGHT) Outcome.GAME_WON else Outcome.BUST, g.lastOutcome)
            assertEquals(2, s.cameraReport.totals().detected)
            assertEquals(0, s.cameraReport.totals().changed)
            s.dartsPulled()
            assertEquals(if (out == InOut.STRAIGHT) 0 else 1, g.currentPlayerIndex)
        }
    }

    @Test fun correctionAndUnrelatedTimestampsAlwaysWinOverTheHint() {
        val s = start()
        s.editDart(1, DartHit.MISS)
        s.acceptAutoTip(hit(hidden), hidden, 7900, earlier = order())
        assertEquals(listOf(hit(front), DartHit.MISS, hit(hidden)), s.game!!.turnHits)
        val other = start()
        other.acceptAutoTip(hit(hidden), hidden, 7900, earlier = order()!!.copy(atMillis = 3800))
        assertEquals(listOf(hit(front), hit(later), hit(hidden)), other.game!!.turnHits)
    }

    @Test fun partialRetrievalAcrossAlignmentLossKeepsThePlayerUntilTheLastDartLeaves() {
        val s = GameSession().apply { start(GameSetup(playerNames = listOf("Ann", "Bo"))) }
        val game = s.game as X01Game
        var marks = emptyList<Point>()
        val tracker = MlDartTracker({ view, _ ->
            FrameDetections(corners, marks.map(::pixel), aligned = view)
        }, MlTrackerConfig.VERIFIED)
        val pair = listOf(front, later)
        var time = 0L
        var pulls = 0
        fun look(image: ColorFrame) {
            time += 300
            for (event in tracker.process(image, time)) {
                if (event is TrackerEvent.DartLanded) {
                    s.acceptAutoTip(event.hit, event.board, event.firstSeenMillis, event.newImpactAfterClear)
                    continue
                }
                assertEquals(TrackerEvent.DartsRemoved(0), event)
                pulls++
                s.cameraDartsRemoved()
                s.dartsPulled()
            }
        }
        fun board(points: List<Point>): ColorFrame {
            val pixels = still.rgb.copyOf()
            for (p in points.map(::pixel)) for (y in p.y.toInt()-5..p.y.toInt()+5) {
                val i = (640*y + p.x.toInt()) * 3
                pixels.fill(120, i, i+120)
            }
            return ColorFrame(640, 640, pixels)
        }
        repeat(5) { look(still) }
        for (n in 1..2) {
            marks = pair.take(n)
            val occupied = board(marks)
            repeat(5) { look(occupied) }
        }
        assertEquals(pair.map(::hit), game.turnHits)
        // The detector loses both tips, but one dart is still in the image.
        marks = emptyList()
        tracker.interruptVideo()
        val partial = board(listOf(later))
        repeat(15) { look(partial) }
        assertEquals(0, pulls)
        assertEquals(0, game.currentPlayerIndex)
        repeat(6) { look(still) }
        assertEquals(1, pulls)
        assertEquals(1, game.currentPlayerIndex)
        assertEquals(3, game.gameState.players[0].totalDarts)
        assertTrue(game.turnHits.isEmpty())
        marks = listOf(front)
        val repeated = board(marks)
        repeat(6) { look(repeated) }
        assertEquals(listOf(hit(front)), game.turnHits)
        assertEquals(1, game.currentPlayerIndex)
    }
}
