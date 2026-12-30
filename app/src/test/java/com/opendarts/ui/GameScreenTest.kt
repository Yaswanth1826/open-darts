package com.opendarts.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.core.view.drawToBitmap
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.opendarts.game.model.DartHit
import com.opendarts.session.GameKind
import com.opendarts.session.GameSession
import com.opendarts.session.GameSetup
import com.opendarts.session.InputMode
import com.opendarts.ui.game.GameScreen
import com.opendarts.ui.theme.OpenDartsTheme
import java.io.File
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowTextToSpeech
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class GameScreenTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private fun shot(name: String) {
        val bitmap = rule.activity.window.decorView.drawToBitmap()
        File("build/shots").apply { mkdirs() }.resolve("$name.png").outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun play(kind: GameKind = GameKind.X01, shotName: String) {
        val session = GameSession().also { it.start(GameSetup(kind = kind, input = InputMode.MANUAL)) }
        rule.setContent { OpenDartsTheme { GameScreen(session, onExit = {}, onCalibrate = {}) } }
        rule.waitForIdle()
        shot("$shotName-start")
        rule.onAllNodesWithText("20")[0].performClick()
        rule.waitForIdle()
        shot("$shotName-after")
        if (kind == GameKind.X01) check(rule.onAllNodesWithText("481").fetchSemanticsNodes().isNotEmpty()) { "score did not update" }
    }

    @Test @Config(qualifiers = "w360dp-h780dp-port-xxhdpi")
    fun keypadScoreUpdatesInPortrait() = play(shotName = "manual-portrait")

    @Test @Config(qualifiers = "w360dp-h780dp-port-xxhdpi")
    fun BOBS_27_screen() = play(GameKind.BOBS_27, "game-bobs_27")

    @Test @Config(qualifiers = "w360dp-h780dp-port-xxhdpi")
    fun CHECKOUT_PRACTICE_screen() = play(GameKind.CHECKOUT_PRACTICE, "game-checkout_practice")

    @Test @Config(qualifiers = "w360dp-h780dp-port-xxhdpi")
    fun SHANGHAI_screen() = play(GameKind.SHANGHAI, "game-shanghai")

    @Test @Config(qualifiers = "w360dp-h780dp-port-xxhdpi")
    fun BASEBALL_screen() = play(GameKind.BASEBALL, "game-baseball")

    @Test @Config(qualifiers = "w360dp-h780dp-port-xxhdpi")
    fun HALVE_IT_screen() = play(GameKind.HALVE_IT, "game-halve_it")

    @Test @Config(qualifiers = "w360dp-h780dp-port-xxhdpi")
    fun WEAK_SPOTS_screen() = play(GameKind.WEAK_SPOTS, "game-weak_spots")

    @Test @Config(qualifiers = "w360dp-h780dp-port-xxhdpi")
    fun KILLER_screen() = play(GameKind.KILLER, "game-killer")

    @Test @Config(qualifiers = "w360dp-h780dp-port-xxhdpi")
    fun ONE_TWENTY_ONE_screen() = play(GameKind.ONE_TWENTY_ONE, "game-121")

    @Test @Config(qualifiers = "w700dp-h360dp-land-xxhdpi")
    fun keypadScoreUpdatesInLandscape() = play(shotName = "manual-landscape")

    private fun camera(shotName: String) {
        com.opendarts.ui.common.CameraGuide.markSeen(rule.activity)
        val session = GameSession().also { it.start(GameSetup(input = InputMode.CAMERA)) }
        rule.setContent { OpenDartsTheme { GameScreen(session, onExit = {}, onCalibrate = {}) } }
        rule.waitForIdle()
        rule.runOnIdle { session.throwDart(com.opendarts.game.model.DartHit(20, com.opendarts.game.model.Multiplier.TRIPLE), fromCamera = true) }
        rule.waitForIdle()
        shot(shotName)
        check(rule.onAllNodesWithText("T-20").fetchSemanticsNodes().isNotEmpty()) { "dart slot did not update" }
        check(rule.onAllNodesWithText("441").fetchSemanticsNodes().isNotEmpty()) { "score did not update" }
        rule.runOnIdle { session.editDart(0, null) }
        rule.waitForIdle()
        check(rule.onAllNodesWithText("T-20").fetchSemanticsNodes().isEmpty()) { "removed dart still shown" }
    }

    @Test @Config(qualifiers = "w360dp-h780dp-port-xxhdpi")
    fun cameraScreenFollowsTheGamePortrait() = camera("camera-portrait")

    @Test @Config(qualifiers = "w700dp-h360dp-land-xxhdpi")
    fun cameraScreenFollowsTheGameLandscape() = camera("camera-landscape")

    @Test @Config(qualifiers = "w700dp-h360dp-land-xxhdpi")
    fun tappingADartOpensTheScorePadAndOneMoreTapChangesIt() {
        com.opendarts.ui.common.CameraGuide.markSeen(rule.activity)
        val session = GameSession().also { it.start(GameSetup(input = InputMode.CAMERA)) }
        rule.setContent { OpenDartsTheme { GameScreen(session, onExit = {}, onCalibrate = {}) } }
        val triple20 = com.opendarts.game.model.DartHit(20, com.opendarts.game.model.Multiplier.TRIPLE)
        rule.runOnIdle { session.throwDart(triple20, fromCamera = true) }
        rule.waitForIdle()
        rule.onNodeWithText("T-20").performClick()
        rule.waitForIdle()
        for (label in listOf("Triple", "Miss", "Bull")) check(rule.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()) { "$label missing" }
        rule.onNodeWithContentDescription("Remove dart").assertExists()
        rule.onAllNodesWithText("5").onFirst().performClick()
        rule.waitForIdle()
        check(session.game!!.turnHits == listOf(com.opendarts.game.model.DartHit(5, com.opendarts.game.model.Multiplier.TRIPLE))) { "dart was not changed: ${session.game!!.turnHits}" }
    }

    @Test @Config(qualifiers = "w700dp-h360dp-land-xxhdpi")
    fun correctingACompletedCameraVisitSpeaksTheNewScoreOnce() {
        com.opendarts.ui.common.CameraGuide.markSeen(rule.activity)
        val session = GameSession().also { it.start(GameSetup(input = InputMode.CAMERA)) }
        rule.setContent { OpenDartsTheme { GameScreen(session, onExit = {}, onCalibrate = {}) } }
        rule.waitForIdle()
        val speech = shadowOf(ShadowTextToSpeech.getLastTextToSpeechInstance())
        rule.runOnIdle {
            ShadowTextToSpeech.addLanguageAvailability(Locale.getDefault())
            speech.onInitListener.onInit(android.speech.tts.TextToSpeech.SUCCESS)
            session.throwDart(DartHit.treble(20), fromCamera = true)
            repeat(2) { session.throwDart(DartHit.single(20), fromCamera = true) }
        }
        rule.onNodeWithText("T-20").performClick()
        rule.onNodeWithText("5").performClick()
        rule.runOnIdle {
            session.dartsPulled()
            assertEquals(listOf("100", "55"), speech.spokenTextList)
        }
    }

    @Test @Config(qualifiers = "w700dp-h360dp-land-xxhdpi")
    fun aDartCanBeRemovedStraightFromThePad() {
        com.opendarts.ui.common.CameraGuide.markSeen(rule.activity)
        val session = GameSession().also { it.start(GameSetup(input = InputMode.CAMERA)) }
        rule.setContent { OpenDartsTheme { GameScreen(session, onExit = {}, onCalibrate = {}) } }
        rule.runOnIdle { session.throwDart(com.opendarts.game.model.DartHit(20, com.opendarts.game.model.Multiplier.TRIPLE), fromCamera = true) }
        rule.waitForIdle()
        rule.onNodeWithText("T-20").performClick()
        rule.onNodeWithContentDescription("Remove dart").performClick()
        rule.waitForIdle()
        check(session.game!!.turnHits.isEmpty()) { "dart was not removed" }
    }

    @Test @Config(qualifiers = "w360dp-h780dp-port-xxhdpi")
    fun theBinOnADartChipRemovesItAtOnce() {
        val session = GameSession().also { it.start(GameSetup(input = InputMode.MANUAL)) }
        rule.setContent { OpenDartsTheme { GameScreen(session, onExit = {}, onCalibrate = {}) } }
        rule.runOnIdle { session.throwDart(com.opendarts.game.model.DartHit(20, com.opendarts.game.model.Multiplier.TRIPLE)); session.throwDart(com.opendarts.game.model.DartHit.single(5)) }
        rule.waitForIdle()
        rule.onNodeWithContentDescription("Delete dart 1").performClick()
        rule.waitForIdle()
        check(session.game!!.turnHits == listOf(com.opendarts.game.model.DartHit.single(5))) { "dart was not deleted: ${session.game!!.turnHits}" }
    }

    @Test @Config(qualifiers = "w360dp-h780dp-port-xxhdpi")
    fun theResultScreenShowsTheWinnerAndOffersRematch() {
        val session = GameSession().also { it.start(GameSetup(input = InputMode.MANUAL, x01 = com.opendarts.game.x01.X01Config(startingScore = 40))) }
        rule.setContent { OpenDartsTheme { GameScreen(session, onExit = {}, onCalibrate = {}) } }
        rule.runOnIdle { session.throwDart(com.opendarts.game.model.DartHit(20, com.opendarts.game.model.Multiplier.DOUBLE)) }
        rule.waitForIdle()
        shot("game-over")
        rule.onNodeWithText("Player 1 wins!").assertExists()
        rule.onNodeWithText("Final scores").assertExists()
        rule.onNodeWithText("0 left").assertExists()
        rule.onNodeWithText("40 left").assertExists()
        val shared = com.opendarts.ui.game.shareText("Result", "40", session.game!!)
        check("Player 1: 0 left" in shared && "Player 2: 40 left" in shared)
        rule.onNodeWithText("Share result").assertExists()
        rule.onNodeWithText("Rematch").assertExists()
        rule.onNodeWithText("Review game").performClick()
        rule.waitForIdle()
        check(rule.onAllNodesWithText("Rematch").fetchSemanticsNodes().isEmpty()) { "result screen did not close" }
    }

    @Test @Config(qualifiers = "w360dp-h780dp-port-xxhdpi")
    fun backOpensThePreviousVisitForEditsWithoutAnExtraButton() {
        val session = GameSession().also { it.start(GameSetup(input = InputMode.MANUAL)) }
        rule.setContent { OpenDartsTheme { GameScreen(session, onExit = {}, onCalibrate = {}) } }
        rule.runOnIdle {
            session.throwDart(DartHit.single(20))
            session.throwDart(DartHit.treble(19))
            session.throwDart(DartHit.single(5))
            session.handOver()
        }
        rule.onNodeWithContentDescription("Edit previous visit").assertDoesNotExist()
        rule.mainClock.advanceTimeBy(2000)
        rule.waitForIdle()
        shot("next-player")
        rule.onNodeWithText("BACK", substring = true).performClick()
        rule.onNodeWithText("T-19").performClick()
        rule.onNodeWithText("Miss").performClick()
        rule.onNodeWithText("NEXT", substring = true).performClick()
        rule.runOnIdle {
            assertEquals(1, session.game!!.currentPlayerIndex)
            assertEquals(DartHit.MISS, session.game!!.previousVisit()!!.second[1])
        }
    }

    @Test @Config(qualifiers = "w360dp-h780dp-port-xxhdpi")
    fun cameraReportOpensFromTheMenuAndFollowsNewDarts() {
        com.opendarts.ui.common.CameraGuide.markSeen(rule.activity)
        val session = GameSession().also { it.start(GameSetup(input = InputMode.CAMERA)) }
        rule.setContent { OpenDartsTheme { GameScreen(session, onExit = {}, onCalibrate = {}) } }
        rule.onNodeWithContentDescription("Menu").performClick()
        rule.onNodeWithText("Camera report").performClick()
        rule.runOnIdle { session.throwDart(DartHit.single(20), fromCamera = true, firstSeenMillis = System.currentTimeMillis() - 150) }
        rule.onNodeWithText("Median delay").assertExists()
        rule.onNodeWithText("Timed darts · 1", substring = true).assertExists()
    }

    @Test @Config(qualifiers = "w360dp-h880dp-port-xhdpi")
    fun comparisonCardShowsBothModelsAndUsesClosedVisits() {
        val report = com.opendarts.session.CameraReport()
        val score = DartHit.single(20)
        val observed = com.opendarts.session.CameraReport.Observation(score, 210)
        report.compare(listOf(observed), listOf(observed, observed))
        report.landed(listOf(score), camera = true, delayMs = 320)
        report.close(listOf(score), camera = true)
        rule.setContent { OpenDartsTheme { com.opendarts.ui.game.CameraReportCard(report, gameFinished = false) } }
        rule.onNodeWithText("Standard").assertExists()
        rule.onNodeWithText("Personal").assertExists()
        rule.waitForIdle()
        shot("camera-report")
    }

    @Test @Config(qualifiers = "w360dp-h780dp-port-xxhdpi")
    fun tappingThePlayerHandsOverAndTheMenuOpensFromTheCard() {
        val session = GameSession().also { it.start(GameSetup(playerNames = listOf("Ann", "Bo"), input = InputMode.MANUAL)) }
        rule.setContent { OpenDartsTheme { GameScreen(session, onExit = {}, onCalibrate = {}) } }
        rule.runOnIdle { session.throwDart(com.opendarts.game.model.DartHit.single(20)) }
        rule.waitForIdle()
        shot("hand-over-hint")
        rule.onNodeWithText("NEXT \u203A").performClick()
        rule.waitForIdle()
        check(session.game!!.currentPlayer.name == "Bo") { "the throw was not handed over" }
        rule.onNodeWithContentDescription("Menu").performClick()
        rule.waitForIdle()
        shot("menu-sheet")
        for (label in listOf("Scoreboard", "Undo dart", "Camera", "Quit game")) check(rule.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()) { "$label missing in the menu" }
    }

    @Test @Config(qualifiers = "w360dp-h780dp-port-xxhdpi")
    fun previousGoesBackAtTheStartOfATurnAndNextHandsOver() {
        val session = GameSession().also { it.start(GameSetup(playerNames = listOf("Ann", "Bo", "Cy"), input = InputMode.MANUAL)) }
        rule.setContent { OpenDartsTheme { GameScreen(session, onExit = {}, onCalibrate = {}) } }
        rule.waitForIdle()
        for (label in listOf("\u2039 PREVIOUS", "NEXT \u203A")) check(rule.onAllNodesWithText(label).fetchSemanticsNodes().size == 1) { "$label is not shown once" }
        check(rule.onAllNodesWithText("CY").fetchSemanticsNodes().size == 1 && rule.onAllNodesWithText("BO").fetchSemanticsNodes().size == 1) { "previous and next names" }
        rule.onNodeWithText("\u2039 PREVIOUS").performClick()
        rule.waitForIdle()
        check(session.game!!.currentPlayer.name == "Ann") { "went back before anyone had thrown" }
        rule.runOnIdle { session.throwDart(com.opendarts.game.model.DartHit.single(20)) }
        rule.onNodeWithText("NEXT \u203A").performClick()
        rule.waitForIdle()
        check(session.game!!.currentPlayer.name == "Bo") { "next did not hand over" }
        rule.onNodeWithText("\u2039 PREVIOUS").performClick()
        rule.waitForIdle()
        check(session.game!!.currentPlayer.name == "Ann") { "previous did not go back" }
        check(session.game!!.turnHits.firstOrNull() == com.opendarts.game.model.DartHit.single(20)) { "Ann lost her dart: ${session.game!!.turnHits}" }
    }

    @Test @Config(qualifiers = "w360dp-h780dp-port-xxhdpi")
    fun aSinglePlayerCanGoBackAndEditTheLastVisit() {
        val session = GameSession().also { it.start(GameSetup(playerNames = listOf("Ann"), input = InputMode.MANUAL)) }
        rule.setContent { OpenDartsTheme { GameScreen(session, onExit = {}, onCalibrate = {}) } }
        rule.waitForIdle()
        check(rule.onAllNodesWithText("\u2039 BACK").fetchSemanticsNodes().size == 1) { "BACK missing for one player" }
        rule.runOnIdle { session.throwDart(com.opendarts.game.model.DartHit.single(20)) }
        rule.onNodeWithText("NEXT \u203A").performClick()
        rule.waitForIdle()
        check(session.game!!.turnHits.isEmpty()) { "next did not start a new visit" }
        rule.onNodeWithText("\u2039 BACK").performClick()
        rule.waitForIdle()
        check(session.game!!.turnHits.firstOrNull() == com.opendarts.game.model.DartHit.single(20)) { "dart lost going back: ${session.game!!.turnHits}" }
    }

    @Test @Config(qualifiers = "w360dp-h780dp-port-xxhdpi")
    fun longNamesDoNotBreakTheBar() {
        val names = listOf("Bartholomew Montgomery-Smythe", "Maximilian Featherstonehaugh")
        val session = GameSession().also { it.start(GameSetup(playerNames = names, input = InputMode.MANUAL)) }
        rule.setContent { OpenDartsTheme { GameScreen(session, onExit = {}, onCalibrate = {}) } }
        rule.waitForIdle()
        shot("long-names")
        check(rule.onAllNodesWithText("NEXT \u203A").fetchSemanticsNodes().size == 1) { "NEXT missing" }
        check(rule.onAllNodesWithText("\u2039 BACK").fetchSemanticsNodes().size == 1) { "BACK missing" }
    }

    @Test @Config(qualifiers = "w360dp-h780dp-port-xxhdpi")
    fun withTwoPlayersTheOpponentIsShownOnceAndNextAlwaysHandsOver() {
        val session = GameSession().also { it.start(GameSetup(playerNames = listOf("Ann", "Bo"), input = InputMode.MANUAL)) }
        rule.setContent { OpenDartsTheme { GameScreen(session, onExit = {}, onCalibrate = {}) } }
        rule.waitForIdle()
        shot("two-players-start")
        check(rule.onAllNodesWithText("BO").fetchSemanticsNodes().size == 1) { "the opponent is not shown exactly once" }
        check(rule.onAllNodesWithText("\u2039 PREVIOUS").fetchSemanticsNodes().isEmpty()) { "PREVIOUS shown for two players" }
        rule.onNodeWithText("\u2039 BACK").performClick()
        rule.waitForIdle()
        check(session.game!!.currentPlayer.name == "Ann") { "BACK moved before anyone threw" }
        rule.onNodeWithText("NEXT \u203A").performClick()
        rule.waitForIdle()
        check(session.game!!.currentPlayer.name == "Bo") { "NEXT did not hand over to Bo" }
        // Bo could go back here, yet NEXT has to move on to Ann rather than go back.
        rule.onNodeWithText("NEXT \u203A").performClick()
        rule.waitForIdle()
        check(session.game!!.currentPlayer.name == "Ann") { "NEXT went the wrong way: ${session.game!!.currentPlayer.name}" }
        rule.onNodeWithText("\u2039 BACK").performClick()
        rule.waitForIdle()
        check(session.game!!.currentPlayer.name == "Bo") { "BACK did not return to Bo" }
    }

    private fun fourPlayers(input: InputMode, shotName: String) {
        val names = listOf("Player 1", "Player 2", "Player 3", "Player 4")
        val session = GameSession().also { it.start(GameSetup(playerNames = names, input = input)) }
        rule.setContent { OpenDartsTheme { GameScreen(session, onExit = {}, onCalibrate = {}) } }
        rule.waitForIdle()
        shot(shotName)
        for (name in listOf("Player 1", "Player 2", "Player 4")) check(rule.onAllNodesWithText(name.uppercase()).fetchSemanticsNodes().isNotEmpty()) { "$name is not shown" }
        for (label in listOf("\u2039 PREVIOUS", "NEXT \u203A")) check(rule.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()) { "$label is not shown" }
    }

    @Test @Config(qualifiers = "w360dp-h780dp-port-xxhdpi")
    fun showsCurrentPreviousAndNextInPortraitKeypadMode() = fourPlayers(InputMode.MANUAL, "four-manual-portrait")

    @Test @Config(qualifiers = "w700dp-h360dp-land-xxhdpi")
    fun showsCurrentPreviousAndNextInLandscapeKeypadMode() = fourPlayers(InputMode.MANUAL, "four-manual-landscape")

    @Test @Config(qualifiers = "w360dp-h780dp-port-xxhdpi")
    fun showsCurrentPreviousAndNextInPortraitCameraMode() = fourPlayers(InputMode.CAMERA, "four-camera-portrait")

    @Test @Config(qualifiers = "w700dp-h360dp-land-xxhdpi")
    fun showsCurrentPreviousAndNextInLandscapeCameraMode() = fourPlayers(InputMode.CAMERA, "four-camera-landscape")

    @Test @Config(qualifiers = "w700dp-h360dp-land-xxhdpi")
    fun scorePadFitsInLandscapeWithoutScrolling() {
        val session = GameSession().also { it.start(GameSetup(input = InputMode.MANUAL)) }
        rule.setContent { OpenDartsTheme { GameScreen(session, onExit = {}, onCalibrate = {}) } }
        rule.runOnIdle { session.throwDart(com.opendarts.game.model.DartHit(20, com.opendarts.game.model.Multiplier.TRIPLE)) }
        rule.waitForIdle()
        rule.onNodeWithText("T-20").performClick()
        rule.waitForIdle()
        for (label in listOf("1", "10", "11", "20", "Bull", "Miss", "Triple")) {
            rule.onAllNodesWithText(label).fetchSemanticsNodes().let { check(it.isNotEmpty()) { "$label missing" } }
        }
        val bottom = rule.onAllNodesWithText("11").fetchSemanticsNodes().maxOf { it.boundsInRoot.bottom }
        check(bottom < 360f * 3f) { "pad runs off the screen: $bottom" }
    }
}

