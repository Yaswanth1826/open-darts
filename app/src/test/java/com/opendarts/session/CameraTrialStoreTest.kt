package com.opendarts.session

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.opendarts.billing.Access
import com.opendarts.billing.EntitlementProvider
import com.opendarts.game.model.DartHit
import com.opendarts.game.model.Multiplier
import com.opendarts.geometry.Point
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CameraTrialStoreTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val plan = object : EntitlementProvider {
        var remaining = 1
        override fun access() = Access(false, remaining)
        override fun useFreeGame() { remaining-- }
    }
    private val camera = GameSetup(input = InputMode.CAMERA)
    private fun resume() = GameSession().also {
        it.entitlements = plan
        it.attach(GameStore(context))
    }
    private fun GameSession.score() = acceptAutoTip(DartHit(20, Multiplier.SINGLE), Point(0.0, 60.0), 100L)

    @Test fun resumingAnUnusedCameraDoesNotBypassTheTrialAndSwitchingToKeypadKeepsACountedMatch() {
        resume().start(camera)
        assertFalse(GameStore(context).load()!!.cameraCounted)
        val restored = resume()
        assertEquals(1, plan.remaining)
        assertEquals(GameSession.CameraDecision.SCORED, restored.score())
        assertEquals(0, plan.remaining)
        restored.switchInput(InputMode.MANUAL)
        val back = resume()
        assertEquals(InputMode.MANUAL, back.setup.input)
        back.switchInput(InputMode.CAMERA)
        assertFalse(back.paywall)
        assertEquals(GameSession.CameraDecision.SCORED, back.score())
        assertEquals(0, plan.remaining)
        assertFalse(back.start(camera))
    }

    @Test fun aBullOffIsCoveredEvenBeforeAnyMatchDartIsLogged() {
        val session = resume()
        session.start(camera)
        session.beginBullOff()
        assertEquals(GameSession.CameraDecision.BULL_OFF, session.score())
        assertTrue(GameStore(context).load()!!.cameraCounted)
        assertEquals(0, plan.remaining)
        assertEquals(GameSession.CameraDecision.SCORED, resume().score())
        assertEquals(0, plan.remaining)
    }

    @Test fun previouslySavedCameraGamesWereAlreadyCountedAtSetup() {
        resume().start(camera)
        context.getSharedPreferences("saved_game", Context.MODE_PRIVATE).edit().remove("cameraCounted").apply()
        plan.remaining = 0
        assertEquals(GameSession.CameraDecision.SCORED, resume().score())
        assertEquals(0, plan.remaining)
    }
}
