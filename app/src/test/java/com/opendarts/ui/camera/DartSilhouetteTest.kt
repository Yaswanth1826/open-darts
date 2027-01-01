package com.opendarts.ui.camera

import com.opendarts.geometry.BoardGeometry
import com.opendarts.geometry.Point
import com.opendarts.vision.TrackerEvent
import com.opendarts.vision.ml.*
import kotlin.math.hypot
import org.junit.Assert.*
import org.junit.Test

class DartSilhouetteTest {
    private val scale = TwoPassDetector.FLAT_SCALE * 640
    private fun pixel(p: Point) = Point(320 + scale*p.x, 320 - scale*p.y)
    private val corners = BoardGeometry.MODEL_CALIBRATION_POINTS.map(::pixel)
    private val blank = ColorFrame(640, 640, ByteArray(640*640*3))

    // A slim barrel, stem and wide flight, painted on a flat board without any phone images.
    private fun dart(tip: Point, back: Point, flight: Boolean = true, base: ColorFrame = blank): ColorFrame {
        val a = pixel(tip)
        val b = pixel(back)
        val length = hypot(b.x-a.x, b.y-a.y)
        val ux = (b.x-a.x)/length
        val uy = (b.y-a.y)/length
        val rgb = base.rgb.copyOf()
        for (y in 0 until 640) for (x in 0 until 640) {
            val along = (x-a.x)*ux + (y-a.y)*uy
            if (along !in 0.0..length) continue
            val radius = if (flight && length-along < 40) 19.0 else 3.5
            if (kotlin.math.abs((x-a.x)*uy - (y-a.y)*ux) > radius) continue
            val i = (y*640 + x)*3
            rgb.fill(-1, i, i+3)
        }
        return ColorFrame(640,640,rgb)
    }

    private inner class Visit(old: List<Point>, val video: VideoArrival) {
        var time = 0L
        var readings = emptyList<Pair<Point,Float>>()
        lateinit var tracker: MlDartTracker
        val scores = mutableListOf<String>()

        init {
            tracker = MlDartTracker({ frame, _ ->
                val found = FrameDetections(corners, readings.map { pixel(it.first) }, readings.map { it.second },
                    aligned = frame)
                video.read(found, tracker.remembered(), false, time)
            }, MlTrackerConfig.VERIFIED)
            tracker.remember(old.map { RememberedDart(it, false) })
            repeat(4) { look(blank, old.map { it to .9f }) }
        }

        fun look(image: ColorFrame, marks: List<Pair<Point, Float>>) {
            readings = marks
            time += 400
            val hits = tracker.process(image, time).filterIsInstance<TrackerEvent.DartLanded>()
            scores += hits.map { it.hit.toString() }
            video.finish(time, !tracker.handInWay && !tracker.cameraMoved, tracker.hasPendingDart, hits.map { it.board })
        }
    }

    private val existing = Point(29.65, -22.05)
    private val tip = Point(35.87, -14.80)
    private val body = Point(6.53, -62.41)
    private val tail = Point(-21.0, -107.0)

    @Test fun weakMarksInEitherOrderOnOneShaftLeaveRoomForTheThirdThrow() {
        val image = dart(tip, tail)
        val video = VideoArrival({ _, _ -> null }, null, { null })
        video.reversedTips = { _, _ -> listOf(tip, existing) }
        val game = Visit(listOf(existing), video)
        game.look(image, listOf(tip to .62f, body to .58f, existing to .51f))
        val settled = Point(tip.x, tip.y - .2)
        game.look(image, listOf(body to .62f, settled to .57f, existing to .08f))
        assertEquals(listOf("S10"), game.scores)
        assertNull("A verified tip must still support a hidden dart", game.tracker.remembered().last().personal)
        val third = Point(51.7, -108.7)
        repeat(3) { game.look(image, listOf(existing to .9f, tip to .9f, third to .9f)) }
        assertEquals(listOf("S10","S17"), game.scores)
    }

