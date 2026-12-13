package com.opendarts.ui.camera

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/** Asks for the camera permission, then shows [content]. After a permanent "don't allow" it sends the player to the app settings. */
@Composable
expect fun CameraPermissionGate(modifier: Modifier = Modifier, content: @Composable () -> Unit)

/**
 * Live preview plus an optional per-frame callback (called on a background thread with an upright
 * greyscale frame, roughly 960x720). The preview is letter-boxed (FIT) so view coordinates map linearly to frame coordinates.
 */
@Composable
expect fun CameraView(
    modifier: Modifier = Modifier,
    zoom: Float = 1f,
    onZoomRange: (min: Float, max: Float) -> Unit = { _, _ -> },
    onFrame: ((CameraFrame) -> Unit)? = null,
)