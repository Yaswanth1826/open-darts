package com.opendarts.ui.camera

import com.opendarts.geometry.BoardGeometry
import com.opendarts.geometry.Point
import com.opendarts.vision.ml.ColorFrame
import com.opendarts.vision.ml.DartClass
import com.opendarts.vision.ml.Detection
import com.opendarts.vision.ml.FrameDetections
import com.opendarts.vision.ml.TwoPassDetector
import org.junit.Assert.*
import org.junit.Test

class Auto7SearchTest {
    private val scale = TwoPassDetector.FLAT_SCALE * 640
    private val corners = BoardGeometry.MODEL_CALIBRATION_POINTS.map { Point(320+scale*it.x, 320-scale*it.y) }
    private val contact = Point(0.0, 55.0)
    private val blank = ColorFrame(640, 640, ByteArray(640*640*3))
    private fun image(right: Boolean = false): ColorFrame {
        val rgb = blank.rgb.copyOf()
        val left = if (right) 330 else 260
        for (row in 234..250) rgb.fill(-1, (row*640 + left)*3, (row*640 + left+50)*3)
        return ColorFrame(640, 640, rgb)
    }

    private fun frame(view: ColorFrame) = FrameDetections(corners, emptyList(), aligned = view)

    private fun detector(estimate: ShaftContact.Estimate?): VideoArrival {
        val video = VideoArrival({ _, _ -> null }, null, { estimate })
        video.motionSearch = true
        video.targeted = true
        video.read(frame(blank), emptyList(), false, 0)
        video.finish(0, true, false, emptyList())
        return video
    }

    @Test fun weakHintRequiresFreshAgreementAndLocalChange() {
        val hit = ShaftContact.Estimate(contact, 4.0, 1.0, 16.0, -1.0, 0.0)
        for ((view, expected) in listOf(blank to false, image(true) to false, image() to true)) {
            val video = detector(hit)
            val hints = listOf(contact)
            assertNull(video.read(frame(view), emptyList(), false, 300, false, hints).temporal)
            video.finish(300, true, false, emptyList())
            val second = video.read(frame(view), emptyList(), false, 600, false, hints)
            assertTrue(second.darts.isEmpty())
            if (!expected) assertNull(second.temporal)
            else assertEquals(contact, second.temporal?.board)
        }
    }

    @Test fun absentOrContradictorySecondHintCannotConfirm() {
        val hit = ShaftContact.Estimate(contact, 4.0, 1.0, 16.0, -1.0, 0.0)
        for (hints in listOf(emptyList(), listOf(Point(60.0, 30.0)), listOf(contact, Point(90.0, 30.0)))) {
            val video = detector(hit)
            video.read(frame(image()), emptyList(), false, 300, false, listOf(contact))
            assertTrue(video.pending)
            video.finish(300, true, false, emptyList())
            assertNull(video.read(frame(image()), emptyList(), false, 600, false, hints).temporal)
        }
    }

    @Test fun onlyWeakPersonalTipsCanAimACropAndTheyFollowTheCameraSide() {
        val video = detector(null)
        val marks = listOf(Detection(DartClass.DART, .14f, .4, .45),
            Detection(DartClass.DART, .35f, .1, .2), Detection(DartClass.DART, .08f, .2, .3),
            Detection(DartClass.CAL_FIRST, .22f, .5, .5))
        val flat = TwoPassDetector.FlatObservation(blank, DoubleArray(9), false, marks)
        val p = video.weakHints(flat).single()
        val reverse = video.weakHints(flat.copy(mirrored = true)).single()
        assertEquals(64/scale, reverse.x, .00001)
        assertEquals(-p.x, reverse.x, .00001)
        assertEquals(p.y, reverse.y, .00001)
        video.targeted = false
        assertTrue(video.weakHints(flat).isEmpty())
    }

    @Test fun smallPatchOfBlurCannotUpgradeAWeakTip() {
        val video = detector(ShaftContact.Estimate(contact, 4.0, 1.0, 16.0, -1.0, 0.0))
        val rgb = blank.rgb.copyOf()
        for (row in 237..244) rgb.fill(-1, (row*640+262)*3, (row*640+306)*3)
        val thin = frame(ColorFrame(640, 640, rgb))
        repeat(3) { i ->
            val t = (i+1)*300L
            assertNull(video.read(thin, emptyList(), false, t, false, listOf(contact)).temporal)
            assertFalse(video.pending)
            video.finish(t, true, false, emptyList())
        }
    }

    @Test fun remoteWeakMarkAllowsOnlyDoubleCheckedWireReview() {
        val new = Point(-11.0, 115.0)
        val contact = Point(-21.0, 115.0)
        val other = Point(80.0, -65.0)
        val pixel = { p: Point -> Point(320+scale*p.x, 320-scale*p.y) }
        val rgb = blank.rgb.copyOf()
        for (row in 150..164) rgb.fill(-1, (row*640+296)*3, (row*640+348)*3)
        val image = ColorFrame(640,640,rgb)
        for (agree in listOf(false, true)) {
            var calls = 0
            val video = VideoArrival({ _, _ -> null }, null, { crop ->
                val estimate = ShaftContact.Estimate(contact, 11.0, 4.0, 16.0, 1.0, 0.0)
                if (calls++ == 0) estimate else if (agree) ShaftContact.unreflect(crop, estimate) else null
            }).apply { targeted = true; motionSearch = true }
            video.read(frame(blank), emptyList(), false, 0)
            video.finish(0, true, false, emptyList())
            val found = FrameDetections(corners, listOf(pixel(new), pixel(other)), listOf(.86f, .52f), aligned = image)
            val reviewed = video.read(found, emptyList(), false, 300)
            assertEquals(2, calls)
            assertEquals(agree, reviewed.advice?.remote == true)
            assertNull(reviewed.temporal)
            assertEquals(found.darts, reviewed.darts)
        }
    }

    @Test fun centeredCropUsesExactPixelsAndClipsAtBoardEdges() {
        val input = ByteArray(640*640) { (it % 640).toByte() }
        val buffer = FloatArray(160*160*2)
        val crop = ShaftContact.centered(input, ByteArray(input.size), Point(5/scale, 1/scale), buffer)
        assertEquals(245, crop.x)
        assertEquals(239, crop.y)
        assertEquals(245f/255, crop.pair[0], 0f)
        assertEquals(0f, crop.pair[1], 0f)
        val edge = ShaftContact.centered(input, input, Point(240.0, 240.0), buffer)
        assertEquals(480, edge.x)
        assertEquals(0, edge.y)
    }
}
