package com.opendarts.ui.camera

import com.opendarts.geometry.Point
import com.opendarts.session.CameraReport
import com.opendarts.vision.TrackerEvent
import com.opendarts.vision.ml.ColorFrame
import com.opendarts.vision.ml.DartNet
import com.opendarts.vision.ml.FrameDetections
import com.opendarts.vision.ml.MlDartTracker
import com.opendarts.vision.ml.MlTrackerConfig
import com.opendarts.vision.ml.RememberedDart
import com.opendarts.vision.ml.TwoPassDetector

/** An independent detector and tracker for the same camera looks. Never sends events to the game. */
internal class DetectorComparison(
    net: DartNet, config: MlTrackerConfig, zoom: Boolean, far: Boolean,
) {
    private val detector = TwoPassDetector(net, zoomPass = zoom, farPass = far)
    private var corners: List<Point>? = null
    private val tracker = MlDartTracker(::detect, config)

    private fun detect(frame: ColorFrame, hint: List<Point>?): FrameDetections {
        val found = detector.detect(frame, hint, forceFresh = tracker.wantsFreshLook)
        return corners?.let(found::withCorners) ?: found
    }

    fun clearBoard() {
        detector.reset()
        tracker.markBoardEmpty()
    }

    fun rescan() {
        detector.reset()
        tracker.rescan()
    }

    fun resume(earlier: List<RememberedDart>?, adopt: Int) {
        if (earlier != null) tracker.remember(earlier) else tracker.adopt(adopt)
    }

    fun compare(frame: ColorFrame, now: Long, calibration: List<Point>?, live: List<TrackerEvent>): ComparisonLook {
        corners = calibration
        val candidate = tracker.process(frame, now)
        fun observations(events: List<TrackerEvent>) = events.filterIsInstance<TrackerEvent.DartLanded>().map {
            CameraReport.Observation(it.hit, it.firstSeenMillis?.let { start -> (now - start).coerceAtLeast(0) })
        }
        return ComparisonLook(observations(live), observations(candidate))
    }
}

data class ComparisonLook(
    val standard: List<CameraReport.Observation>,
    val candidate: List<CameraReport.Observation>,
)
