package com.opendarts.vision.ml

import com.opendarts.geometry.BoardGeometry
import com.opendarts.geometry.Point
import com.opendarts.vision.GrayFrame
import kotlin.math.*
import kotlin.test.*

class BoardFlowTest {
    private val corners = BoardGeometry.MODEL_CALIBRATION_POINTS.map { Point(400 + it.x*1.6, 320 - it.y*1.6) }
    private fun frame(deg: Int = 0, hand: Boolean = false): GrayFrame {
        val angle = deg * PI / 180
        return GrayFrame(400, 320, ByteArray(400*320) {
            val x = it % 400 + .5 - 200 - deg*2.0
            val y = it / 400 + .5 - 160
            val u = x*cos(angle) + y*sin(angle)
            val v = y*cos(angle) - x*sin(angle)
            if (hand && x < 0 && y > 0) 0 else
                (120 + 65*sin(u*.29)*cos(v*.23) + 35*cos(u*.09 + v*.05) + 30*sin(v*.13)).toInt().coerceIn(0,255).toByte()
        })
    }

    @Test fun followsRollAndPanAgainstOriginalAnchorAndRejectsOcclusion() {
        val flow = BoardFlow(frame(), corners)
        for (deg in (0..8) + (7 downTo 0)) {
            val pose = assertNotNull(flow.track(frame(deg)))
            val angle = deg*PI/180
            corners.forEachIndexed { i, p ->
                val x = p.x - 400
                val y = p.y - 320
                assertEquals(400 + deg*4 + x*cos(angle) - y*sin(angle), pose.corners[i].x, 1.0)
                assertEquals(320 + y*cos(angle) + x*sin(angle), pose.corners[i].y, 1.0)
            }
        }
        assertNull(flow.track(frame(hand = true)))
        assertNull(flow.track(GrayFrame(200, 200, ByteArray(40000))))
        assertNotNull(flow.track(frame()))
    }

    @Test fun cachedReferenceIsIdenticalDuringMotionLossAndRecovery() {
        val anchor = frame()
        val previous = BoardFlow(anchor, corners)
        val cached = BoardFlow(anchor, corners, cacheReference = true)
        val sequence = (0..8).map { frame(it) } + listOf(frame(7, hand = true), frame(6), frame(5))
        for (next in sequence) {
            val a = previous.track(next)
            val b = cached.track(next)
            assertEquals(a?.corners, b?.corners)
            assertEquals(a?.shift, b?.shift)
            assertEquals(a?.error, b?.error)
            assertContentEquals(a?.view, b?.view)
        }
    }

    @Test fun texturelessSceneCannotSupplyAPose() {
        val blank = GrayFrame(400, 320, ByteArray(400*320))
        assertNull(BoardFlow(blank, corners).track(blank))
    }
}
