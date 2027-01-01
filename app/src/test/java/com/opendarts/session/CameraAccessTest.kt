package com.opendarts.session

import com.opendarts.billing.Access
import com.opendarts.billing.EntitlementProvider
import com.opendarts.billing.FREE_CAMERA_GAMES
import com.opendarts.game.model.DartHit
import com.opendarts.game.model.Multiplier
import com.opendarts.geometry.Point
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraAccessTest {
    private class Fake(var premium: Boolean = false, var used: Int = 0) : EntitlementProvider {
        override fun access() = Access(premium, (FREE_CAMERA_GAMES - used).coerceAtLeast(0))
        override fun useFreeGame() { if (!premium) used++ }
    }

    private val twenty = DartHit(20, Multiplier.SINGLE)
    private fun GameSession.score() = acceptAutoTip(twenty, Point(0.0, 60.0), 100L)

    private fun session(fake: Fake) = GameSession().also { it.entitlements = fake }
    private val camera = GameSetup(input = InputMode.CAMERA)
    private val keypad = GameSetup(input = InputMode.MANUAL)

    @Test fun keypadGamesAreAlwaysFreeAndNeverCounted() {
        val fake = Fake(used = FREE_CAMERA_GAMES)
        val s = session(fake)
        assertTrue(s.start(keypad))
        assertEquals(FREE_CAMERA_GAMES, fake.used)
        assertFalse(s.paywall)
    }

    @Test fun eachCameraGameUsesOneFreeGameThenThePaywallAppears() {
        val fake = Fake()
        val s = session(fake)
        repeat(FREE_CAMERA_GAMES) { used ->
            assertTrue(s.start(camera))
            assertEquals(used, fake.used)
            assertEquals(GameSession.CameraDecision.SCORED, s.score())
            assertEquals(used + 1, fake.used)
        }
        assertEquals(FREE_CAMERA_GAMES, fake.used)
        assertFalse(s.start(camera))
        assertTrue(s.paywall)
        assertEquals(FREE_CAMERA_GAMES, fake.used)
    }

    @Test fun aRefusedStartLeavesTheRunningGameAlone() {
        val fake = Fake(used = FREE_CAMERA_GAMES)
        val s = session(fake)
        s.start(keypad)
        s.throwDart(twenty)
        assertFalse(s.start(camera))
        assertEquals(1, s.game!!.turnHits.size)
        assertEquals(InputMode.MANUAL, s.setup.input)
    }

    @Test fun switchingToTheCameraMidGameCountsOnceAndCanBeRefused() {
        val fake = Fake()
        val s = session(fake)
        s.start(keypad)
        s.switchInput(InputMode.CAMERA)
        s.switchInput(InputMode.MANUAL)
        s.switchInput(InputMode.CAMERA)
        assertEquals(0, fake.used)
        s.score()
        s.switchInput(InputMode.MANUAL)
        s.switchInput(InputMode.CAMERA)
        s.score()
        assertEquals(1, fake.used)

        val locked = Fake(used = FREE_CAMERA_GAMES)
        val t = session(locked)
        t.start(keypad)
        t.switchInput(InputMode.CAMERA)
        assertEquals(InputMode.MANUAL, t.setup.input)
        assertTrue(t.paywall)
    }

    @Test fun cancellingSetupOrEnteringScoresByHandSpendsNothing() {
        val fake = Fake()
        val s = session(fake)
        repeat(5) {
            assertTrue(s.start(camera))
            s.leave()
        }
        assertTrue(s.start(camera))
        repeat(3) { s.throwDart(twenty) }
        assertEquals(GameSession.CameraDecision.REJECTED, s.score())
        s.switchInput(InputMode.MANUAL)
        assertEquals(0, fake.used)
    }

    @Test fun aValidBullOffMeasurementAndTheMatchShareOneTrial() {
        val fake = Fake()
        val s = session(fake)
        s.start(camera)
        s.beginBullOff()
        s.throwDart(twenty, fromCamera = true)
        s.throwDart(twenty, fromCamera = true, spot = Point(Double.NaN, 0.0))
        assertEquals(0, fake.used)
        assertEquals(GameSession.CameraDecision.BULL_OFF, s.score())
        assertEquals(1, fake.used)
        s.bullOffDelete(0)
        s.score()
        s.dartsPulled()
        s.throwDart(twenty, fromCamera = true, spot = Point(0.0, 80.0))
        s.dartsPulled()
        assertEquals(GameSession.CameraDecision.SCORED, s.score())
        assertEquals(1, fake.used)
    }

    @Test fun aRestartKeepsCoverageAndARematchStartsFresh() {
        val fake = Fake()
        val s = session(fake)
        s.start(camera)
        s.score()
        s.undo()
        s.score()
        s.restartMatch()
        s.score()
        assertEquals(1, fake.used)
        s.rematch()
        assertEquals(1, fake.used)
        s.score()
        assertEquals(2, fake.used)
    }

    @Test fun accessIsRecheckedBeforeTheFirstScoreIfThePlanExpires() {
        val fake = Fake(premium = true, used = FREE_CAMERA_GAMES)
        val s = session(fake)
        assertTrue(s.start(camera))
        fake.premium = false
        assertEquals(GameSession.CameraDecision.REJECTED, s.score())
        assertTrue(s.paywall)
        assertEquals(InputMode.MANUAL, s.setup.input)
        s.throwDart(twenty)
        assertEquals(listOf(twenty), s.game!!.turnHits)
        assertEquals(FREE_CAMERA_GAMES, fake.used)
    }

    @Test fun subscribersAreNeverCounted() {
        val fake = Fake(premium = true)
        val s = session(fake)
        repeat(10) {
            assertTrue(s.start(camera))
            assertEquals(GameSession.CameraDecision.SCORED, s.score())
        }
        assertEquals(0, fake.used)
    }

    @Test fun theCameraNeedsAKnownSignedInPlanWithGamesLeftOrASubscription() {
        assertTrue(Access(premium = false, freeLeft = 1).canUseCamera)
        assertTrue(Access(premium = true, freeLeft = 0).canUseCamera)
        assertFalse(Access(premium = false, freeLeft = 0).canUseCamera)
        assertFalse(Access(premium = true, freeLeft = 3, signedIn = false).canUseCamera)
        assertFalse(Access(premium = true, freeLeft = 3, known = false).canUseCamera)
    }

    @Test fun aSignedOutPlayerGetsThePaywallAndKeepsTheirGame() {
        val s = GameSession().also {
            it.entitlements = object : EntitlementProvider {
                override fun access() = Access(false, FREE_CAMERA_GAMES, signedIn = false)
                override fun useFreeGame() = error("must not count a refused game")
            }
        }
        assertFalse(s.start(camera))
        assertTrue(s.paywall)
        assertTrue(s.start(keypad))
    }
}