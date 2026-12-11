package com.trustdrop.app

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.remember
import com.trustdrop.app.notifications.TransferNotificationBridge
import com.trustdrop.app.notifications.TrustDropNotifications
import com.trustdrop.app.state.TrustDropAppHolder

/**
 * Dedicated Android TV / Google TV entry point registered with CATEGORY_LEANBACK_LAUNCHER.
 * Shares the same TrustDrop backend session, Ed25519 identity, and WebSocket transfer engine,
 * while rendering the 10-foot D-pad navigable TV experience.
 */
class TvMainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        TrustDropNotifications.ensureChannels(applicationContext)
        handleIntentExtras(intent)
        setContent {
            val store = remember { TrustDropAppHolder.getOrCreate(applicationContext) }
            TrustDropRoot(store = store, forceTvMode = true)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntentExtras(intent)
    }

    private fun handleIntentExtras(intent: Intent?) {
        if (intent?.getBooleanExtra(TrustDropNotifications.EXTRA_OPEN_TRANSFERS, false) == true) {
            TransferNotificationBridge.onOpenTransfersTabRequested?.invoke()
        }
    }
}
