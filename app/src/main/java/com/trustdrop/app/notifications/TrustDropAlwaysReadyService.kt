package com.trustdrop.app.notifications

import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import com.trustdrop.app.state.TrustDropAppHolder

/**
 * Optional persistent background listener service (for Android TV, de-Googled devices,
 * or users without FCM) keeping the WebSocket + LocalSend LAN listener reachable even
 * when TrustDrop UI activities are closed.
 */
class TrustDropAlwaysReadyService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == TrustDropNotifications.ACTION_STOP_ALWAYS_READY) {
            TrustDropAppHolder.getIfCreated()?.setAlwaysReadyBackground(false)
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        val notification = TrustDropNotifications.buildAlwaysReadyNotification(
            context = this,
            statusLine = "Listening for incoming drops & LAN peers",
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                TrustDropNotifications.NOTIFICATION_ID_ALWAYS_READY,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } else {
            startForeground(TrustDropNotifications.NOTIFICATION_ID_ALWAYS_READY, notification)
        }

        val store = TrustDropAppHolder.getOrCreate(applicationContext)
        store.ensureHeadlessReady()
        return START_STICKY
    }
}
