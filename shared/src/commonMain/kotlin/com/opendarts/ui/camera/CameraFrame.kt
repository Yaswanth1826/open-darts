package com.opendarts.ui.camera

import com.opendarts.vision.GrayFrame
import com.opendarts.vision.ml.ColorFrame

/** One camera frame. The grey and colour images are only built when asked for, and only while the camera still holds the frame. */
class CameraFrame(grey: () -> GrayFrame, private val colour: () -> ColorFrame) {
    val gray: GrayFrame by lazy(grey)
    fun color(): ColorFrame = colour()
}