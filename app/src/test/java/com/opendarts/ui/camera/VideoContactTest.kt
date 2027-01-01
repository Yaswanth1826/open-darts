package com.opendarts.ui.camera

import com.opendarts.geometry.BoardGeometry
import com.opendarts.geometry.Point
import com.opendarts.vision.GrayFrame
import com.opendarts.vision.TrackerEvent
import com.opendarts.vision.ml.*
import org.junit.Assert.*
import org.junit.Test

class VideoContactTest {
    private val scale = 640 * TwoPassDetector.FLAT_SCALE
    private fun pixel(p: Point) = Point(320 + scale*p.x, 320 - scale*p.y)
    private val corners = BoardGeometry.MODEL_CALIBRATION_POINTS.map(::pixel)
    private val empty = ColorFrame(640, 640, ByteArray(640*640*3))
    private fun mark(x: Int, y: Int, width: Int, height: Int): ColorFrame {
        val rgb = empty.rgb.copyOf()
        for (row in y until y+height) {
            val i = (row*640+x)*3
            rgb.fill(-1, i, i+width*3)
        }
        return ColorFrame(640, 640, rgb)
    }

    @Test fun airborneSevenCannotPrecedeTheSettledThree() {
        val air = Point(-35.47, -65.12)
        val three = Point(1.41, -71.47)
        var image = empty
        var marks = emptyList<Point>()
        val tracker = MlDartTracker({ _, _ ->
            FrameDetections(corners, marks, marks.map { .88f }, aligned = image)
        }, MlTrackerConfig.VERIFIED)
        repeat(5) { tracker.process(empty, it*300L) }
        val later = GrayFrame(320,320,ByteArray(320*320))
        val flight = later.pixels.copyOf()
        for (y in 200..210) flight.fill(-1, y*320+120, y*320+138)
        tracker.settledOnVideo = { stablePatch(GrayFrame(320,320,flight), later, it) }
        image = mark(250,400,30,22)
        marks = listOf(pixel(air))
        assertTrue(tracker.process(image, 1500).isEmpty())
        assertTrue(tracker.hasPendingDart)
        tracker.settledOnVideo = { stablePatch(later, later, it) }
        image = mark(304,410,24,17)
        marks = listOf(pixel(three))
        val hits = List(5) { tracker.process(image, 1912+350L*it) }.flatten()
        assertEquals("S3", (hits.single() as TrackerEvent.DartLanded).hit.toString())
        assertEquals(1, tracker.darts)
    }

    @Test fun isolatedFlightNeedsAgreementOnTwoFramesEvenWithAnOlderHiddenTip() {
        val old = Point(-70.15, -68.21)
        val visible = Point(-7.72, -82.01)
        val raw = Point(75.53, -28.59)
        val six = Point(76.5, -2.0)
        var answer = listOf(six)
        var angle = Point(54.5, 6.3)
        var support = 11.0
        fun shaft(crop: ShaftContact.Crop): ShaftContact.Estimate {
            val transformed = Point(angle.y-(640-159-crop.x-crop.y)/scale, (crop.x-crop.y)/scale-angle.x)
            return ShaftContact.Estimate(transformed, support, 3.5, 20.0, 1.0, 0.0)
        }
        val video = VideoArrival({ _, _ -> null }, null, ::shaft)
        video.reversedTips = { _, _ -> answer }
        val compact = mark(423,318,9,44)
        fun check() = CompactContact.review(ByteArray(640*640),
            ByteArray(640*640) { compact.rgb[it*3] }, raw, emptyList(), FloatArray(51200), FloatArray(51200),
            ::shaft, { answer })
        assertEquals(six, check())
        answer = listOf(six, raw)
        assertNull(check())
        answer = listOf(six)
        support = 3.0
        assertNull(check())
        support = 11.0
        angle = raw
        assertNull(check())
        angle = Point(54.5, 6.3)
        var time = 0L
        lateinit var tracker: MlDartTracker
        tracker = MlDartTracker({ frame, _ ->
            val points = if (frame === empty) listOf(visible) else listOf(visible, raw)
            video.read(FrameDetections(corners, points.map(::pixel), points.map { .83f }, aligned = frame),
                tracker.remembered(), false, time)
        }, MlTrackerConfig.VERIFIED)
        tracker.remember(listOf(old,visible).map { RememberedDart(it, false) })
        fun step(frame: ColorFrame): List<TrackerEvent> {
            time += 350
            val events = tracker.process(frame,time)
            video.finish(time,true,tracker.hasPendingDart,events.filterIsInstance<TrackerEvent.DartLanded>().map { it.board })
            return events
        }
        repeat(6) { assertTrue(step(empty).isEmpty()) }
        assertTrue(step(compact).isEmpty())
        val hit = step(compact).single() as TrackerEvent.DartLanded
        assertEquals("S6", hit.hit.toString())
        assertEquals(six, hit.board)
        repeat(5) { assertTrue(step(compact).isEmpty()) }
        assertEquals(3, tracker.darts)
    }

    @Test fun reversedViewMapsBackToTheOriginalBoardOnBothSides() {
        val net = object : DartNet {
            override val inputSize = 640
            override fun run(image: ColorFrame): List<Detection> {
                assertEquals(11, image.rgb[0].toInt())
                assertEquals(22, image.rgb[2].toInt())
                return listOf(Detection(0,.63f,.3,.49), Detection(0,.45f,.1,.2), Detection(1,.9f,.3,.4))
            }
        }
        val image = ColorFrame(640,640,empty.rgb.copyOf().apply {
            this[size-640*3] = 11
            this[size-640*3+2] = 22
        })
        val detector = TwoPassDetector(net)
        for (mirror in listOf(false, true)) {
            val p = detector.reversedTips(image,mirror).single()
            assertEquals((if (mirror) 128 else -128)/scale, p.x, .001)
            assertEquals(-6.4/scale, p.y, .001)
        }
        assertEquals(2, detector.spent.runs)
    }
}
