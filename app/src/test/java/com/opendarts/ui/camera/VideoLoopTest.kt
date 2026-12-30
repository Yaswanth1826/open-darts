package com.opendarts.ui.camera

import com.opendarts.vision.GrayFrame
import com.opendarts.vision.ml.ColorFrame
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class VideoLoopTest {
    @Test fun lostAlignmentForcesANewMeasurement() {
        val loop = VideoLoop()
        val pixels = ByteArray(400*320)
        kotlin.random.Random(71).nextBytes(pixels)
        val grey = GrayFrame(400, 320, pixels)
        val corners = com.opendarts.geometry.BoardGeometry.MODEL_CALIBRATION_POINTS.map {
            com.opendarts.geometry.Point(400 + it.x*1.6, 320 - it.y*1.6)
        }
        val anchor = VideoLoop.Sample(1000, grey, null, null, 1, 0)
        loop.measured(anchor, com.opendarts.vision.ml.BoardLook(corners, .9, com.opendarts.vision.ml.BoardLook.State.TRACKING))
        val closed = CountDownLatch(1)
        var sample: VideoLoop.Sample? = null
        loop.offer(CameraFrame({ GrayFrame(800, 640, ByteArray(800*640)) },
            { ColorFrame(800, 640, ByteArray(800*640*3)) }), 1100, false) { s, _ -> sample = s }
        loop.close { closed.countDown() }
        assertTrue(closed.await(2, TimeUnit.SECONDS))
        assertTrue(requireNotNull(sample).interrupted)
        assertTrue(requireNotNull(sample).lostAlignment)
        assertNull(sample?.tickGapMs)
        assertNull(sample?.pose)
    }

    @Test fun skippedColourConversionDoesNotHideAGapOrLeaveVideoBusy() {
        val loop = VideoLoop(fast = true)
        val closed = CountDownLatch(1)
        val grey = { GrayFrame(32, 32, ByteArray(1024)) }
        val invalid = CameraFrame(grey, { error("frame already closed") })
        var delivered: VideoLoop.Sample? = null
        try {
            for (time in listOf(1000L, 1650L)) {
                assertThrows(IllegalStateException::class.java) {
                    loop.offer(invalid, time, false) { _, _ -> fail("invalid frame dispatched") }
                }
            }
            loop.offer(CameraFrame(grey, { ColorFrame(32, 32, ByteArray(3072)) }), 1750, false) { sample, _ ->
                delivered = sample
            }
        } finally {
            loop.close { closed.countDown() }
        }
        assertTrue(closed.await(2, TimeUnit.SECONDS))
        val next = requireNotNull(delivered)
        assertEquals(650L, next.tickGapMs)
        assertFalse(next.lostAlignment)
        assertTrue(next.interrupted)
    }

    @Test fun busyScorerDoesNotBlockVideoOrQueueAnOldFrame() {
        val loop = VideoLoop()
        val entered = CountDownLatch(1)
        val finish = CountDownLatch(1)
        val closed = CountDownLatch(1)
        var reads = 0
        var conversions = 0
        val frames = mutableListOf<Long>()
        fun offer(now: Long) {
            val camera = CameraFrame({
                reads++
                GrayFrame(32, 32, ByteArray(1024))
            }, {
                conversions++
                ColorFrame(32, 32, ByteArray(3072))
            })
            loop.offer(camera, now, false) { sample, _ ->
                frames += sample.time
                entered.countDown()
                finish.await(3, TimeUnit.SECONDS)
            }
        }
        try {
            offer(1000)
            assertTrue(entered.await(2, TimeUnit.SECONDS))
            repeat(5) { offer(1100L + it*100) }
            assertEquals(6, reads)
            assertEquals(1, conversions)
        } finally {
            loop.close { closed.countDown() }
            finish.countDown()
        }
        assertTrue(closed.await(2, TimeUnit.SECONDS))
        assertEquals(listOf(1000L), frames)
    }
}
