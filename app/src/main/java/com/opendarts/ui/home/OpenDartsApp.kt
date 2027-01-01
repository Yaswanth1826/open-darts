package com.opendarts.ui.home

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.viewmodel.compose.viewModel
import com.opendarts.billing.PlayBilling
import com.opendarts.billing.RemoteEntitlements
import com.opendarts.game.x01.X01Config
import com.opendarts.session.GameKind
import com.opendarts.session.GameSession
import com.opendarts.session.GameSetup
import com.opendarts.session.GameStore
import com.opendarts.session.HistoryCore
import com.opendarts.session.HistoryStore
import com.opendarts.session.MatchSync
import com.opendarts.session.InputMode
import com.opendarts.ui.camera.CalibrationScreen
import com.opendarts.ui.common.PaywallDialog
import com.opendarts.ui.game.GameScreen
import com.opendarts.ui.setup.NewGameScreen

private enum class Page { HOME, NEW, GAME, CALIBRATE }

@Composable
fun OpenDartsApp() {
    val session: GameSession = viewModel()
    val context = LocalContext.current
    val entitlements = remember { RemoteEntitlements(context) }
    val billing = remember(entitlements.uid) { PlayBilling(context, entitlements) }
    session.entitlements = entitlements
    DisposableEffect(billing) { onDispose { billing.close() } }
    if (entitlements.signedIn) key(billing) {
        LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
            entitlements.refresh()
            billing.connect()
        }
    }
    val history = remember { HistoryStore(context.applicationContext) }
    session.history = history
    val sync = remember { MatchSync(context.applicationContext, entitlements, HistoryCore.of(context)) }
    // Back up and bring in games when the app opens and whenever the account changes.
    LaunchedEffect(entitlements.signedIn) { if (entitlements.signedIn) sync.sync() }
    LaunchedEffect(session) { session.attach(GameStore(context.applicationContext)) }
    var page by rememberSaveable { mutableStateOf(Page.HOME) }
    var tab by rememberSaveable { mutableStateOf(Tab.PLAY) }
    var returnTo by rememberSaveable { mutableStateOf(Page.HOME) }
    if (page == Page.GAME && !session.isRunning) page = Page.HOME

    BackHandler(enabled = page != Page.HOME || tab != Tab.PLAY) {
        if (page == Page.HOME) tab = Tab.PLAY else page = if (page == Page.CALIBRATE) returnTo else Page.HOME
    }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        when (page) {
            Page.HOME -> HomeShell(tab, onTab = { tab = it }) {
                when (tab) {
                    Tab.PLAY -> PlayScreen(
                        onMode = { kind -> session.draft = session.draft.copy(kind = kind); page = Page.NEW },
                        onQuick = {
                            session.draft = GameSetup(kind = GameKind.X01, x01 = X01Config(501), input = session.draft.input)
                            page = Page.NEW
                        },
                        onResume = if (session.isRunning) ({ page = Page.GAME }) else null,
                        resumeDetail = session.game?.let { g ->
                            "${session.setup.title} \u00B7 ${g.players.joinToString(" vs ") { it.name }} \u00B7 round ${g.round}"
                        } ?: "",
                    )
                    Tab.STATS -> StatsScreen(history, premium = entitlements.access().premium, onUpgrade = { session.paywallFeature = "advanced stats"; session.paywall = true }, sync = sync, onSettings = { tab = Tab.SETTINGS })
                    Tab.SETTINGS -> SettingsScreen(entitlements, billing, sync)
                }
            }
            Page.NEW -> NewGameScreen(session, onStart = { page = Page.GAME }, onBack = { page = Page.HOME })
            Page.GAME -> GameScreen(
                session,
                onExit = { session.leave(); page = Page.HOME },
                onCalibrate = { returnTo = Page.GAME; page = Page.CALIBRATE },
            )
            Page.CALIBRATE -> CalibrationScreen(onDone = { session.manualCalibration = true; page = returnTo }, onCancel = { page = returnTo })
        }
        if (session.paywall) {
            PaywallDialog(
                entitlements, billing, feature = session.paywallFeature,
                onKeypad = { if (session.paywallFeature == null) session.draft = session.draft.copy(input = InputMode.MANUAL) else session.draft = session.draft.copy(botLevel = 0); session.paywall = false; session.paywallFeature = null },
                onDismiss = { session.paywall = false; session.paywallFeature = null },
            )
        }
    }
}
