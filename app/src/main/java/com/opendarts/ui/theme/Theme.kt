package com.opendarts.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import android.app.Activity
import android.content.Context
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import com.opendarts.R

/** Light, dark, or follow the phone. */
enum class ThemeMode(val label: String) { SYSTEM("Auto"), LIGHT("Light"), DARK("Dark") }

class Palette(
    val bg: Color, val surface: Color, val raised: Color, val line: Color, val text: Color, val muted: Color,
    val lime: Color, val onLime: Color, val violet: Color, val sky: Color, val amber: Color, val coral: Color,
    val isDark: Boolean,
)

private val DarkPalette = Palette(
    bg = Color(0xFF161B23), surface = Color(0xFF212833), raised = Color(0xFF2D3644), line = Color(0xFF414C5C),
    text = Color(0xFFF2F5F9), muted = Color(0xFFB4BFCE), lime = Color(0xFFC6F24E), onLime = Color(0xFF0C1400),
    violet = Color(0xFF8E7CFF), sky = Color(0xFF4CC9F0), amber = Color(0xFFFFC857), coral = Color(0xFFFF6B6B),
    isDark = true,
)

// Accents are deeper than the dark theme's so they stay readable as text on white cards.
private val LightPalette = Palette(
    bg = Color(0xFFF4F6F1), surface = Color(0xFFFFFFFF), raised = Color(0xFFE8ECE3), line = Color(0xFFCDD4C6),
    text = Color(0xFF161B23), muted = Color(0xFF4F5A68), lime = Color(0xFF3F7F00), onLime = Color(0xFFFFFFFF),
    violet = Color(0xFF6650E0), sky = Color(0xFF0A7FA6), amber = Color(0xFFA86A00), coral = Color(0xFFD13F3F),
    isDark = false,
)

/** The Open Darts palette. Reads the active theme, so screens recompose when the mode changes. */
object Pal {
    private var active by mutableStateOf(DarkPalette)
    internal fun use(dark: Boolean) { active = if (dark) DarkPalette else LightPalette }
    val isDark get() = active.isDark
    val Bg get() = active.bg
    val Surface get() = active.surface
    val Raised get() = active.raised
    val Line get() = active.line
    val Text get() = active.text
    val Muted get() = active.muted
    val Lime get() = active.lime
    val OnLime get() = active.onLime
    val Violet get() = active.violet
    val Sky get() = active.sky
    val Amber get() = active.amber
    val Coral get() = active.coral
}

/** The saved theme choice. */
object ThemeSetting {
    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences("opendarts_theme", Context.MODE_PRIVATE)
    fun mode(context: Context): ThemeMode = runCatching { ThemeMode.valueOf(prefs(context).getString("mode", null).orEmpty()) }.getOrDefault(ThemeMode.SYSTEM)
    fun set(context: Context, mode: ThemeMode) = prefs(context).edit().putString("mode", mode.name).apply()
    internal val current = mutableStateOf<ThemeMode?>(null)
}
@OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
private fun grotesk(weight: Int) = Font(R.font.space_grotesk, FontWeight(weight), variationSettings = FontVariation.Settings(FontVariation.weight(weight)))

/** Space Grotesk (SIL Open Font License), bundled as one variable font: bold for numbers and headings, medium for the rest. */
val Display = FontFamily(grotesk(700))
val Body = FontFamily(grotesk(500))

private fun colourScheme(p: Palette): ColorScheme {
    val dark = p.isDark
    return (if (dark) darkColorScheme() else lightColorScheme()).copy(
        primary = p.lime, onPrimary = p.onLime, secondary = p.amber, onSecondary = p.onLime, tertiary = p.sky,
        background = p.bg, onBackground = p.text, surface = p.surface, onSurface = p.text,
        surfaceVariant = p.raised, onSurfaceVariant = p.muted,
        surfaceContainerLowest = p.bg, surfaceContainerLow = p.surface, surfaceContainer = p.surface,
        surfaceContainerHigh = p.raised, surfaceContainerHighest = p.raised,
        outline = p.line, outlineVariant = p.line, error = p.coral,
    )
}
private fun TextStyle.body() = copy(fontFamily = Body)
private fun TextStyle.display() = copy(fontFamily = Display)

private val typography = Typography().let {
    it.copy(
        displayLarge = it.displayLarge.display(), displayMedium = it.displayMedium.display(), displaySmall = it.displaySmall.display(),
        headlineLarge = it.headlineLarge.display(), headlineMedium = it.headlineMedium.display(), headlineSmall = it.headlineSmall.display(),
        titleLarge = it.titleLarge.display(), titleMedium = it.titleMedium.display(), titleSmall = it.titleSmall.display(),
        bodyLarge = it.bodyLarge.body(), bodyMedium = it.bodyMedium.body(), bodySmall = it.bodySmall.body(),
        labelLarge = it.labelLarge.body(), labelMedium = it.labelMedium.body(), labelSmall = it.labelSmall.body(),
    )
}

@Composable
fun OpenDartsTheme(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val mode = ThemeSetting.current.value ?: remember { ThemeSetting.mode(context) }
    val dark = when (mode) { ThemeMode.SYSTEM -> isSystemInDarkTheme(); ThemeMode.LIGHT -> false; ThemeMode.DARK -> true }
    Pal.use(dark)
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            window.navigationBarColor = (if (dark) DarkPalette.bg else LightPalette.bg).toArgb()
            val controller = WindowCompat.getInsetsController(window, view)
            controller.isAppearanceLightStatusBars = !dark
            controller.isAppearanceLightNavigationBars = !dark
        }
    }
    MaterialTheme(colorScheme = colourScheme(if (dark) DarkPalette else LightPalette), typography = typography, content = content)
}

/** Apply and remember a new theme choice. */
fun setThemeMode(context: Context, mode: ThemeMode) {
    ThemeSetting.set(context, mode)
    ThemeSetting.current.value = mode
}
