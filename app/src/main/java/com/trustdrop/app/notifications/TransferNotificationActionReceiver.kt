package com.trustdrop.app.notifications

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Handles inline Accept / Decline notification buttons for incoming file requests.
 */
class TransferNotificationActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            TrustDropNotifications.ACTION_ACCEPT_INCOMING -> {
                TrustDropNotifications.cancelIncomingTransferNotification(context)
                TransferNotificationBridge.onAcceptIncoming?.invoke()
            }
            TrustDropNotifications.ACTION_DECLINE_INCOMING -> {
                TrustDropNotifications.cancelIncomingTransferNotification(context)
                TransferNotificationBridge.onRejectIncoming?.invoke()
            }
        }
    }
}
