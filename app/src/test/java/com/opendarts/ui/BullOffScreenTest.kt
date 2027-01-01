package com.opendarts.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.performClick
import androidx.core.view.drawToBitmap
import com.opendarts.game.model.DartHit
import com.opendarts.geometry.Point
import com.opendarts.session.GameSession
import com.opendarts.session.GameSetup
import com.opendarts.session.InputMode
import com.opendarts.ui.setup.BullOffPanel
import com.opendarts.ui.setup.BullOffScreen
import com.opendarts.ui.theme.OpenDartsTheme
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h780dp-port-xxhdpi")
class BullOffScreenTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private fun shot(name: String) {
        val bitmap = rule.activity.window.decorView.drawToBitmap()
        File("build/shots").apply { mkdirs() }.resolve("$name.png").outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun tap(label: String) = rule.onAllNodesWithText(label).onLast().performClick()

    private fun show(vararg names: String, onWinner: (List<Int>) -> Unit = {}) {
        rule.setContent { OpenDartsTheme { BullOffScreen(names.toList(), -1, 0, onWinner, {}) } }
        rule.waitForIdle()
    }

    @Test fun theClosestDartStartsTheGame() {
        var winner = -1
        show("Ann", "Bo", onWinner = { winner = it.first() })
        shot("bulloff-start")
        tap("25")
        rule.waitForIdle()
        tap("Bull")
        rule.waitForIdle()
        shot("bulloff-won")
        rule.onNodeWithText("Bo throws first").assertExists()
        rule.onNodeWithText("Start game").performClick()
        assertEquals(1, winner)
    }

    @Test fun aTieIsThrownAgainByTheTiedPlayersOnly() {
        var winner = -1
        show("Ann", "Bo", "Cy", onWinner = { winner = it.first() })
        tap("25"); rule.waitForIdle()
        tap("25"); rule.waitForIdle()
        tap("Miss"); rule.waitForIdle()
        shot("bulloff-tie")
        rule.onNodeWithText("Throw again").performClick(); rule.waitForIdle()
        rule.onNodeWithText("Cy").assertExists()
        rule.onNodeWithText("Ann: what did your dart hit?").assertExists()
        tap("Miss"); rule.waitForIdle()
        tap("Bull"); rule.waitForIdle()
        rule.onNodeWithText("Bo throws first").assertExists()
        rule.onNodeWithText("Start game").performClick()
        assertEquals(1, winner)
    }

    @Test fun deleteSelectedDartReopensJustThatPlayerAfterPickingAWinner() {
        show("Ann", "Bo")
        tap("Miss")
        tap("Miss")
        tap("Bo was closer")
        rule.onNodeWithContentDescription("Delete Ann's dart").performClick()
        rule.onNodeWithText("Ann: what did your dart hit?").assertIsDisplayed()
        rule.onNodeWithContentDescription("Delete Ann's dart").assertDoesNotExist()
        rule.onNodeWithContentDescription("Delete Bo's dart").assertIsDisplayed()
        tap("Bull")
        rule.onNodeWithText("Ann throws first").assertIsDisplayed()
    }

    @Test fun cameraPanelOnlyShowsAcceptedDistancesAndDeletesTheSelectedDart() {
        val session = GameSession()
        session.start(GameSetup(playerNames = listOf("Ann", "Bo"), input = InputMode.CAMERA))
        session.beginBullOff()
        rule.setContent { OpenDartsTheme { BullOffPanel(session) } }
        fun read(x: Double, y: Double) = rule.runOnIdle {
            session.acceptAutoTip(DartHit.single(9), Point(x, y), 100)
        }
        read(-78.89, 46.72)
        read(-53.39, 28.59)
        rule.onNodeWithText("92 mm").assertIsDisplayed()
        rule.onNodeWithText("61 mm").assertDoesNotExist()
        rule.onNodeWithContentDescription("Delete Bo's dart").assertDoesNotExist()
        shot("bulloff-camera-wait")
        tap("The dart is out")
        read(-53.39, 28.59)
        rule.onNodeWithText("61 mm").assertIsDisplayed()
        rule.onNodeWithText("Bo throws first").assertIsDisplayed()
        rule.onNodeWithContentDescription("Delete Ann's dart").performClick()
        rule.onNodeWithText("92 mm").assertDoesNotExist()
        rule.onNodeWithText("61 mm").assertIsDisplayed()
        tap("The dart is out")
        read(-78.89, 46.72)
        rule.onNodeWithContentDescription("Delete Ann's dart").performClick()
        rule.onNodeWithText("Ann: throw at the bull.").assertIsDisplayed()
        rule.onNodeWithText("61 mm").assertIsDisplayed()
    }

    @Test fun thePlayersCanSayWhoWasCloser() {
        var winner = -1
        show("Ann", "Bo", onWinner = { winner = it.first() })
        tap("Miss"); rule.waitForIdle()
        tap("Miss"); rule.waitForIdle()
        rule.onNodeWithText("Bo was closer").performClick(); rule.waitForIdle()
        rule.onNodeWithText("Start game").performClick()
        assertEquals(1, winner)
    }
}