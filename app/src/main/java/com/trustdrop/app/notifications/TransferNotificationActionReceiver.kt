package com.trustdrop.app.notifications

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.trustdrop.app.state.TrustDropAppHolder

/**
 * Handles inline Accept / Decline notification buttons for incoming file requests,
 * initializing the shared application [TrustDropStore] if the app UI is not currently open.
 */
class TransferNotificationActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action != TrustDropNotifications.ACTION_ACCEPT_INCOMING &&
            action != TrustDropNotifications.ACTION_DECLINE_INCOMING
        ) {
            return
        }
        val pendingResult = goAsync()
        val store = TrustDropAppHolder.getOrCreate(context.applicationContext)
        when (action) {
            TrustDropNotifications.ACTION_ACCEPT_INCOMING -> {
                TrustDropNotifications.cancelIncomingTransferNotification(context)
                store.acceptIncomingTransferAsync { pendingResult.finish() }
            }
            TrustDropNotifications.ACTION_DECLINE_INCOMING -> {
                TrustDropNotifications.cancelIncomingTransferNotification(context)
                store.rejectIncomingTransferAsync { pendingResult.finish() }
            }
        }
    }
}
