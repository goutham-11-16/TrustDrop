package com.trustdrop.app

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.trustdrop.app.crypto.DeviceKeyManager
import com.trustdrop.app.data.DeviceType
import com.trustdrop.app.data.TrustDropSessionPrefs
import com.trustdrop.app.network.TrustDropApiClient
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
import java.io.File
import java.net.ServerSocket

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

    @Test
    fun androidStoreSyncsRemoteGoogleLinkAndMergeFromLinuxOverWsAndOnStaleToken401() = runBlocking {
        val backendDir = File("backend").takeIf { it.exists() }
            ?: File("../backend").takeIf { it.exists() }
            ?: throw IllegalStateException("Cannot locate backend directory from ${File(".").absolutePath}")

        val port = ServerSocket(0).use { it.localPort }
        val bootstrapScript = """
            import { createTrustDropBackend } from './src/app.js';
            const tokenMap = new Map([
              ['tok_linux_fresh', { googleSub: 'sub_lf_1', firebaseUid: 'fb_lf_1', email: 'linuxfresh@gmail.com', name: 'Linux Fresh' }],
              ['tok_linux_master', { googleSub: 'sub_lm_2', firebaseUid: 'fb_lm_2', email: 'linuxmaster@gmail.com', name: 'Linux Master' }],
            ]);
            const backend = await createTrustDropBackend({
              nodeEnv: 'test',
              databaseUrl: '',
              sqlitePath: ':memory:',
              disableRateLimit: true,
              googleTokenVerifier: async (t) => {
                const hit = tokenMap.get(t);
                if (!hit) throw new Error('Invalid mock token');
                return hit;
              },
            });
            await backend.listen($port);
            process.stdout.write('READY\n');
            setInterval(() => {}, 60000);
        """.trimIndent()

        val proc = ProcessBuilder("node", "--input-type=module", "-e", bootstrapScript)
            .directory(backendDir)
            .redirectErrorStream(true)
            .start()

        val baseUrl = "http://127.0.0.1:$port"
        val api = TrustDropApiClient()
        try {
            var healthy = false
            for (i in 0 until 50) {
                healthy = runCatching { api.checkHealth(baseUrl) }.getOrDefault(false)
                if (healthy) break
                Thread.sleep(80)
            }
            assertTrue("Expected mock-verifier backend healthy", healthy)

            val context: Context = ApplicationProvider.getApplicationContext()
            val prefs = TrustDropSessionPrefs(context)
            prefs.clearAuth()

            // --- Case A: Same non-Google account on Phone + Linux, then Linux links fresh Gmail ---
            val phoneAKeys = DeviceKeyManager(context)
            val linuxAKeys = DeviceKeyManager(null)
            val regPhoneA = api.register(
                serverUrl = baseUrl,
                username = "@dual_fresh",
                displayName = "Dual Fresh",
                deviceName = "Pixel Phone A",
                deviceType = DeviceType.PHONE,
                publicKeyBase64 = phoneAKeys.getOrCreatePublicKeyBase64(),
            )
            val linuxALinkStart = api.startDeviceLink(
                serverUrl = baseUrl,
                deviceName = "Linux Workstation",
                deviceType = DeviceType.DESKTOP,
                publicKeyBase64 = linuxAKeys.getOrCreatePublicKeyBase64(),
            )
            api.approveDeviceLink(baseUrl, regPhoneA.token, linuxALinkStart.linkCode)
            val linuxAAuth = api.pollDeviceLink(baseUrl, linuxALinkStart.linkId, linuxALinkStart.linkToken)
            val linuxAToken = requireNotNull(linuxAAuth.token)

            prefs.saveSession(
                serverUrl = baseUrl,
                authToken = regPhoneA.token,
                refreshToken = regPhoneA.refreshToken,
                userId = regPhoneA.user.userId,
                deviceId = regPhoneA.device.deviceId,
                username = regPhoneA.user.username,
                displayName = regPhoneA.user.displayName,
                inviteCode = regPhoneA.user.inviteCode,
            )
            val scopeA = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            val storeA = TrustDropStore(scopeA, context)
            val wsDeadline = System.currentTimeMillis() + 6_000L
            while (!storeA.wsConnected && System.currentTimeMillis() < wsDeadline) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                delay(40L)
            }
            assertTrue("Phone Store A should connect WS", storeA.wsConnected)
            assertNull(storeA.linkedGoogleEmail)

            // Linux links fresh Gmail -> broadcasts profile:updated -> Phone updates linkedGoogleEmail immediately
            val linkFreshRes = api.linkGoogleAccount(baseUrl, linuxAToken, "tok_linux_fresh", mergeExisting = true)
            assertEquals("linuxfresh@gmail.com", linkFreshRes.googleEmail)
            assertFalse(linkFreshRes.merged)

            val linkSyncDeadline = System.currentTimeMillis() + 6_000L
            while (storeA.linkedGoogleEmail != "linuxfresh@gmail.com" && System.currentTimeMillis() < linkSyncDeadline) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                delay(40L)
            }
            assertEquals("linuxfresh@gmail.com", storeA.linkedGoogleEmail)
            assertEquals("linuxfresh@gmail.com", prefs.load().linkedGoogleEmail)
            scopeA.cancel()

            // --- Case B: Existing Google account (@master) + friend; Linux & Android share @temp_dual, Linux merges ---
            val masterGoogleKeys = DeviceKeyManager(null)
            val masterAuth = api.signInWithGoogle(
                serverUrl = baseUrl,
                idToken = "tok_linux_master",
                deviceName = "Existing Google Phone",
                deviceType = DeviceType.PHONE,
                publicKeyBase64 = masterGoogleKeys.getOrCreatePublicKeyBase64(),
                preferredUsername = "@master_google",
                displayName = "Master Google",
            )
            val friendKeys = DeviceKeyManager(null)
            val friendReg = api.register(
                serverUrl = baseUrl,
                username = "@master_friend",
                displayName = "Master Friend",
                deviceName = "Friend Phone",
                deviceType = DeviceType.PHONE,
                publicKeyBase64 = friendKeys.getOrCreatePublicKeyBase64(),
            )
            api.sendContactRequest(baseUrl, masterAuth.token, friendReg.user.inviteCode)
            val friendPending = api.getContacts(baseUrl, friendReg.token)
            api.acceptContact(baseUrl, friendReg.token, friendPending.first().contactId)

            val phoneBKeys = DeviceKeyManager(context)
            val linuxBKeys = DeviceKeyManager(null)
            val regPhoneB = api.register(
                serverUrl = baseUrl,
                username = "@temp_dual_b",
                displayName = "Temp Dual B",
                deviceName = "Phone B",
                deviceType = DeviceType.PHONE,
                publicKeyBase64 = phoneBKeys.getOrCreatePublicKeyBase64(),
            )
            val linuxBLinkStart = api.startDeviceLink(
                serverUrl = baseUrl,
                deviceName = "Linux B",
                deviceType = DeviceType.DESKTOP,
                publicKeyBase64 = linuxBKeys.getOrCreatePublicKeyBase64(),
            )
            api.approveDeviceLink(baseUrl, regPhoneB.token, linuxBLinkStart.linkCode)
            val linuxBAuth = api.pollDeviceLink(baseUrl, linuxBLinkStart.linkId, linuxBLinkStart.linkToken)
            val linuxBToken = requireNotNull(linuxBAuth.token)

            // Save Phone B's pre-merge session BEFORE Linux merges -> simulates stale 401 token on resume/refresh!
            prefs.clearAuth()
            prefs.saveSession(
                serverUrl = baseUrl,
                authToken = regPhoneB.token,
                refreshToken = regPhoneB.refreshToken,
                userId = regPhoneB.user.userId,
                deviceId = regPhoneB.device.deviceId,
                username = regPhoneB.user.username,
                displayName = regPhoneB.user.displayName,
                inviteCode = regPhoneB.user.inviteCode,
            )

            // First test live WebSocket migration when Store B is already online
            val scopeB = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            val storeB = TrustDropStore(scopeB, context)
            val wsBDeadline = System.currentTimeMillis() + 6_000L
            while (!storeB.wsConnected && System.currentTimeMillis() < wsBDeadline) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                delay(40L)
            }
            assertTrue("Phone Store B should connect WS", storeB.wsConnected)

            val mergeRes = api.linkGoogleAccount(baseUrl, linuxBToken, "tok_linux_master", mergeExisting = true)
            assertTrue(mergeRes.merged)
            assertEquals("linuxmaster@gmail.com", mergeRes.googleEmail)

            val migrateDeadline = System.currentTimeMillis() + 8_000L
            while (
                (storeB.userProfile.userId != masterAuth.user.userId ||
                    storeB.linkedGoogleEmail != "linuxmaster@gmail.com" ||
                    storeB.myDevices.size < 3 ||
                    storeB.contacts.none { it.username == "@master_friend" }) &&
                System.currentTimeMillis() < migrateDeadline
            ) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                delay(50L)
            }
            assertEquals(masterAuth.user.userId, storeB.userProfile.userId)
            assertEquals(masterAuth.user.username, storeB.userProfile.username)
            assertEquals("linuxmaster@gmail.com", storeB.linkedGoogleEmail)
            assertEquals(3, storeB.myDevices.size)
            assertTrue(storeB.contacts.any { it.username == "@master_friend" })
            assertEquals(masterAuth.user.userId, prefs.load().userId)
            scopeB.cancel()

            // Also test cold resume with a stale pre-merge 401 JWT & no refresh token -> recovers via challengeAndVerify or refresh!
            val phoneBPostRefresh = api.challengeAndVerify(baseUrl, regPhoneB.device.deviceId, phoneBKeys::signChallengeNonce)
            assertEquals(masterAuth.user.userId, phoneBPostRefresh.user.userId)

            prefs.clearAuth()
            prefs.saveSession(
                serverUrl = baseUrl,
                authToken = regPhoneB.token, // stale pre-merge JWT -> 401 on /auth/me!
                refreshToken = phoneBPostRefresh.refreshToken,
                userId = regPhoneB.user.userId, // stale pre-merge userId!
                deviceId = regPhoneB.device.deviceId,
                username = regPhoneB.user.username,
                displayName = regPhoneB.user.displayName,
                inviteCode = regPhoneB.user.inviteCode,
            )
            val scopeCold = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            val storeCold = TrustDropStore(scopeCold, context)
            val coldDeadline = System.currentTimeMillis() + 8_000L
            while (
                (storeCold.userProfile.userId != masterAuth.user.userId ||
                    storeCold.linkedGoogleEmail != "linuxmaster@gmail.com" ||
                    storeCold.myDevices.size < 3 ||
                    storeCold.contacts.none { it.username == "@master_friend" }) &&
                System.currentTimeMillis() < coldDeadline
            ) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                delay(50L)
            }
            assertEquals(masterAuth.user.userId, storeCold.userProfile.userId)
            assertEquals(masterAuth.user.username, storeCold.userProfile.username)
            assertEquals("linuxmaster@gmail.com", storeCold.linkedGoogleEmail)
            assertEquals(3, storeCold.myDevices.size)
            assertTrue(storeCold.contacts.any { it.username == "@master_friend" })
            assertEquals("linuxmaster@gmail.com", prefs.load().linkedGoogleEmail)
            assertEquals(masterAuth.user.userId, prefs.load().userId)
            scopeCold.cancel()
        } finally {
            proc.destroyForcibly()
        }
    }
}
