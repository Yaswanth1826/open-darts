package com.opendarts.billing

/** Camera games anyone can play before a subscription is needed. The server holds the real counter (backend/functions). */
const val FREE_CAMERA_GAMES = 3

/**
 * What the player may do with the camera right now.
 * [signedIn] is false until there is an account; [known] is false when the account's plan has not been confirmed by the server yet.
 */
data class Access(val premium: Boolean, val freeLeft: Int, val signedIn: Boolean = true, val known: Boolean = true) {
    val canUseCamera: Boolean get() = signedIn && known && (premium || freeLeft > 0)
}

/** Where the answer to "may this player use the camera?" comes from. The keypad is always free. */
interface EntitlementProvider {
    fun access(): Access

    /** Called once per game that starts using the camera; does nothing for a subscriber. */
    fun useFreeGame()
}

/** The signed-in account, kept by the platform (Firebase on Android). The screens only see this. */
interface AccountService : EntitlementProvider {
    /** False in builds made without an account backend: there is nothing to sign in to. */
    val available: Boolean
    val signedIn: Boolean
    val email: String?
    val busy: Boolean
    val message: String?
    val isDebugBuild: Boolean

    /** For testing in a debug build: behave like a player with no subscription. */
    var simulateFreePlan: Boolean

    /** The signed-in account's id, or null. */
    val uid: String?

    /** Asks the server for the current plan. Safe to call at any time. */
    fun refresh()
    fun signIn()
    fun signOut()
    fun deleteAccount()

    /** Calls a server function for the signed-in account. Does nothing but report a failure when signed out. */
    fun api(name: String, data: Map<String, Any>, onFail: (Exception) -> Unit, onOk: (Map<*, *>) -> Unit)
}

/** The store subscription for the camera (Google Play on Android). */
interface Subscriptions {
    /** The plans with their prices (with currency). Empty while unknown. */
    val plans: List<Plan>
    val message: String?

    /** Connects to the store, loads the prices and restores a purchase made earlier. */
    fun connect()
    fun purchase(plan: Plan)

    /** Looks for a subscription the store account already has; [manual] means the player asked, so say when there is none. */
    fun restore(manual: Boolean)

    /** Opens the store's page for managing the subscription. */
    fun manage()
}
