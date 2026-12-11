package com.trustdrop.app.notifications

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.core.app.NotificationCompat
import com.trustdrop.app.MainActivity
import com.trustdrop.app.R
import com.trustdrop.app.data.ActiveTransfer
import com.trustdrop.app.data.IncomingTransferRequest
import com.trustdrop.app.data.TransferDirection
import com.trustdrop.app.data.TransferState
import kotlin.math.roundToInt

/**
 * Callback bridge invoked from background notification actions (Accept / Decline / Cancel).
 */
object TransferNotificationBridge {
    @Volatile
    var onAcceptIncoming: (() -> Unit)? = null

    @Volatile
    var onRejectIncoming: (() -> Unit)? = null

    @Volatile
    var onCancelAllTransfers: (() -> Unit)? = null

    @Volatile
    var onOpenTransfersTabRequested: (() -> Unit)? = null

    @Volatile
    var onOpenQuickTransferSendRequested: (() -> Unit)? = null
}

/**
 * Coordinates Android shade notifications, background progress updates, and
 * Live Update / Samsung Now Bar / Dynamic Island ongoing pill promotion
 * adapted from Bitcord's DownloadService + WebDavUploadNotifications pattern.
 */
object TrustDropNotifications {

    const val CHANNEL_PROGRESS = "trustdrop_transfer_progress"
    const val CHANNEL_REQUESTS = "trustdrop_transfer_requests"
    const val CHANNEL_EVENTS = "trustdrop_transfer_events"
    const val CHANNEL_ALWAYS_READY = "trustdrop_always_ready"

    const val NOTIFICATION_ID_PROGRESS = 4101
    const val NOTIFICATION_ID_INCOMING_REQUEST = 4102
    const val NOTIFICATION_ID_ALWAYS_READY = 4103
    private const val NOTIFICATION_ID_EVENT_BASE = 4200

    const val ACTION_ACCEPT_INCOMING = "com.trustdrop.app.action.ACCEPT_INCOMING"
    const val ACTION_DECLINE_INCOMING = "com.trustdrop.app.action.DECLINE_INCOMING"
    const val ACTION_CANCEL_ALL = "com.trustdrop.app.action.CANCEL_ALL_TRANSFERS"
    const val ACTION_STOP_ALWAYS_READY = "com.trustdrop.app.action.STOP_ALWAYS_READY"
    const val EXTRA_OPEN_TRANSFERS = "open_transfers_tab"

    private const val TRUSTDROP_ACCENT = 0xFF485982.toInt()

    fun ensureChannels(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannels(
            listOf(
                NotificationChannel(
                    CHANNEL_PROGRESS,
                    "Active Transfers & Live Island",
                    // Progress belongs in the shade/Now Bar/Live pill without buzzing per chunk.
                    NotificationManager.IMPORTANCE_LOW,
                ).apply {
                    description = "Live upload and download progress for active TrustDrop transfers"
                    setShowBadge(false)
                },
                NotificationChannel(
                    CHANNEL_REQUESTS,
                    "Incoming Transfer Requests",
                    NotificationManager.IMPORTANCE_HIGH,
                ).apply {
                    description = "Alerts when a trusted device asks to send you a file"
                    enableVibration(true)
                },
                NotificationChannel(
                    CHANNEL_EVENTS,
                    "Transfer Completed, Rejected & Errors",
                    NotificationManager.IMPORTANCE_DEFAULT,
                ).apply {
                    description = "Completion summaries, peer rejections, and offline/failure alerts"
                },
                NotificationChannel(
                    CHANNEL_ALWAYS_READY,
                    "Always Ready Receiver",
                    NotificationManager.IMPORTANCE_MIN,
                ).apply {
                    description = "Quiet background listener keeping TrustDrop reachable when closed"
                    setShowBadge(false)
                },
            ),
        )
    }

