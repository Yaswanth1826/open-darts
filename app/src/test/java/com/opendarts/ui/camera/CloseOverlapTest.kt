package com.opendarts.ui.camera

import com.opendarts.geometry.BoardGeometry
import com.opendarts.geometry.Point
import com.opendarts.vision.TrackerEvent
import com.opendarts.vision.ml.*
import org.junit.Assert.*
import org.junit.Test

class CloseOverlapTest {
    private val scale = 640 * TwoPassDetector.FLAT_SCALE
    private fun pixel(p: Point) = Point(320 + scale*p.x, 320 - scale*p.y)
    private val corners = BoardGeometry.MODEL_CALIBRATION_POINTS.map(::pixel)
    private val seven = Point(-69.83, -129.97)
    private val backSeven = Point(-75.34, -126.87)
    private val five = Point(-56.74, 143.57)
    private val backFive = Point(-61.06, 143.69)
    private val miss = Point(-60.62, 163.02)

    // Two separately removable strips in the unreflected board coordinates.
    private inner class Visit(val front: Point, val other: Point? = null, val mirror: Boolean = false) {
        var now = 0L
        var estimate: ShaftContact.Estimate? = null
        var order: TrackerEvent.EarlierImpact? = null
        val video = VideoArrival({ _, _ -> estimate }, null, { null })
        lateinit var found: FrameDetections
        val tracker: MlDartTracker = MlDartTracker({ _, _ ->
            video.read(found, remembered(), mirror, now)
        }, MlTrackerConfig.VERIFIED)
        private fun remembered() = tracker.remembered()
        fun frame(old: Boolean, added: Boolean): ColorFrame {
            val bytes = ByteArray(640*640*3)
            val p = pixel(front)
            for (dy in -8..8) for (dx in -44..8) {
                if (!(old && dx in -7..6 || added && dx in -44..-12)) continue
                val x = p.x.toInt() + dx
                val i = ((p.y.toInt()+dy)*640 + if (mirror) 639-x else x)*3
                bytes.fill(-1, i, i+3)
            }
            return ColorFrame(640, 640, bytes)
        }
        val single = frame(true, false)
        val both = frame(true, true)
        val revealed = frame(false, true)
        val empty = frame(false, false)

        fun look(image: ColorFrame, tip: Point, strength: Float = .89f, fresh: Boolean = true,
                 elapsed: Long = 350, companion: Point? = other): List<TrackerEvent> {
            now += elapsed
            val tips = listOfNotNull(tip, companion)
            found = FrameDetections(corners, tips.map(::pixel), tips.map { strength },
                fresh = fresh, aligned = image, reflected = mirror)
            val events = tracker.process(image, now)
            val landed = events.filterIsInstance<TrackerEvent.DartLanded>()
            order = video.finish(now, !tracker.handInWay && !tracker.cameraMoved,
                tracker.hasPendingDart, landed.map { it.board })
            return events
        }

        init {
            tracker.remember(listOfNotNull(front, other).map { RememberedDart(it, false) })
            repeat(5) { assertTrue(look(single, front).isEmpty()) }
        }

        fun overlap(p: Point, tip: Double, shaft: Double) {
            estimate = ShaftContact.Estimate(p, tip, shaft, 15.0, -1.0, 0.0)
            assertTrue(look(both, front).isEmpty())
            estimate = null
        }
    }

    @Test fun exposedFiveAfterAlignmentLossRequiresTwoNewViewsAndKeepsTheMiss() {
        for (mirror in listOf(false, true)) {
            val v = Visit(five, miss, mirror)
            v.overlap(Point(-60.425, 143.382), 4.636, 1.521)
            assertTrue(v.look(v.revealed, backFive).isEmpty())
            assertTrue(v.video.pending)
            v.video.reset()
            v.tracker.interruptVideo()
            assertTrue(v.look(v.revealed, backFive).isEmpty())
            assertTrue(v.look(v.revealed, backFive, fresh = false).isEmpty())
            assertTrue(v.look(v.revealed, backFive).isEmpty())
            val first = v.now
            val event = v.look(v.revealed, backFive).single() as TrackerEvent.DartLanded
            assertEquals("S5", event.hit.toString())
            assertEquals(first, event.firstSeenMillis)
            assertNull(v.order)
            repeat(6) { assertTrue(v.look(v.revealed, backFive).isEmpty()) }
            assertEquals(listOf(five, miss), v.tracker.remembered().take(2).map { it.board })
            assertEquals(3, v.tracker.darts)
        }
    }

    @Test fun sevenBehindSevenPrecedesTheNextVisibleThrow() {
        val v = Visit(seven)
        v.overlap(Point(-75.758, -124.012), 8.277, 3.533)
        val whenHidden = v.now
        val third = Point(-66.19, -101.84)
        val hits = List(3) { v.look(v.both, seven, companion = third) }.flatten()
        val visible = hits.single() as TrackerEvent.DartLanded
        assertTrue(v.look(v.revealed, backSeven, companion = third).isEmpty())
        val exposed = v.look(v.revealed, backSeven, companion = third).single() as TrackerEvent.DartLanded
        assertEquals("S7", exposed.hit.toString())
        assertEquals(TrackerEvent.EarlierImpact(seven, visible.board, whenHidden), v.order)
        repeat(5) { assertTrue(v.look(v.revealed, backSeven, companion = third).isEmpty()) }
    }

    @Test fun displacementAloneCannotScoreAndARealRevealLeavesRoomForTheThird() {
        val v = Visit(seven)
        repeat(4) { assertTrue(v.look(v.revealed, backSeven).isEmpty()) }
        assertTrue(v.look(v.single, seven).isEmpty())
        v.overlap(Point(-75.758, -124.012), 8.277, 3.533)
        repeat(3) { assertTrue(v.look(v.both, backSeven).isEmpty()) } // front still present
        repeat(3) { assertTrue(v.look(v.empty, backSeven).isEmpty()) } // second shaft gone
        repeat(3) { assertTrue(v.look(v.revealed, backSeven, strength = .6f).isEmpty()) }
        assertTrue(v.look(v.revealed, backSeven).isEmpty())
        assertTrue(v.look(v.revealed, backSeven).single() is TrackerEvent.DartLanded)
        repeat(6) { assertTrue(v.look(v.revealed, backSeven).isEmpty()) }
        assertEquals(2, v.tracker.darts)
        val last = List(4) { v.look(v.revealed, backSeven, companion = Point(0.0, 55.0)) }.flatten()
        assertEquals("S20", (last.single() as TrackerEvent.DartLanded).hit.toString())
    }

    @Test fun expiredIgnoredOrRetiredShaftCannotFollowTheNextPlayer() {
        for (reason in listOf("expired", "ignored", "next", "reset")) {
            val v = Visit(five)
            v.overlap(backFive, 6.0, 2.0)
            when (reason) {
                "expired" -> v.now += 13000
                "ignored" -> v.tracker.ignoreAt(five)
                "next" -> v.tracker.manualHandover()
                "reset" -> v.video.reset(clearDarts = true)
            }
            repeat(4) { assertTrue(v.look(v.revealed, backFive).isEmpty()) }
        }
    }
}
