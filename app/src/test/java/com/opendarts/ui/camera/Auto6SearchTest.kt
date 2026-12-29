package com.opendarts.ui.camera

import com.opendarts.geometry.BoardGeometry
import com.opendarts.geometry.Point
import com.opendarts.vision.TrackerEvent
import com.opendarts.vision.ml.MlDartTracker
import com.opendarts.vision.ml.MlTrackerConfig
import com.opendarts.vision.ml.RememberedDart
import com.opendarts.vision.ml.ColorFrame
import com.opendarts.vision.ml.FrameDetections
import com.opendarts.vision.ml.TwoPassDetector
import org.junit.Assert.*
import org.junit.Test

class Auto6SearchTest {
    private val scale = TwoPassDetector.FLAT_SCALE * 640
    private val corners = BoardGeometry.MODEL_CALIBRATION_POINTS.map { Point(320+scale*it.x, 320-scale*it.y) }
    private val contact = Point(0.0, 55.0)
    private val blank = ColorFrame(640, 640, ByteArray(640*640*3))

    private fun hit(mirror: Boolean = false): ColorFrame {
        val rgb = blank.rgb.copyOf()
        // The aligned view supplied by the detector is always reflected
        // back into physical board coordinates before temporal processing.
        val start = if (mirror) 259 else 260
        for (y in 235..249) rgb.fill(-1, (y*640 + start)*3, (y*640 + start+50)*3)
        return ColorFrame(640, 640, rgb)
    }

    private fun frame(view: ColorFrame, fresh: Boolean = true) =
        FrameDetections(corners, emptyList(), aligned = view, fresh = fresh)

    @Test fun noPersonalMarksRecoverAfterTwoFreshLocalViewsOnEitherSide() {
        for (mirror in listOf(false, true)) {
            var calls = 0
            val video = VideoArrival({ _, _ -> error("Full-board inference should be unnecessary") }, null, {
                calls++
                assertTrue(320-it.x in 40..120)
                ShaftContact.Estimate(contact, 11.0, 4.0, 18.0, if (mirror) 1.0 else -1.0, 0.0)
            }).apply { motionSearch = true }
            video.read(frame(blank), emptyList(), mirror, 0)
            video.finish(0, true, false, emptyList())
            assertNull(video.read(frame(hit(mirror)), emptyList(), mirror, 300).temporal)
            assertTrue(video.pending)
            video.finish(300, true, false, emptyList())
            assertEquals(contact, video.read(frame(hit(mirror)), emptyList(), mirror, 600).temporal?.board)
            assertEquals(2, calls)
        }
    }

    @Test fun interruptedOrReflectedSequenceCannotReuseAnUnconfirmedContact() {
        for (reset in 0..2) {
            val video = VideoArrival({ _, _ -> null }, null, {
                ShaftContact.Estimate(contact, 11.0, 4.0, 18.0, -1.0, 0.0)
            }).apply { motionSearch = true }
            video.read(frame(blank), emptyList(), false, 0)
            video.finish(0, true, false, emptyList())
            video.read(frame(hit()), emptyList(), false, 300)
            assertTrue(video.pending)
            video.finish(300, reset != 0, false, emptyList())
            assertNull(video.read(frame(hit(), reset != 1), emptyList(), reset == 2, 600).temporal)
            assertFalse(video.pending)
        }
    }

    @Test fun exposureShiftAndIdleViewsRunNeitherNetwork() {
        val video = VideoArrival({ _, _ -> error("No full scan") }, null, { error("No crop") })
            .apply { motionSearch = true }
        video.read(frame(blank), emptyList(), false, 0)
        video.finish(0, true, false, emptyList())
        video.read(frame(blank), emptyList(), false, 300)
        val bright = ColorFrame(640, 640, ByteArray(640*640*3) { 90 })
        assertNull(video.read(frame(bright), emptyList(), false, 600).temporal)
        assertFalse(video.pending)
    }