    @Test fun repeatedBarrelStaysOutUntilANewImpactAtThatPosition() {
        val image = dart(tip, tail)
        val video = VideoArrival({ _, _ -> null }, null, { null })
        video.reversedTips = { _, _ -> listOf(tip) }
        val game = Visit(emptyList(), video)
        val marks = listOf(tip to .62f, body to .61f)
        repeat(8) { game.look(image, marks) }
        assertEquals(listOf("S10"), game.scores)
        val second = dart(body, Point(-88.0, -42.0), base = image)
        repeat(3) { game.look(second, marks) }
        assertEquals(listOf("S10", "S3"), game.scores)
    }

    @Test fun twoIndependentTipsAndUncertainViewsKeepBothReadings() {
        for (other in listOf(listOf(tip, body), listOf(body), emptyList())) {
            val image = dart(tip, tail)
            val video = VideoArrival({ _, _ -> null }, null, { null })
            video.reversedTips = { _, _ -> other }
            val game = Visit(emptyList(), video)
            repeat(3) { game.look(image, listOf(tip to .62f, body to .58f)) }
            assertEquals(listOf("S10","S3"), game.scores)
        }
    }

    @Test fun noFlightOrTwoStrongMarksNeverJustifyDroppingAReading() {
        for (strong in listOf(true,false)) {
            val video = VideoArrival({ _, _ -> null }, null, { null })
            video.reversedTips = { _, _ -> error("No second pass for this pair") }
            val image = dart(tip, tail, flight = strong)
            val game = Visit(emptyList(), video)
            val score = if (strong) .9f else .62f
            repeat(3) { game.look(image, listOf(tip to score, body to score)) }
            assertEquals(listOf("S10","S3"), game.scores)
        }
    }

    private val earlier = listOf(Point(40.0, -25.1), Point(17.8, -45.7))
    private val flight = ShaftContact.Estimate(Point(-77.13,92.85),8.17,4.39,18.0,.88,.48)
    private val opposite = ShaftContact.Estimate(Point(-4.3,24.0),7.6,2.96,15.0,-.63,-.78)

    @Test fun reversedFlightCheckFollowsTheCameraSideAndRequiresOpposingEvidence() {
        val image = dart(opposite.board, flight.board)
        fun grey(mirror: Boolean) = ByteArray(640*640) { i ->
            image.rgb[3 * if (mirror) i/640*640+639-i%640 else i]
        }
        fun reflect(hit: ShaftContact.Estimate) =
            hit.copy(board = Point(-hit.board.x, hit.board.y), axisX = -hit.axisX)
        val mirrored = DartSilhouette(ByteArray(640*640), grey(true))
        assertTrue(mirrored.isFlight(reflect(flight), true) { reflect(opposite) })
        assertFalse(mirrored.isFlight(reflect(flight), false) { error("Correct orientation") })
        val ordinary = DartSilhouette(grey(false), grey(false))
        assertFalse(ordinary.isFlight(flight, false) { error("Static image") })
    }

    @Test fun reversedFlightCannotFillLastSlotBeforeTheRealTipIsUncovered() {
        val video = VideoArrival({ _, _ -> flight }, null, { c ->
            if (c.x < 180) flight else opposite
        })
        val game = Visit(earlier, video)
        val image = dart(opposite.board, flight.board)
        repeat(3) { game.look(image, earlier.map { it to .9f }) }
        assertTrue(game.scores.toString(), game.scores.isEmpty())
        val exposed = Point(1.8,18.4)
        val revealed = dart(exposed, flight.board)
        repeat(3) { game.look(revealed, listOf(exposed to .89f)) }
        assertEquals(listOf("S20"), game.scores)
    }

    @Test fun aRealShaftRecoveryStillCountsWhenTheOtherEndIsUnconvincing() {
        for (other in listOf(null, opposite.copy(shaft = .1), opposite.copy(axisX = .63, axisY = .78))) {
            val video = VideoArrival({ _, _ -> flight }, null, { c ->
                if (c.x < 180) flight else other
            })
            val game = Visit(earlier, video)
            val image = dart(opposite.board, flight.board)
            repeat(3) { game.look(image, earlier.map { it to .9f }) }
            assertEquals(listOf("S12"), game.scores)
        }
    }
}
