package com.trustdrop.app

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import com.trustdrop.app.data.ActiveTransfer
import com.trustdrop.app.data.IncomingTransferRequest
import com.trustdrop.app.data.TransferDirection
import com.trustdrop.app.data.TransferPath
import com.trustdrop.app.data.TransferState
import com.trustdrop.app.notifications.TrustDropNotifications
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NotificationWorkflowTest {

    @Test
    fun buildsOngoingLiveUpdateProgressAndEventNotifications() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val manager = context.getSystemService(NotificationManager::class.java)
        val shadowManager = Shadows.shadowOf(manager)

        val active = listOf(
            ActiveTransfer(
                transferId = "tx_live_1",
                fileName = "Demo_Video.mp4",
                fileSizeLabel = "42.0 MB",
                totalBytes = 42_000_000L,
                transferredBytes = 18_900_000L,
                progress = 0.45f,
                speedLabel = "18.2 MB/s",
                etaLabel = "0:02",
                direction = TransferDirection.SENDING,
                peerName = "Alice",
                peerUsername = "@alice",
                deviceName = "Pixel 9",
                path = TransferPath.LAN_DIRECT,
                state = TransferState.TRANSFERRING,
                sha256Preview = "abc123",
            ),
        )

        val progressNotif = TrustDropNotifications.buildOngoingProgressNotification(context, active)
        assertEquals(NotificationCompat.CATEGORY_PROGRESS, progressNotif.category)
        assertTrue((progressNotif.flags and Notification.FLAG_ONGOING_EVENT) != 0)
        assertNotNull(progressNotif.contentIntent)
        assertTrue(progressNotif.extras.getBoolean("android.requestPromotedOngoing"))
        assertEquals("45%", progressNotif.extras.getString("android.shortCriticalText"))
        assertEquals(1, progressNotif.actions?.size)
        assertEquals("Cancel", progressNotif.actions[0].title.toString())

        val req = IncomingTransferRequest(
            requestId = "req_1",
            senderName = "Alice",
            senderUsername = "@alice",
            senderDeviceId = "dev_alice",
            senderDeviceName = "Pixel 9",
            fileName = "Report.pdf",
            fileTypeLabel = "PDF File",
            fileSizeLabel = "2.4 MB",
            totalBytes = 2_400_000L,
            path = TransferPath.WEBRTC_P2P,
            sha256Expected = "sha256:abcd",
        )
        TrustDropNotifications.postIncomingTransferNotification(context, req, enabled = true)
        val incomingPosted = shadowManager.getNotification(TrustDropNotifications.NOTIFICATION_ID_INCOMING_REQUEST)
        assertNotNull(incomingPosted)
        assertEquals(2, incomingPosted.actions?.size)
        assertEquals("Accept", incomingPosted.actions[0].title.toString())
        assertEquals("Decline", incomingPosted.actions[1].title.toString())

        TrustDropNotifications.postTransferEventNotification(
            context = context,
            transferId = "tx_reject_1",
            title = "Transfer declined",
            body = "Alice declined Report.pdf",
            isError = true,
            enabled = true,
        )
        assertTrue(shadowManager.allNotifications.any {
            it.extras.getString(Notification.EXTRA_TITLE) == "Transfer declined"
        })
    }
}
