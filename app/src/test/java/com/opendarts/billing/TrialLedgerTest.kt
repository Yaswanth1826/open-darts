package com.opendarts.billing

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TrialLedgerTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val prefs = context.getSharedPreferences("trials", Context.MODE_PRIVATE)
    private val ledger = TrialLedger(prefs, "player")
    private val left get() = prefs.getInt(TrialLedger.FREE, -1)

    @Test fun queuedGamesSurviveProcessDeathAndAnOldReplyCannotDebitTwice() {
        assertTrue(ledger.reconcile(null, 3, prefs.edit()))
        ledger.spend()
        val first = requireNotNull(ledger.next)
        ledger.spend()
        assertEquals(1, left)
        val restored = TrialLedger(prefs, "player")
        assertEquals(first, restored.next)
        assertNull(TrialLedger(prefs, "someone else").next)
        assertFalse(restored.reconcile(null, 3, prefs.edit()))
        assertEquals(1, left)
        assertTrue(restored.reconcile(first, 2, prefs.edit()))
        assertEquals(1, left)
        val second = requireNotNull(restored.next)
        assertNotEquals(first, second)
        assertFalse(ledger.reconcile(first, 2, prefs.edit()))
        assertEquals(second, ledger.next)
        assertTrue(restored.reconcile(second, 1, prefs.edit()))
        assertNull(ledger.next)
        assertEquals(1, left)
    }

    @Test fun aLegacyPendingCountGetsStableIdsAndAnEmptyTrialCannotGoNegative() {
        prefs.edit().putInt("pending", 2).putInt(TrialLedger.FREE, 1).apply()
        val first = requireNotNull(ledger.next)
        assertEquals(first, TrialLedger(prefs, "player").next)
        assertFalse(prefs.contains("pending"))
        ledger.spend()
        ledger.spend()
        assertEquals(0, left)
        repeat(3) { index ->
            assertTrue(ledger.reconcile(requireNotNull(ledger.next), 2 - index, prefs.edit()))
            assertEquals(0, left)
        }
        assertNull(ledger.next)
    }
}
