package com.opendarts.vision.ml

import kotlin.test.*

class VideoActivityTest {
    @Test fun retainsFirstChangeWhileInferenceIsBusyAndClearsOnCut() {
        val activity = VideoActivity()
        val board = ByteArray(96*96) { 40 }
        assertNull(activity.observe(board, 1000))
        val brighter = ByteArray(board.size) { 85 }
        assertNull(activity.observe(brighter, 1080))
        val dart = brighter.copyOf().apply { fill(-1, 200, 218) }
        assertEquals(1160L, activity.observe(dart, 1160))
        assertEquals(1160L, activity.observe(dart, 1480))
        assertNull(activity.observe(dart, 2000))
        activity.reset()
        assertNull(activity.observe(board, 2080))
    }
}
