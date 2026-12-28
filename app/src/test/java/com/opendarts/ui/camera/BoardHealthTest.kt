package com.opendarts.ui.camera

import com.opendarts.game.model.DartHit
import com.opendarts.geometry.BoardGeometry
import com.opendarts.geometry.Homography
import com.opendarts.geometry.Point
import com.opendarts.vision.TrackerEvent
import com.opendarts.vision.ml.ColorFrame
import com.opendarts.vision.ml.DartNet
import com.opendarts.vision.ml.Detection
import com.opendarts.vision.ml.MlTrackerConfig
import org.junit.Assert.*
import org.junit.Test

class BoardHealthTest {
    private val fit = Homography.fromMatrix(doubleArrayOf(1.0, 0.0, 250.0, 0.0, -1.0, 250.0, 0.0, 0.0, 1.0))

    @Test fun warningsRequireRepeatedEvidenceAndResetWhenTheHandBlocksTheBoard() {
        val health = BoardHealth()
        fun sample(level: Int, mm: Double = 0.0) = health.check(fit, 500, 500, mm) { _, _ -> level }
        repeat(2) { assertNull(sample(20)) }
        assertTrue(sample(20)!!.contains("dark"))
        assertNull(sample(100))
        repeat(2) { assertNull(sample(230)) }
        assertTrue(sample(230)!!.contains("bright"))
        repeat(2) { assertNull(sample(100, 8.0)) }
        assertNull(health.check(null, 500, 500, 8.0) { _, _ -> error("no board") })
        repeat(2) { assertNull(sample(100, 8.0)) }
        assertTrue(sample(100, 8.0)!!.contains("calibration"))
        assertNull(sample(100))
    }

    @Test fun comparisonKeepsCandidateScoresSeparateAndDoesNotRepeatStationaryDarts() {
        val net = object : DartNet {
            override val inputSize = 128
            override fun run(image: ColorFrame) = listOf(Detection(0, 0.99f, 0.5, 0.5))
        }
        val test = DetectorComparison(net, MlTrackerConfig.EXPERIMENTAL, zoom = false, far = false)
        val frame = ColorFrame(500, 500, ByteArray(500 * 500 * 3))
        val corners = BoardGeometry.MODEL_CALIBRATION_POINTS.map(fit::apply)
        val live = TrackerEvent.DartLanded(DartHit.single(20), Point(0.0, 120.0), Point(250.0, 130.0), 800L)
        val results = (0..5).map { test.compare(frame, 1000L + it * 500L, corners, if (it == 0) listOf(live) else emptyList()) }
        assertEquals(DartHit.single(20), results.flatMap { it.standard }.single().hit)
        assertEquals(200L, results.first().standard.single().confirmationMs)
        assertEquals(DartHit.INNER_BULL, results.flatMap { it.candidate }.single().hit)
    }
}
