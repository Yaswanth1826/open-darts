package com.opendarts.ui.camera

import com.opendarts.geometry.BoardGeometry
import com.opendarts.geometry.Point
import com.opendarts.vision.TrackerEvent
import com.opendarts.vision.ml.*
import org.junit.Assert.*
import org.junit.Test

class VideoArrivalTest {
    private val point = Point(0.0, 55.0)
    private val scale = 640 * TwoPassDetector.FLAT_SCALE
    private fun pixel(p: Point) = Point(320 + p.x*scale, 320 - p.y*scale)
    private val corners = BoardGeometry.MODEL_CALIBRATION_POINTS.map(::pixel)
    private val blank = ColorFrame(640, 640, ByteArray(640*640*3))
    private fun changed(mirrored: Boolean = false): ColorFrame {
        val bytes = blank.rgb.copyOf()
        for (row in 228..254) for (col in 350..378) {
            val i = (row*640 + if (mirrored) 639-col else col)*3
            bytes.fill(-1, i, i+3)
        }
        return ColorFrame(640, 640, bytes)
    }

    private fun found(image: ColorFrame, marks: List<Point> = emptyList()) =
        FrameDetections(corners, marks.map(::pixel), aligned = image)

    @Test fun noPersonalTipScoresOnceThenPersistsUntilRemoved() {
        for (mirrored in listOf(false, true)) {
            var runs = 0
            val video = VideoArrival({ before, after ->
                runs++
                assertEquals(0, before[240*640 + 365].toInt())
                assertEquals(-1, after[240*640 + 365].toInt())
                ShaftContact.Estimate(point, 10.0, 4.0, 14.0, 1.0, 0.0)
            }, null)
            var now = 0L
            lateinit var tracker: MlDartTracker
            tracker = MlDartTracker({ frame, _ ->
                video.read(found(frame), tracker.remembered(), mirrored, now)
            }, MlTrackerConfig.EXPERIMENTAL.copy(auto3 = true, videoRecovery = true))
            fun advance(frame: ColorFrame): List<TrackerEvent.DartLanded> {
                now += 350
                val events = tracker.process(frame, now)
                val landed = events.filterIsInstance<TrackerEvent.DartLanded>()
                video.finish(now, !tracker.handInWay && events.none { it is TrackerEvent.DartsRemoved },
                    tracker.hasPendingDart, landed.map { it.board })
                return landed
            }
            repeat(4) { assertTrue(advance(blank).isEmpty()) }
            val dart = changed(mirrored)
            assertTrue(advance(dart).isEmpty())
            assertTrue(video.pending)
            val first = now
            val hit = advance(dart).single()
            assertEquals("S20", hit.hit.toString())
            assertEquals(first, hit.firstSeenMillis)
            repeat(20) { assertTrue(advance(dart).isEmpty()) }
            assertEquals(1, tracker.darts)
            assertEquals(2, runs)
            repeat(18) { assertTrue(advance(blank).isEmpty()) }
            assertEquals(0, tracker.darts)
        }
    }

    @Test fun personalAndMissingOldDartsAndMotionBlockRecovery() {
        var runs = 0
        val video = VideoArrival({ _, _ ->
            runs++
            ShaftContact.Estimate(point, 10.0, 4.0, 13.0, 1.0, 0.0)
        }, null)
        video.read(found(blank), emptyList(), false, 1000)
        video.finish(1000, true, false, emptyList())
        val changed = changed()
        video.read(found(changed, listOf(point)), emptyList(), false, 1250)
        video.read(found(changed), listOf(RememberedDart(point, false)), false, 1400)
        assertEquals(0, runs)
        video.read(found(changed), emptyList(), false, 1500)
        assertTrue(video.pending)
        video.finish(1500, false, false, emptyList())
        assertNull(video.read(found(changed), emptyList(), false, 1800).temporal)
        assertFalse(video.pending)
        assertEquals(1, runs)
    }

    @Test fun lateralChangeCannotValidateAnUnrelatedShaft() {
        val video = VideoArrival({ _, _ ->
            ShaftContact.Estimate(point, 11.0, 5.0, 13.0, 0.0, 1.0)
        }, null)
        video.read(found(blank), emptyList(), false, 1000)
        video.finish(1000, true, false, emptyList())
        video.read(found(changed()), emptyList(), false, 1500)
        assertFalse(video.pending)
    }

    @Test fun smallWireShiftDoesNotStartAFullSearchButANewImpactStillDoes() {
        fun wire(offset: Int, impact: Boolean = false): ColorFrame {
            val image = if (impact) changed() else ColorFrame(640, 640, blank.rgb.copyOf())
            for (row in 100..500) {
                val i = (row * 640 + 200 + offset) * 3
                image.rgb.fill(-1, i, i + 6 * 3)
            }
            return image
        }
        var searches = 0
        var confirmations = 0
        val hit = ShaftContact.Estimate(point, 10.0, 4.0, 14.0, 1.0, 0.0)
        val video = VideoArrival({ _, _ -> searches++; hit }, null, { confirmations++; hit })
        video.read(found(wire(0)), emptyList(), false, 1000)
        video.finish(1000, true, false, emptyList())
        video.read(found(wire(2)), emptyList(), false, 1200)
        assertEquals(0, searches)
        assertFalse(video.pending)
        video.finish(1200, true, false, emptyList())
        val dart = wire(0, impact = true)
        video.read(found(dart), emptyList(), false, 1400)
        assertEquals(1, searches)
        assertTrue(video.pending)
        video.finish(1400, true, false, emptyList())
        assertNotNull(video.read(found(dart), emptyList(), false, 1600).temporal)
        assertEquals(1, searches)
        assertEquals(1, confirmations)
    }

    @Test fun fullBoardDecoderRequiresSpatiallySeparatedShaftSources() {
        val output = FloatArray(160*160*6)
        val tip = (60*160 + 80)*6
        output[tip] = 3f
        val shaft = tip + 6*5 + 3
        output[shaft] = 3f
        output[shaft+1] = -.5f
        val result = requireNotNull(ShaftContact.fullBoard(output))
        assertEquals(20.0, result.axisLength, 1e-6)
        assertEquals(1.5 / scale, result.board.x, 1e-6)
        assertEquals(78.5 / scale, result.board.y, 1e-6)
    }
}
