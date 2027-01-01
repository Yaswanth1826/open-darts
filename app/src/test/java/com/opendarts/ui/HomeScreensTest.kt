package com.opendarts.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import com.opendarts.ui.game.ZoomButtons
import com.opendarts.ui.theme.ThemeMode
import com.opendarts.ui.theme.ThemeSetting
import com.opendarts.ui.camera.DetectionOptions
import com.opendarts.ui.home.CameraScoringSettings
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.dp
import androidx.core.view.drawToBitmap
import androidx.test.core.app.ApplicationProvider
import com.opendarts.session.GameKind
import com.opendarts.session.HistoryStore
import com.opendarts.session.InputMode
import com.opendarts.session.MatchPlayer
import com.opendarts.session.MatchRecord
import com.opendarts.ui.home.OpenDartsApp
import com.opendarts.ui.home.X01Deep
import com.opendarts.ui.theme.OpenDartsTheme
import java.io.File
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class HomeScreensTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test fun lightModeZoomLabelsStayBrightOnTheCameraOverlay() {
        val prior = ThemeSetting.current.value
        try {
            ThemeSetting.current.value = ThemeMode.LIGHT
            var selected = 1f
            rule.setContent {
                OpenDartsTheme { ZoomButtons(1f, 1f..2f, { selected = it }, Modifier) }
            }
            rule.waitForIdle()
            // Use the rendered window directly. Robolectric can time out
            // waiting for an extra frame in Compose's captureToImage().
            val pixels = shot("zoom-light").asImageBitmap().toPixelMap()
            for (step in listOf("1x", "2x")) {
                val bounds = rule.onNodeWithText(step).fetchSemanticsNode().boundsInWindow
                val bright = (bounds.top.toInt() until bounds.bottom.toInt()).sumOf { y ->
                    (bounds.left.toInt() until bounds.right.toInt()).count { x ->
                        val color = pixels[x, y]
                        color.red > .85f && color.green > .85f && color.blue > .85f
                    }
                }
                org.junit.Assert.assertTrue("Expected bright text for $step", bright > 5)
            }
            rule.onNodeWithText("2x").performClick()
            rule.runOnIdle { org.junit.Assert.assertEquals(2f, selected) }
        } finally {
            ThemeSetting.current.value = prior
        }
    }

    private fun shot(name: String): android.graphics.Bitmap {
        val bitmap = rule.activity.window.decorView.drawToBitmap()
        File("build/shots").apply { mkdirs() }.resolve("$name.png").outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        return bitmap
    }


    @Test @Config(qualifiers = "w360dp-h780dp-port-xxhdpi")
    fun cameraScoringShowsOnlySupportedModesAndRestoresTheRecommendedSetup() {
        val app = rule.activity.application
        val original = app.applicationInfo.flags
        val prefs = app.getSharedPreferences("detection_options", 0)
        try {
            app.applicationInfo.flags = original or android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE
            val auto = DetectionOptions.modelsPresent(app)
            prefs.edit().clear().putString("detector_mode", "AUTO7").putBoolean("zoom", true)
                .putBoolean("accuracy_first_tracker", true).apply()
            rule.setContent {
                OpenDartsTheme {
                    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp)) {
                        CameraScoringSettings()
                    }
                }
            }
            rule.onNodeWithText("Build ${com.opendarts.BuildConfig.VERSION_CODE}").assertExists()
            for (name in listOf("Auto 3", "Auto 4", "Auto 6", "Auto 7", "Compare", "Personal", "Close-pair zoom")) {
                rule.onNodeWithText(name).assertDoesNotExist()
            }
            if (auto) {
                rule.onNodeWithText("Auto 5 (Personal RGB v2)").assertExists()
                rule.onNodeWithText("Use recommended settings").performScrollTo().performClick()
                rule.onNodeWithText("Recommended settings active").assertExists()
                org.junit.Assert.assertTrue(DetectionOptions.settings(app).recommended)
                shot("camera-recommended")
                rule.onNodeWithText("Advanced camera settings").performScrollTo().performClick()
                rule.onNodeWithText("Close-pair zoom").assertExists()
                for (name in listOf("Auto 2", "Standard", "Compare", "Detector tests", "Accuracy-first tracker")) {
                    rule.onNodeWithText(name).assertDoesNotExist()
                }
            } else {
                rule.onNodeWithText("Camera models missing").assertExists()
                rule.onNodeWithText("Advanced camera settings").assertDoesNotExist()
            }
        } finally {
            app.applicationInfo.flags = original
            prefs.edit().clear().apply()
        }
    }

    @Test @Config(qualifiers = "w360dp-h780dp-port-xxhdpi")
    fun openSourceNoticesShowBundledSoftwareAndFont() {
        rule.setContent { OpenDartsTheme { OpenDartsApp() } }
        rule.onNodeWithText("Settings").performClick()
        rule.onNodeWithText("Open-source notices").performScrollTo().performClick()
        for (included in listOf("YOLOX", "Space Grotesk", "TensorFlow Lite")) {
            rule.onNodeWithText(included, substring = true).assertExists()
        }
        rule.onNodeWithText("DeepDarts", substring = true).assertDoesNotExist()
        rule.onNodeWithText("dartscribe", substring = true, ignoreCase = true).assertDoesNotExist()
        rule.onNodeWithText("Close").performClick()
    }

    @Test @Config(qualifiers = "w360dp-h780dp-port-xxhdpi")
    fun x01BigScoresShowFourBandsAndFlagPartialOlderRecords() {
        val player = MatchPlayer("Ann", true, darts = 18, points = 501, sixtyPlus = 3, hundredPlus = 1, oneFortyPlus = 1)
        val recent = MatchRecord(2, GameKind.X01, "501", InputMode.MANUAL, 6, listOf(player))
        val older = recent.copy(id = 1, players = listOf(player.copy(sixtyPlus = null)))
        rule.setContent {
            OpenDartsTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    X01Deep(listOf(recent, older), "Ann", premium = true, onUpgrade = {})
                }
            }
        }
        for (band in listOf("60+", "100+", "140+", "180")) rule.onNodeWithText(band).assertExists()
        rule.onNodeWithText("The 60+ count excludes older games.").performScrollTo().assertExists()
        rule.waitForIdle()
        shot("x01-exclusive-bands")
    }

    private fun seedHistory() {
        val store = HistoryStore(ApplicationProvider.getApplicationContext())
        store.clear()
        val now = System.currentTimeMillis()
        store.add(MatchRecord(now - 90_000_000, GameKind.X01, "501", InputMode.CAMERA, 11, listOf(
            MatchPlayer("Player 1", true, darts = 99, points = 501, bestVisit = 140, hundredPlus = 3, oneFortyPlus = 1, finishingDarts = 6, checkoutHits = 1),
            MatchPlayer("Player 2", false, darts = 96, points = 380, bestVisit = 100, hundredPlus = 1, finishingDarts = 3),
        )))
        store.add(MatchRecord(now - 3_600_000, GameKind.X01, "301", InputMode.MANUAL, 7, listOf(
            MatchPlayer("Player 1", false, darts = 60, points = 240, bestVisit = 180, oneEighties = 1),
            MatchPlayer("Player 2", true, darts = 57, points = 301, bestVisit = 121, hundredPlus = 2, finishingDarts = 2, checkoutHits = 1),
        )))
        store.add(MatchRecord(now - 600_000, GameKind.CRICKET, "Cricket", InputMode.MANUAL, 9, listOf(MatchPlayer("Player 1", true), MatchPlayer("Player 2", false))))
    }

    private fun tour(prefix: String) {
        seedHistory()
        rule.setContent { OpenDartsTheme { OpenDartsApp() } }
        rule.waitForIdle()
        shot("$prefix-play")
        rule.onNodeWithText("Stats").performClick()
        rule.waitForIdle()
        shot("$prefix-stats")
        rule.onNodeWithText("Settings").performClick()
        rule.waitForIdle()
        shot("$prefix-settings")
        rule.onNodeWithText("Play").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("X01").performClick()
        rule.waitForIdle()
        shot("$prefix-new-x01")
    }

    @Test @Config(qualifiers = "w360dp-h780dp-port-xxhdpi")
    fun tourInPortrait() = tour("home-portrait")

    @Test @Config(qualifiers = "w360dp-h780dp-port-xxhdpi")
    fun everyCategoryHasItsGames() {
        rule.setContent { OpenDartsTheme { OpenDartsApp() } }
        rule.waitForIdle()
        rule.onNodeWithText("Shanghai").performClick()
        rule.waitForIdle()
        shot("new-party")
        rule.onAllNodesWithText("Killer").onLast().performClick()
        rule.waitForIdle()
        shot("new-killer")
        rule.onAllNodesWithText("Skill Lab").onLast().performClick()
        rule.waitForIdle()
        rule.onAllNodesWithText("Checkout practice").onLast().performClick()
        rule.waitForIdle()
        shot("new-checkout")
        rule.onNodeWithText("Weak spots").performClick()
        rule.waitForIdle()
        shot("new-weak-spots")
    }

    @Test @Config(qualifiers = "w360dp-h780dp-port-xxhdpi")
    fun theBotCanBePickedInTheSetup() {
        rule.setContent { OpenDartsTheme { OpenDartsApp() } }
        rule.waitForIdle()
        rule.onNodeWithText("X01").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Club \u00B7 60").performScrollTo().performClick()
        rule.waitForIdle()
        shot("new-bot")
    }

    @Test @Config(qualifiers = "w360dp-h780dp-port-xxhdpi")
    fun aNewGameOpensWithABullOffWhichSetsWhoThrowsFirst() {
        rule.setContent { OpenDartsTheme { OpenDartsApp() } }
        rule.waitForIdle()
        rule.onNodeWithText("X01").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Manual keypad").performScrollTo().performClick()
        rule.onNodeWithText("Bull-off").performScrollTo()
        shot("new-bulloff-option")
        rule.onNodeWithText("Start game").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Player 1: what did your dart hit?").assertExists()
        rule.onAllNodesWithText("Miss").onLast().performClick(); rule.waitForIdle()
        rule.onAllNodesWithText("Bull").onLast().performClick(); rule.waitForIdle()
        rule.onNodeWithText("Player 2 throws first").assertExists()
        rule.onNodeWithText("Start game").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Player 2 to throw", substring = true).assertExists()
    }

    @Test @Config(qualifiers = "w360dp-h1500dp-port-xxhdpi")
    fun theAdvancedStatsShowWhereTheDartsGo() {
        val random = kotlin.random.Random(7)
        val aims = List(120) { com.opendarts.game.model.DartHit.treble(20) } + List(40) { com.opendarts.game.model.DartHit.treble(19) } + List(40) { com.opendarts.game.model.DartHit.double(16) } + List(20) { com.opendarts.game.model.DartHit.double(8) }
        val shots = aims.map { com.opendarts.game.bot.DartBot.land(it, 60, random) }.joinToString("") { com.opendarts.session.ShotCodes.encode(it).toString() }
        val records = (1..6).map { n ->
            MatchRecord(n * 1000L, GameKind.X01, "501", InputMode.CAMERA, 11, listOf(MatchPlayer("Player 1", true, darts = 60, points = 380 + n * 25, detail = com.opendarts.session.ShotDetail(shots, "16-9-3.8-5-2.20-4-2", 120 + n * 10, 18))))
        }
        rule.setContent { OpenDartsTheme { androidx.compose.foundation.layout.Column(androidx.compose.ui.Modifier.padding(16.dp), verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(10.dp)) { com.opendarts.ui.home.AdvancedPanel(records, "Player 1", true) {} } } }
        rule.waitForIdle()
        shot("advanced-stats")
    }

    @Test @Config(qualifiers = "w360dp-h1500dp-port-xxhdpi")
    fun theAdvancedStatsShowTheChosenPlayerWithALongName() {
        val random = kotlin.random.Random(3)
        val shots = List(60) { com.opendarts.game.bot.DartBot.land(com.opendarts.game.model.DartHit.treble(20), 60, random) }.joinToString("") { com.opendarts.session.ShotCodes.encode(it).toString() }
        val names = listOf("Player 1", "Player 2", "Bartholomew Montgomery-Smythe", "Player 4", "Player 5")
        val records = names.mapIndexed { n, name ->
            MatchRecord((n + 1) * 1000L, GameKind.X01, "501", InputMode.CAMERA, 11, listOf(MatchPlayer(name, true, darts = 60, points = 400, detail = com.opendarts.session.ShotDetail(shots, "16-9-3.8-5-2.20-4-2", 120, 18))))
        }
        rule.setContent { OpenDartsTheme { androidx.compose.foundation.layout.Column(androidx.compose.ui.Modifier.padding(16.dp)) { com.opendarts.ui.home.AdvancedPanel(records, "Bartholomew Montgomery-Smythe", true) {} } } }
        rule.waitForIdle()
        shot("advanced-stats-many-players")
        rule.onNodeWithText("Advanced stats", ignoreCase = true).assertExists()
    }

    @Test @Config(qualifiers = "w360dp-h400dp-port-xxhdpi")
    fun theAdvancedStatsAreLockedForFreePlayers() {
        rule.setContent { OpenDartsTheme { androidx.compose.foundation.layout.Column(androidx.compose.ui.Modifier.padding(16.dp)) { com.opendarts.ui.home.AdvancedPanel(emptyList(), "Player 1", false) {} } } }
        rule.waitForIdle()
        shot("advanced-stats-locked")
    }

    @Test @Config(qualifiers = "w700dp-h360dp-land-xxhdpi")
    fun tourInLandscape() = tour("home-landscape")
}