    fun buildAlwaysReadyNotification(
        context: Context,
        statusLine: String,
    ): Notification {
        ensureChannels(context)
        val pauseIntent = PendingIntent.getService(
            context,
            40,
            Intent(context, TrustDropAlwaysReadyService::class.java).setAction(ACTION_STOP_ALWAYS_READY),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(context, CHANNEL_ALWAYS_READY)
            .setSmallIcon(R.drawable.ic_trustdrop_notification)
            .setColor(TRUSTDROP_ACCENT)
            .setContentTitle("TrustDrop Always Ready")
            .setContentText(statusLine)
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(launchAppIntent(context, openTransfersTab = false, requestCode = 41))
            .addAction(0, "Turn Off", pauseIntent)
            .build()
    }

    fun buildOngoingProgressNotification(
        context: Context,
        activeTransfers: List<ActiveTransfer>,
    ): Notification {
        ensureChannels(context)
        val transferring = activeTransfers.filter {
            it.state == TransferState.TRANSFERRING || it.state == TransferState.VERIFYING || it.state == TransferState.PAUSED
        }
        val primary = transferring.firstOrNull()
        val avgProgress = if (transferring.isNotEmpty()) {
            (transferring.sumOf { it.progress.toDouble() } / transferring.size).toFloat().coerceIn(0f, 1f)
        } else {
            0f
        }
        val percent = (avgProgress * 100f).roundToInt().coerceIn(0, 100)
        val isPausedOnly = transferring.isNotEmpty() && transferring.all { it.state == TransferState.PAUSED }
        val isVerifying = transferring.any { it.state == TransferState.VERIFYING } &&
            transferring.none { it.state == TransferState.TRANSFERRING }
        val indeterminate = transferring.isEmpty() ||
            (primary != null && primary.totalBytes > 0L && primary.progress == 0f && !isPausedOnly && !isVerifying)

        val dirLabel = when (primary?.direction) {
            TransferDirection.RECEIVING -> "Receiving"
            TransferDirection.SENDING, null -> "Sending"
        }
        val title = when {
            transferring.size > 1 -> "$dirLabel ${transferring.size} files · $percent%"
            primary == null -> "TrustDrop transfer starting"
            isVerifying -> "Verifying ${primary.fileName}"
            isPausedOnly -> "Paused · ${primary.fileName}"
            else -> "$dirLabel ${primary.fileName}"
        }
        val text = when {
            primary == null -> "Connecting to peer device…"
            isVerifying -> "Checking SHA-256 integrity…"
            isPausedOnly -> "${percent}% · ${primary.peerName} (${primary.deviceName})"
            transferring.size > 1 -> "${primary.fileName} · ${primary.speedLabel} · ETA ${primary.etaLabel}"
            else -> "${percent}% · ${primary.speedLabel} · ETA ${primary.etaLabel} · ${primary.peerName}"
        }
        val criticalPillText = when {
            isVerifying -> "SHA256"
            isPausedOnly -> "Paused"
            indeterminate -> "Sync"
            else -> "$percent%"
        }

        val cancelIntent = PendingIntent.getService(
            context,
            10,
            Intent(context, TransferForegroundService::class.java).setAction(ACTION_CANCEL_ALL),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val builder = NotificationCompat.Builder(context, CHANNEL_PROGRESS)
            .setSmallIcon(R.drawable.ic_trustdrop_notification)
            .setColor(TRUSTDROP_ACCENT)
            .setContentTitle(title)
            .setContentText(text)
            .setSubText(primary?.path?.label ?: "TrustDrop")
            .setProgress(100, percent, indeterminate)
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setContentIntent(launchAppIntent(context, openTransfersTab = true, requestCode = 11))
            .addAction(0, "Cancel", cancelIntent)
            .addExtras(
                Bundle().apply {
                    putBoolean("android.requestPromotedOngoing", true)
                    putString("android.shortCriticalText", criticalPillText)
                },
            )

        val notification = builder.build()
        applyPlatformLiveUpdateHints(notification, percent, isPausedOnly, isVerifying, criticalPillText)
        return notification
    }

    fun postIncomingTransferNotification(
        context: Context,
        request: IncomingTransferRequest,
        enabled: Boolean,
    ) {
        if (!enabled) return
        ensureChannels(context)
        val acceptIntent = PendingIntent.getBroadcast(
            context,
            20,
            Intent(context, TransferNotificationActionReceiver::class.java).setAction(ACTION_ACCEPT_INCOMING),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val declineIntent = PendingIntent.getBroadcast(
            context,
            21,
            Intent(context, TransferNotificationActionReceiver::class.java).setAction(ACTION_DECLINE_INCOMING),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val notification = NotificationCompat.Builder(context, CHANNEL_REQUESTS)
            .setSmallIcon(R.drawable.ic_trustdrop_notification)
            .setColor(TRUSTDROP_ACCENT)
            .setContentTitle("Incoming file from ${request.senderName}")
            .setContentText("${request.fileName} (${request.fileSizeLabel}) · ${request.senderDeviceName}")
            .setStyle(
                NotificationCompat.BigTextStyle().bigText(
                    "${request.senderName} (${request.senderUsername}) wants to send \"${request.fileName}\" (${request.fileSizeLabel}) via ${request.path.label}.",
                ),
            )
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setAutoCancel(true)
            .setContentIntent(launchAppIntent(context, openTransfersTab = false, requestCode = 22))
            .addAction(0, "Accept", acceptIntent)
            .addAction(0, "Decline", declineIntent)
            .build()

        runCatching {
            context.getSystemService(NotificationManager::class.java)
                ?.notify(NOTIFICATION_ID_INCOMING_REQUEST, notification)
        }
    }

    fun cancelIncomingTransferNotification(context: Context) {
        runCatching {
            context.getSystemService(NotificationManager::class.java)
                ?.cancel(NOTIFICATION_ID_INCOMING_REQUEST)
        }
    }

    fun postTransferEventNotification(
        context: Context,
        transferId: String,
        title: String,
        body: String,
        isError: Boolean,
        enabled: Boolean,
    ) {
        if (!enabled) return
        ensureChannels(context)
        val notification = NotificationCompat.Builder(context, CHANNEL_EVENTS)
            .setSmallIcon(R.drawable.ic_trustdrop_notification)
            .setColor(if (isError) 0xFFDC2626.toInt() else TRUSTDROP_ACCENT)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setCategory(if (isError) NotificationCompat.CATEGORY_ERROR else NotificationCompat.CATEGORY_STATUS)
            .setPriority(if (isError) NotificationCompat.PRIORITY_HIGH else NotificationCompat.PRIORITY_DEFAULT)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setAutoCancel(true)
            .setContentIntent(launchAppIntent(context, openTransfersTab = true, requestCode = 30))
            .build()

        val id = NOTIFICATION_ID_EVENT_BASE + (transferId.hashCode() and 0x0FFF)
        runCatching {
            context.getSystemService(NotificationManager::class.java)?.notify(id, notification)
        }
    }

    private fun launchAppIntent(
        context: Context,
        openTransfersTab: Boolean,
        requestCode: Int,
    ): PendingIntent {
        val intent = Intent(context, MainActivity::class.java)
            .setAction(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)
            .putExtra(EXTRA_OPEN_TRANSFERS, openTransfersTab)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return PendingIntent.getActivity(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    /**
     * Opts the ongoing transfer notification into Android 16+ Promoted Live Updates /
     * Dynamic Island pill hints when the OS supports those APIs cleanly at runtime.
     */
    private fun applyPlatformLiveUpdateHints(
        notification: Notification,
        percent: Int,
        isPaused: Boolean,
        isVerifying: Boolean,
        criticalPillText: String,
    ) {
        notification.extras?.apply {
            putBoolean("android.requestPromotedOngoing", true)
            putString("android.shortCriticalText", criticalPillText)
            putInt("trustdrop_progress_percent", percent)
            putBoolean("trustdrop_transfer_paused", isPaused)
            putBoolean("trustdrop_transfer_verifying", isVerifying)
        }
    }
}
