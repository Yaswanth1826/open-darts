package com.opendarts.ui.camera

import com.opendarts.vision.GrayFrame
import com.opendarts.vision.ml.ColorFrame
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class VideoLoopTest {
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
