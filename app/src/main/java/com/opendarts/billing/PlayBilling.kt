package com.opendarts.billing

import android.app.Activity
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingClient.BillingResponseCode as Code
import com.android.billingclient.api.BillingClientStateListener
import com.android.billingclient.api.BillingFlowParams
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.PendingPurchasesParams
import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.QueryProductDetailsParams
import com.android.billingclient.api.QueryPurchasesParams

/** Google Play subscription for the camera. Every purchase is handed to [account], which has the server check it. */
class PlayBilling(context: Context, private val account: RemoteEntitlements) {
    /** The plans Play offers with their prices (with currency). Empty while unknown or when the product is not set up. */
    var plans by mutableStateOf<List<Plan>>(emptyList())
        private set
    var message by mutableStateOf<String?>(null)

    private var details: ProductDetails? = null
    private var manualRestore = false
    private val verifying = mutableSetOf<String>()

    private val client: BillingClient? = runCatching {
        BillingClient.newBuilder(context.applicationContext)
            .setListener { result, purchases ->
                when (result.responseCode) {
                    Code.OK -> handle(purchases.orEmpty(), manual = true)
                    else -> purchaseError(result.responseCode)
                }
            }
            .enablePendingPurchases(PendingPurchasesParams.newBuilder().enableOneTimeProducts().build())
            .enableAutoServiceReconnection()
            .build()
    }.getOrNull()

    /** On resume, pick up purchases that completed while the app was in the background. */
    fun connect() {
        val billing = client ?: return unavailable()
        if (billing.isReady) {
            loadPrice()
            queryOwned()
            return
        }
        if (billing.connectionState == BillingClient.ConnectionState.CONNECTING) return
        runCatching {
            billing.startConnection(object : BillingClientStateListener {
                override fun onBillingSetupFinished(result: BillingResult) {
                    if (result.responseCode != Code.OK) return unavailable()
                    loadPrice()
                    queryOwned()
                }

                override fun onBillingServiceDisconnected() {} // The next API call reconnects automatically.
            })
        }.onFailure { unavailable() }
    }

    fun close() { client?.endConnection() }

    private fun unavailable() {
        manualRestore = false
        message = "Could not reach Google Play. Check your connection and try again."
    }

    private fun loadPrice() {
        val product = QueryProductDetailsParams.Product.newBuilder().setProductId(PRODUCT).setProductType(BillingClient.ProductType.SUBS).build()
        client?.queryProductDetailsAsync(QueryProductDetailsParams.newBuilder().setProductList(listOf(product)).build()) { result, response ->
            details = if (result.responseCode == Code.OK) response.productDetailsList.firstOrNull { it.productId == PRODUCT } else null
            plans = details?.cameraPlans().orEmpty()
            if (plans.isEmpty()) message = "Subscription prices are unavailable. Try again later."
        }
    }

    fun purchase(activity: Activity, plan: Plan) {
        val product = details
        val owner = account.accountHash()
        if (client == null || product == null || owner == null || plan !in plans) {
            message = "Subscriptions are not available right now."
            return
        }
        message = null
        val params = BillingFlowParams.newBuilder()
            .setProductDetailsParamsList(listOf(BillingFlowParams.ProductDetailsParams.newBuilder().setProductDetails(product).setOfferToken(plan.offerToken).build()))
            .setObfuscatedAccountId(owner)
            .build()
        purchaseError(client.launchBillingFlow(activity, params).responseCode)
    }

    private fun purchaseError(code: Int) {
        when (code) {
            Code.OK, Code.USER_CANCELED -> Unit
            Code.ITEM_ALREADY_OWNED -> restore(manual = true)
            else -> message = "Google Play could not complete the purchase. Please try again."
        }
    }

    fun restore(manual: Boolean = false) {
        if (!account.signedIn) return
        manualRestore = manual
        if (manual) message = null
        if (client?.isReady == true) {
            if (plans.isEmpty()) loadPrice()
            queryOwned()
        } else connect()
    }

    private fun queryOwned() {
        val owner = account.accountHash() ?: return
        val manual = manualRestore
        manualRestore = false
        val params = QueryPurchasesParams.newBuilder().setProductType(BillingClient.ProductType.SUBS).build()
        client?.queryPurchasesAsync(params) { result, purchases ->
            if (owner != account.accountHash()) return@queryPurchasesAsync
            if (result.responseCode == Code.OK) handle(purchases, manual)
            else if (manual) unavailable()
        }
    }

    private fun handle(purchases: List<Purchase>, manual: Boolean) {
        val owner = account.accountHash() ?: return
        val camera = purchases.filter { it.isCameraPurchase() }
        val completed = camera.filter { it.purchaseState == Purchase.PurchaseState.PURCHASED && !it.isSuspended }
        if (completed.isEmpty()) {
            if (camera.any { it.purchaseState == Purchase.PurchaseState.PENDING }) message = "Payment is pending with Google Play."
            else if (camera.any { it.isSuspended }) message = "Your subscription is suspended. Check your payment method in Google Play."
            else if (manual) message = "No subscription found for this Google account."
            return
        }
        completed.forEach { purchase ->
            val token = purchase.purchaseToken
            if (!verifying.add(token)) return@forEach
            account.verifyPurchase(token) { ok ->
                verifying.remove(token)
                if (owner == account.accountHash()) {
                    message = when {
                        !ok -> "Could not verify this subscription. Check your account and try Restore purchases."
                        manual -> "Camera scoring unlocked. Thank you!"
                        else -> null
                    }
                }
            }
        }
    }

    companion object {
        const val PRODUCT = "camera_scoring"
    }
}

internal fun Purchase.isCameraPurchase(): Boolean = productsList.any { it.productId == PlayBilling.PRODUCT }

/** Only show the two recurring base plans. Promotional offers have their own eligibility and pricing. */
internal fun ProductDetails.cameraPlans(): List<Plan> =
    subscriptionOfferDetails.orEmpty()
        .filter { it.offerId == null }
        .mapNotNull { offer ->
            val phase = offer.pricingPhases.pricingPhaseList.lastOrNull() ?: return@mapNotNull null
            if (phase.recurrenceMode != ProductDetails.RecurrenceMode.INFINITE_RECURRING ||
                (phase.billingPeriod != "P1M" && phase.billingPeriod != "P1Y")) return@mapNotNull null
            Plan(offer.basePlanId, offer.offerToken, phase.formattedPrice, phase.priceAmountMicros, phase.billingPeriod == "P1Y")
        }
        .sortedBy { it.yearly }
