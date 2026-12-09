package com.trustdrop.app.notifications

import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import com.trustdrop.app.data.ActiveTransfer
import com.trustdrop.app.data.TransferState

/**
 * Foreground dataSync service keeping active TrustDrop file transfers alive when the
 * user switches apps, and driving the Live Update / Now Bar / Dynamic Island pill.
 * Pattern adapted from Bitcord's DownloadService.
 */
class TransferForegroundService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == TrustDropNotifications.ACTION_CANCEL_ALL) {
            TransferNotificationBridge.onCancelAllTransfers?.invoke()
            isForegroundActive = false
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        val current = latestTransfers.filter {
            it.state == TransferState.TRANSFERRING || it.state == TransferState.VERIFYING || it.state == TransferState.PAUSED
        }
        if (current.isEmpty()) {
            isForegroundActive = false
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        val notification = TrustDropNotifications.buildOngoingProgressNotification(this, current)
        if (!isForegroundActive) {
            isForegroundActive = true
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    TrustDropNotifications.NOTIFICATION_ID_PROGRESS,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
                )
            } else {
                startForeground(TrustDropNotifications.NOTIFICATION_ID_PROGRESS, notification)
            }
        } else {
            runCatching {
                getSystemService(NotificationManager::class.java)
                    ?.notify(TrustDropNotifications.NOTIFICATION_ID_PROGRESS, notification)
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        isForegroundActive = false
        super.onDestroy()
    }

    companion object {
        @Volatile
        private var latestTransfers: List<ActiveTransfer> = emptyList()

        @Volatile
        private var isForegroundActive: Boolean = false

        @Volatile
        private var lastUpdateAtMs: Long = 0L

        fun sync(context: Context, transfers: List<ActiveTransfer>, force: Boolean = false) {
            val active = transfers.filter {
                it.state == TransferState.TRANSFERRING ||
                    it.state == TransferState.VERIFYING ||
                    it.state == TransferState.PAUSED
            }
            latestTransfers = active

            if (active.isEmpty()) {
                if (isForegroundActive) {
                    isForegroundActive = false
                    runCatching {
                        context.stopService(Intent(context, TransferForegroundService::class.java))
                    }
                    runCatching {
                        context.getSystemService(NotificationManager::class.java)
                            ?.cancel(TrustDropNotifications.NOTIFICATION_ID_PROGRESS)
                    }
                }
                return
            }

            val now = System.currentTimeMillis()
            if (!force && isForegroundActive && now - lastUpdateAtMs < 250L) {
                // Fast-path throttled notification update without excessive IPC
                return
            }
            lastUpdateAtMs = now

            if (isForegroundActive) {
                runCatching {
                    val notif = TrustDropNotifications.buildOngoingProgressNotification(context, active)
                    context.getSystemService(NotificationManager::class.java)
                        ?.notify(TrustDropNotifications.NOTIFICATION_ID_PROGRESS, notif)
                }
                return
            }

            runCatching {
                val intent = Intent(context, TransferForegroundService::class.java)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            }
        }
    }
}
