package com.opendarts.ui.theme

// UNVERIFIED: iOS native cannot be compiled on Windows, so nothing in iosMain has been built yet.

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily

/** Nothing to colour: the system bars follow the app's window on iOS. */
@Composable
internal actual fun SystemBars(dark: Boolean, background: Color) {}

/** STUB: the system font. Space Grotesk still has to be added as a Compose resource for iOS. */
internal actual fun groteskFamily(weight: Int): FontFamily = FontFamily.Default
