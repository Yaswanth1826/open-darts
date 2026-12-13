package com.opendarts.ui.camera

import com.opendarts.geometry.Homography
import com.opendarts.geometry.Point
import com.opendarts.vision.GrayFrame
import com.opendarts.vision.ml.ColorFrame

/**
 * Saves camera frames so misread darts can be studied and used to tune or train detection (a developer feature).
 * Each capture is a raw picture (exactly what the detector saw) and an annotated copy showing the board fit and the darts.
 */
interface DebugCapture {
    fun save(frame: GrayFrame, label: String, fit: Homography?, darts: List<Point>, color: ColorFrame? = null, onSaved: (String) -> Unit = {})

    fun release()
}
