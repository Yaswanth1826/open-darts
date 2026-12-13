package com.opendarts.ui.camera

// UNVERIFIED: iOS native cannot be compiled on Windows, so nothing in iosMain has been built yet.

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/** STUB: no camera permission flow on iOS yet; the camera is not offered while [com.opendarts.platform.Platform.hasCamera] is false. */
@Composable
actual fun CameraPermissionGate(modifier: Modifier, content: @Composable () -> Unit) {
    Box(modifier) { content() }
}

/** STUB: an empty box. The real one is an AVCaptureSession preview feeding greyscale frames (Swift bridge, see HANDOFF.md). */
@Composable
actual fun CameraView(modifier: Modifier, zoom: Float, onZoomRange: (min: Float, max: Float) -> Unit, onFrame: ((CameraFrame) -> Unit)?) {
    Box(modifier)
}
