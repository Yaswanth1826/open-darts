package com.opendarts

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import com.opendarts.billing.PlayBilling
import com.opendarts.billing.RemoteEntitlements
import com.opendarts.platform.AndroidPlatform
import com.opendarts.platform.LocalPlatform
import com.opendarts.ui.home.OpenDartsApp
import com.opendarts.ui.theme.OpenDartsTheme

class MainActivity : ComponentActivity() {
    private val account by lazy { RemoteEntitlements(this) { this } }
    private val billing by lazy { PlayBilling(this, account) { this } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val platform = AndroidPlatform.of(this)
        setContent {
            CompositionLocalProvider(LocalPlatform provides platform) {
                OpenDartsTheme { OpenDartsApp(account, billing) }
            }
        }
    }
}
