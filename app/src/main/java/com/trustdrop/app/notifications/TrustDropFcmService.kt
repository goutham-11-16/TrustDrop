package com.trustdrop.app.notifications

import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import com.trustdrop.app.data.TrustDropSessionPrefs
import com.trustdrop.app.state.TrustDropAppHolder

/**
 * High-priority FCM push receiver waking TrustDrop even when the app was closed or
 * Doze-suspended so incoming file requests appear like WhatsApp notifications.
 */
class TrustDropFcmService : FirebaseMessagingService() {

    override fun onNewToken(token: String) {
        super.onNewToken(token)
        TrustDropSessionPrefs(applicationContext).saveFcmToken(token)
        TrustDropAppHolder.getIfCreated()?.syncFcmTokenAsync(token)
    }

    override fun onMessageReceived(message: RemoteMessage) {
        super.onMessageReceived(message)
        if (!TrustDropSessionPrefs(applicationContext).load().fcmPushEnabled) return
        val data = message.data
        if (data.isEmpty()) return
        if (data["type"] == "transfer:offer") {
            TrustDropNotifications.ensureChannels(applicationContext)
            val store = TrustDropAppHolder.getOrCreate(applicationContext)
            store.handleFcmIncomingOffer(data)
        }
    }
}
