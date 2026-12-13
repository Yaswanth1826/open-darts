package com.opendarts.ui.home

// UNVERIFIED: iOS native cannot be compiled on Windows, so nothing in iosMain has been built yet.

import androidx.compose.ui.window.ComposeUIViewController
import com.opendarts.billing.Access
import com.opendarts.billing.AccountService
import com.opendarts.billing.Plan
import com.opendarts.billing.Subscriptions
import com.opendarts.ui.theme.OpenDartsTheme

/** The root of the iOS app: SwiftUI hosts this view controller. [account] and [billing] come from Swift once they exist. */
fun MainViewController(account: AccountService = OfflineAccount, billing: Subscriptions = NoSubscriptions) =
    ComposeUIViewController { OpenDartsTheme { OpenDartsApp(account, billing) } }

/** What Swift calls: default arguments are not visible from Objective-C, so this has none. */
fun makeMainViewController() = MainViewController()

/** STUB until sign-in exists on iOS: no account. */
object OfflineAccount : AccountService {
    override val available = false
    override val signedIn = false
    override val email: String? = null
    override val busy = false
    override val message: String? = null
    override val isDebugBuild = false
    override var simulateFreePlan = false
    override val uid: String? = null
    // The sideloaded test build has no billing or sign-in, so the camera is simply unlocked to be testable.
    override fun access() = Access(premium = true, freeLeft = 0, signedIn = true)
    override fun useFreeGame() {}
    override fun refresh() {}
    override fun signIn() {}
    override fun signOut() {}
    override fun deleteAccount() {}
    override fun api(name: String, data: Map<String, Any>, onFail: (Exception) -> Unit, onOk: (Map<*, *>) -> Unit) {
        onFail(IllegalStateException("No account backend on iOS yet"))
    }
}

/** STUB until StoreKit is bridged. */
object NoSubscriptions : Subscriptions {
    override val plans = emptyList<Plan>()
    override val message: String? = null
    override fun connect() {}
    override fun purchase(plan: Plan) {}
    override fun restore(manual: Boolean) {}
    override fun manage() {}
}