    @Test fun smallRegistrationErrorDoesNotTriggerNetworkCalls() {
        val video = VideoArrival({ _, _ -> error("No full pass") }, null, { error("No crop") })
            .apply { motionSearch = true }
        fun stripes(dx: Int) = ColorFrame(640, 640, ByteArray(640*640*3) {
            if (((it/3 + dx) % 40) < 20) 100 else 0
        })
        video.read(frame(stripes(0)), emptyList(), false, 0)
        video.finish(0, true, false, emptyList())
        assertNull(video.read(frame(stripes(2)), emptyList(), false, 300).temporal)
        assertFalse(video.pending)
    }

    @Test fun wrongEndOfShaftNeedsAFullBoardCheck() {
        var full = 0
        val video = VideoArrival({ _, _ -> full++; null }, null, {
            ShaftContact.Estimate(contact, 11.0, 4.0, 18.0, 1.0, 0.0)
        }).apply { motionSearch = true }
        video.read(frame(blank), emptyList(), false, 0)
        video.finish(0, true, false, emptyList())
        assertNull(video.read(frame(hit()), emptyList(), false, 300).temporal)
        assertFalse(video.pending)
        assertEquals(1, full)
    }

    @Test fun neighbouringDartNeedsTwoSupportedSightingsWhenContactItselfIsHidden() {
        val old = Point(42.5, 81.8)
        val new = Point(50.3, 89.4)
        fun pixel(p: Point) = Point(320+scale*p.x, 320-scale*p.y)
        var marks = listOf(pixel(old))
        var now = 0L
        val video = VideoArrival({ _, _ -> null }, null, {
            ShaftContact.Estimate(new, 10.0, 5.0, 18.0, -1.0, 0.0)
        }).apply { motionSearch = true }
        lateinit var tracker: MlDartTracker
        tracker = MlDartTracker({ view, _ ->
            video.read(FrameDetections(corners, marks, marks.map { .85f }, aligned = view),
                tracker.remembered(), false, now)
        }, MlTrackerConfig.AUTO5)
        tracker.remember(listOf(RememberedDart(old, false)))
        fun look(view: ColorFrame): List<TrackerEvent> {
            now += 300
            val events = tracker.process(view, now)
            video.finish(now, true, tracker.hasPendingDart, events.filterIsInstance<TrackerEvent.DartLanded>().map { it.board })
            return events
        }
        repeat(4) { assertTrue(look(blank).isEmpty()) }
        val rgb = blank.rgb.copyOf()
        // The contact is at x=391. Keep all changed 8-pixel blocks outside
        // the 40-pixel tip window but inside the 64-pixel shaft corridor.
        for (row in 184..204) rgb.fill(-1, (row*640 + 320)*3, (row*640 + 336)*3)
        val after = ColorFrame(640, 640, rgb)
        marks = listOf(pixel(old), pixel(new))
        assertTrue(look(after).isEmpty())
        assertEquals("T18", (look(after).single() as TrackerEvent.DartLanded).hit.toString())
        repeat(3) { assertTrue(look(after).isEmpty()) }
        assertEquals(2, tracker.darts)
    }

    @Test fun reflectedCropPreservesTimeChannelsAndMapsContactAndDirectionBack() {
        val values = FloatArray(160*160*2) { it.toFloat() }
        val crop = ShaftContact.Crop(272, 64, values)
        val flipped = ShaftContact.reflect(crop, FloatArray(values.size))
        assertEquals(318f, flipped.pair[0], 0f)
        assertEquals(319f, flipped.pair[1], 0f)
        assertArrayEquals(values, ShaftContact.reflect(flipped, FloatArray(values.size)).pair, 0f)
        val estimate = ShaftContact.Estimate(Point((272+111-320)/scale, 55.0), 9.0, 5.0, 22.0, 1.0, 0.0)
        val actual = ShaftContact.unreflect(crop, estimate)
        assertEquals(contact.x, actual.board.x, 1e-8)
        assertEquals(contact.y, actual.board.y, 1e-8)
        assertEquals(-1.0, actual.axisX, 0.0)
    }
}
