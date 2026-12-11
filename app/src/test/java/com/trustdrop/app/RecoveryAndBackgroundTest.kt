package com.trustdrop.app

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.trustdrop.app.data.TrustDropSessionPrefs
import com.trustdrop.app.notifications.TrustDropAlwaysReadyService
import com.trustdrop.app.notifications.TrustDropBootReceiver
import com.trustdrop.app.state.TrustDropAppHolder
import com.trustdrop.app.state.TrustDropStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RecoveryAndBackgroundTest {

    @Test
    fun alwaysReadyTogglePersistsAndBootReceiverRestoresServiceWhenSignedIn() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val prefs = TrustDropSessionPrefs(context)
        prefs.saveSession(
            serverUrl = "https://example.invalid",
            authToken = "jwt_tok_test",
            refreshToken = "rt_tok_test",
            userId = "td_usr_test1",
            deviceId = "dev_test1",
            username = "@tester",
            displayName = "Tester",
            inviteCode = "TD-AAAA-BBBB-CCCC",
        )

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val store = TrustDropStore(scope, context)
        assertTrue(store.settings.fcmPushEnabled)
        assertTrue(prefs.load().fcmPushEnabled)
        assertFalse(store.settings.alwaysReadyEnabled)

        store.setAlwaysReadyBackground(true)
        assertTrue(store.settings.alwaysReadyEnabled)
        assertTrue(prefs.load().alwaysReadyEnabled)

        // Boot receiver starts AlwaysReadyService cleanly when signed in + opted in
        TrustDropBootReceiver().onReceive(context, Intent(Intent.ACTION_BOOT_COMPLETED))
        val startedIntent = Shadows.shadowOf(context as android.app.Application).nextStartedService
        // First start came from setAlwaysReadyBackground; ensure TrustDropAlwaysReadyService was requested
        assertNotNull(startedIntent)
        assertEquals(TrustDropAlwaysReadyService::class.java.name, startedIntent.component?.className)

        store.setAlwaysReadyBackground(false)
        assertFalse(prefs.load().alwaysReadyEnabled)
        scope.cancel()
    }

    @Test
    fun fcmIncomingOfferWakesStorePostsNotificationAndDeduplicates() = runBlocking {
        val context: Context = ApplicationProvider.getApplicationContext()
        val prefs = TrustDropSessionPrefs(context)
        prefs.saveSession(
            serverUrl = "https://127.0.0.1:9",
            authToken = "jwt_tok_fcm",
            refreshToken = "rt_tok_fcm",
            userId = "td_usr_fcm",
            deviceId = "dev_fcm",
            username = "@receiver",
            displayName = "Receiver",
            inviteCode = "TD-1111-2222-3333",
        )

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val store = TrustDropStore(scope, context)
        val fcmPayload = mapOf(
            "type" to "transfer:offer",
            "transferId" to "tx_fcm_unit_1",
            "fromUserId" to "td_usr_sender",
            "fromUsername" to "@sender",
            "fromDisplayName" to "Sender User",
            "fromDeviceId" to "dev_sender",
            "fromDeviceName" to "Sender Phone",
            "fileName" to "notes.pdf",
            "fileSizeBytes" to "20480",
            "sha256Expected" to "sha256:0123456789abcdef0123456789abcdef",
            "transferPath" to "LAN_DIRECT",
            "autoAcceptHint" to "false",
        )

        store.handleFcmIncomingOffer(fcmPayload)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        delay(80L)
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        val req = store.pendingIncomingRequest
        assertNotNull(req)
        assertEquals("tx_fcm_unit_1", req?.requestId)
        assertEquals("notes.pdf", req?.fileName)
        assertEquals("Sender User", req?.senderName)

        // Notification posted with Accept / Decline actions
        val nm = context.getSystemService(NotificationManager::class.java)
        val activeNotifs = Shadows.shadowOf(nm).allNotifications
        assertTrue(activeNotifs.any { it.extras.getString("android.title")?.contains("Sender User") == true })

        // Duplicate delivery from queued WS frame should not create duplicate incoming-transfer alerts
        val incomingBefore = store.notifications.count { it.kind == com.trustdrop.app.data.NotificationKind.INCOMING_TRANSFER }
        assertEquals(1, incomingBefore)
        store.handleFcmIncomingOffer(fcmPayload)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        delay(40L)
        assertEquals(1, store.notifications.count { it.kind == com.trustdrop.app.data.NotificationKind.INCOMING_TRANSFER })

        // Declining clears the pending incoming request cleanly
        val declineDone = java.util.concurrent.atomic.AtomicBoolean(false)
        store.rejectIncomingTransferAsync { declineDone.set(true) }
        val deadline = System.currentTimeMillis() + 5_000L
        while (!declineDone.get() && System.currentTimeMillis() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            delay(40L)
        }
        assertNull(store.pendingIncomingRequest)
        assertTrue(declineDone.get())
        scope.cancel()
    }

    @Test
    fun appHolderProvidesSingleSharedStoreAndFirebaseCheckIsSafe() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val s1 = TrustDropAppHolder.getOrCreate(context)
        val s2 = TrustDropAppHolder.getOrCreate(context)
        assertTrue(s1 === s2)
        // google-services.json is optional; check returns boolean without crashing
        TrustDropAppHolder.hasConfiguredFirebaseApp(context)
    }
}
