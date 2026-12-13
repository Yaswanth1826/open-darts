package com.opendarts.platform

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo

/** The system back gesture or button; where there is none (iOS) it never fires. */
@Composable
expect fun BackHandler(enabled: Boolean = true, onBack: () -> Unit)

/** True while the screen is wider than it is tall. */
@Composable
expect fun isLandscape(): Boolean

/**
 * Keeps the screen awake for the whole game, and in landscape hides the status and navigation bars (a swipe from the edge
 * brings them back for a moment) so the camera and scores get every pixel.
 */
@Composable
expect fun GameWindow()

/** The window's width and height in dp. */
@Composable
fun windowSizeDp(): Pair<Int, Int> {
    val size = LocalWindowInfo.current.containerSize
    val density = LocalDensity.current.density
    return (size.width / density).toInt() to (size.height / density).toInt()
}
