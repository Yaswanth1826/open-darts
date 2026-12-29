package com.opendarts.ui.camera

import com.opendarts.geometry.BoardGeometry
import com.opendarts.geometry.Point
import com.opendarts.vision.TrackerEvent
import com.opendarts.vision.ml.*
import org.junit.Assert.*
import org.junit.Test

class Auto5FusionTest {
    private val scale = TwoPassDetector.FLAT_SCALE * 640
    private fun pixel(p: Point) = Point(320 + scale*p.x, 320 - scale*p.y)
    private val corners = BoardGeometry.MODEL_CALIBRATION_POINTS.map(::pixel)
    private val blank = ColorFrame(640, 640, ByteArray(640*640*3))

    private inner class Trial(var contact: Point, var personal: Point, val strength: Float = .87f) {
        var crops = 0
        var now = 0L
        var marks = emptyList<Point>()
        val video = VideoArrival({ _, _ -> error("No full search for a clear proposal") }, null, {
            crops++
            ShaftContact.Estimate(contact, 10.0, 4.0, 15.0, 1.0, 0.0)
        })
        lateinit var tracker: MlDartTracker
        init {
            tracker = MlDartTracker({ frame, _ ->
                val found = FrameDetections(corners, marks.map(::pixel), marks.map { strength }, aligned = frame)
                video.read(found, tracker.remembered(), false, now)
            }, MlTrackerConfig.AUTO5)
            repeat(4) { look(blank) }
        }
        fun look(image: ColorFrame): List<TrackerEvent.DartLanded> {
            now += 300
            val result = tracker.process(image, now).filterIsInstance<TrackerEvent.DartLanded>()
            video.finish(now, !tracker.handInWay, tracker.hasPendingDart, result.map { it.board })
            return result
        }
        fun land(): ColorFrame {
            marks = listOf(personal)
            val p = pixel(contact)
            val rgb = blank.rgb.copyOf()
            for (row in p.y.toInt()-7..p.y.toInt()+7) {
                val i = (row*640 + p.x.toInt() + 5)*3
                rgb.fill(-1, i, i+156)
            }
            return ColorFrame(640,640,rgb)
        }
    }

    @Test fun twoMatchingShaftReadsMoveTheScoreWithoutCountingTheBarrelAgain() {
        val game = Trial(Point(-21.0, 115.0), Point(-11.0, 115.0))
        val image = game.land()
        assertTrue(game.look(image).isEmpty())
        assertEquals("S5", game.look(image).single().hit.toString())
        assertEquals(2, game.crops)
        val memory = game.tracker.remembered()
        assertNotNull(memory.single().personal)
        game.tracker.remember(memory)
        repeat(8) { assertTrue(game.look(image).isEmpty()) }
        assertEquals(1, game.tracker.darts)
        assertEquals(2, game.crops)
    }

    @Test fun conflictingSecondReadKeepsPersonal() {
        val game = Trial(Point(-21.0, 115.0), Point(-11.0, 115.0))
        val image = game.land()
        assertTrue(game.look(image).isEmpty())
        game.contact = game.personal
        assertEquals("S20", game.look(image).single().hit.toString())
    }

    @Test fun smallShaftOffsetCannotFlipACorrectTwentyToFive() {
        val game = Trial(Point(-19.3, 106.0), Point(-14.1, 107.4))
        assertEquals("S20", game.look(game.land()).single().hit.toString())
        assertEquals(1, game.crops)
    }

    @Test fun independentAgreementAcceleratesIsolatedWeakContact() {
        val game = Trial(Point(0.0, 55.0), Point(.3, 55.0), .62f)
        assertEquals("S20", game.look(game.land()).single().hit.toString())
        assertEquals(1, game.crops)
    }

    @Test fun clearStrongSingleSkipsBothShaftModels() {
        val game = Trial(Point(0.0, 130.0), Point(0.0, 130.0))
        assertEquals("S20", game.look(game.land()).single().hit.toString())
        assertEquals(0, game.crops)
    }
}
