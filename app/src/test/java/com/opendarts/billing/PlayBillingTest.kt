package com.opendarts.billing

import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.Purchase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PlayBillingTest {
    // Play exposes no public constructor for ProductDetails. Feed the SDK a local response fixture.
    private fun offer(period: String, recurrence: Int = 1, promotion: String = "") = """
        {"basePlanId":"base-$period","offerIdToken":"token-$period",$promotion
         "pricingPhases":[{"billingPeriod":"$period","priceCurrencyCode":"EUR","formattedPrice":"4.99 EUR",
            "priceAmountMicros":4990000,"recurrenceMode":$recurrence}]}
    """.trimIndent()

    @Test fun basePlansKeepThePriceAndTokenFromTheSameOffer() {
        val offers = listOf(offer("P1Y"), offer("P1W"), offer("P1M", recurrence = 3),
            offer("P1M", promotion = """"offerId":"promo","""), offer("P1M"))
        val json = """{"type":"subs","productId":"camera_scoring","subscriptionOfferDetails":[${offers.joinToString()}]}"""
        val product = ProductDetails::class.java.getDeclaredConstructor(String::class.java)
            .apply { isAccessible = true }.newInstance(json)
        assertEquals(listOf(
            Plan("base-P1M", "token-P1M", "4.99 EUR", 4990000, false),
            Plan("base-P1Y", "token-P1Y", "4.99 EUR", 4990000, true),
        ), product.cameraPlans())
    }

    private fun purchase(id: String, state: Int = 0) = Purchase(
        """{"productId":"$id","purchaseState":$state,"purchaseToken":"sample"}""", "signature"
    )

    @Test fun theBillingNineProductListRecognizesOnlyOurSubscription() {
        val pending = purchase("camera_scoring", state = 4)
        assertTrue(pending.isCameraPurchase())
        assertEquals(Purchase.PurchaseState.PENDING, pending.purchaseState)
        assertEquals(Purchase.PurchaseState.PURCHASED, purchase("camera_scoring").purchaseState)
        assertFalse(purchase("other").isCameraPurchase())
    }
}
