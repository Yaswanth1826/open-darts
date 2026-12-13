package com.opendarts.platform

// UNVERIFIED: iOS native cannot be compiled on Windows, so nothing in iosMain has been built yet.

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import platform.UIKit.UIApplication

/** The system back gesture is the edge swipe of the navigation stack on iOS; there is nothing to intercept. */
@Composable
actual fun BackHandler(enabled: Boolean, onBack: () -> Unit) {}

@Composable
actual fun isLandscape(): Boolean = windowSizeDp().let { it.first > it.second }

/** Keeps the screen awake while a game is open. */
@Composable
actual fun GameWindow() {
    DisposableEffect(Unit) {
        UIApplication.sharedApplication.idleTimerDisabled = true
        onDispose { UIApplication.sharedApplication.idleTimerDisabled = false }
    }
}

@Composable
internal actual fun rememberDefaultPlatform(): Platform = remember { IosPlatform.shared }
