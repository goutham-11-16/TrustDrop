package com.trustdrop.app

import com.trustdrop.app.crypto.DeviceKeyManager
import com.trustdrop.app.data.DeviceType
import com.trustdrop.app.data.TransferPermission
import com.trustdrop.app.network.TrustDropApiClient
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BackendIntegrationTest {

    @Test
    fun kotlinClientTalksToLiveNodeBackendEndToEnd(): Unit = runBlocking {
        val backendDir = File("backend").takeIf { it.exists() }
            ?: File("../backend").takeIf { it.exists() }
            ?: throw IllegalStateException("Cannot locate backend directory from ${File(".").absolutePath}")

        val port = ServerSocket(0).use { it.localPort }
        val tempDb = File.createTempFile("trustdrop-android-int-", ".db")
        tempDb.delete()

        val proc = ProcessBuilder("node", "src/server.js")
            .directory(backendDir)
            .apply {
                environment()["PORT"] = port.toString()
                environment()["SQLITE_PATH"] = tempDb.absolutePath
                environment()["DATABASE_URL"] = ""
                environment()["TOKEN_SECRET"] = "android-integration-secret-32-bytes"
                environment()["DISABLE_RATE_LIMIT"] = "true"
            }
            .start()

        val baseUrl = "http://127.0.0.1:$port"
        val api = TrustDropApiClient()
        try {
            // Wait until Node backend responds healthy
            var healthy = false
            for (i in 0 until 40) {
                healthy = runCatching { api.checkHealth(baseUrl) }.getOrDefault(false)
                if (healthy) break
                Thread.sleep(75)
            }
            assertTrue("Expected live backend health=true", healthy)

            val keysA = DeviceKeyManager(null)
            val keysB = DeviceKeyManager(null)

            val suffix = (System.currentTimeMillis() % 10000).toInt()
            val regA = api.register(
                serverUrl = baseUrl,
                username = "kt_alice_$suffix",
                displayName = "Alice KT",
                deviceName = "Pixel 9 KT",
                deviceType = DeviceType.PHONE,
                publicKeyBase64 = keysA.getOrCreatePublicKeyBase64(),
            )
            val regB = api.register(
                serverUrl = baseUrl,
                username = "kt_bob_$suffix",
                displayName = "Bob KT",
                deviceName = "OnePlus KT",
                deviceType = DeviceType.PHONE,
                publicKeyBase64 = keysB.getOrCreatePublicKeyBase64(),
            )

            // Verify Ed25519 challenge-response signature + refresh token rotation from Kotlin!
            val reAuthA = api.challengeAndVerify(baseUrl, regA.device.deviceId, keysA::signChallengeNonce)
            assertEquals(regA.user.userId, reAuthA.user.userId)
            val refreshedA = api.refreshTokens(baseUrl, reAuthA.refreshToken!!)
            assertTrue(refreshedA.token.isNotBlank())

            // Full Android TV QR pairing flow from Kotlin client: TV starts session -> Alice claims QR -> TV polls paired token
            val tvKeys = DeviceKeyManager(null)
            val tvSessJson = okhttp3.OkHttpClient().newCall(
                okhttp3.Request.Builder()
                    .url("$baseUrl/api/v1/devices/tv-pair/session")
                    .post(
                        JSONObject()
                            .put("tvName", "Kotlin Lounge TV")
                            .put("publicKey", tvKeys.getOrCreatePublicKeyBase64())
                            .toString()
                            .toRequestBody("application/json; charset=utf-8".toMediaType()),
                    )
                    .build(),
            ).execute().use { res -> JSONObject(res.body!!.string()) }
            val pairToken = tvSessJson.getString("pairToken")
            val claimedTv = api.claimTvPair(baseUrl, refreshedA.token, pairToken, "Kotlin Lounge TV")
            assertEquals(DeviceType.ANDROID_TV, claimedTv.type)

            // Contact request + accept + group create from Kotlin
            api.sendContactRequest(baseUrl, refreshedA.token, regB.user.inviteCode)
            val bContacts = api.getContacts(baseUrl, regB.token)
            assertEquals(1, bContacts.size)
            api.acceptContact(baseUrl, regB.token, bContacts.first().contactId)

            val aContacts = api.getContacts(baseUrl, refreshedA.token)
            api.patchContact(baseUrl, refreshedA.token, aContacts.first().contactId, transferPermission = TransferPermission.ALWAYS_ACCEPT)

            val grp = api.createGroup(baseUrl, refreshedA.token, "KT Sync Group", "Kotlin E2E", listOf(regB.user.userId))
            assertEquals(2, grp.members.size)

            // Open WebSockets from Kotlin client & verify session:ready + transfer:offer/chunk/complete relay + history!
            val wsReadyA = CountDownLatch(1)
            val wsReadyB = CountDownLatch(1)
            val completeArrivedB = CountDownLatch(1)

            val wsA = api.openWebSocket(
                serverUrl = baseUrl,
                token = refreshedA.token,
                onOpen = {},
                onFrame = { if (it.optString("type") == "session:ready") wsReadyA.countDown() },
                onClosed = { _, _ -> },
                onFailure = {},
            )
            val wsB = api.openWebSocket(
                serverUrl = baseUrl,
                token = regB.token,
                onOpen = {},
                onFrame = { frame ->
                    when (frame.optString("type")) {
                        "session:ready" -> wsReadyB.countDown()
                        "transfer:complete" -> completeArrivedB.countDown()
                    }
                },
                onClosed = { _, _ -> },
                onFailure = {},
            )

            assertTrue(wsReadyA.await(4, TimeUnit.SECONDS))
            assertTrue(wsReadyB.await(4, TimeUnit.SECONDS))

            val txId = "tx_kt_$suffix"
            assertTrue(
                wsA.send(
                    JSONObject()
                        .put("type", "transfer:offer")
                        .put("transferId", txId)
                        .put("targetDeviceId", regB.device.deviceId)
                        .put("payload", JSONObject().put("fileName", "hello_from_kotlin.txt").put("fileSizeBytes", 12).put("transferPath", "TURN_RELAY"))
                        .toString(),
                ),
            )
            assertTrue(
                wsA.send(
                    JSONObject()
                        .put("type", "transfer:chunk")
                        .put("transferId", txId)
                        .put("targetDeviceId", regB.device.deviceId)
                        .put("payload", JSONObject().put("index", 0).put("totalChunks", 1).put("dataB64", "aGVsbG8ga290bGlu"))
                        .toString(),
                ),
            )
            assertTrue(
                wsA.send(
                    JSONObject()
                        .put("type", "transfer:complete")
                        .put("transferId", txId)
                        .put("targetDeviceId", regB.device.deviceId)
                        .put(
                            "payload",
                            JSONObject()
                                .put("fileName", "hello_from_kotlin.txt")
                                .put("fileSizeBytes", 12)
                                .put("sha256Hash", "sha256:0123456789abcdef")
                                .put("transferPath", "TURN_RELAY")
                                .put("sha256Verified", true),
                        )
                        .toString(),
                ),
            )
            assertTrue(completeArrivedB.await(4, TimeUnit.SECONDS))

            val hist = api.getHistory(baseUrl, refreshedA.token)
            assertTrue(hist.any { it.fileName == "hello_from_kotlin.txt" && it.sha256Verified })

            // Verify 30-day scheduled deletion + returning within 30 days terminates deletion & preserves data
            val delSched = api.requestDataDeletion(
                serverUrl = baseUrl,
                token = refreshedA.token,
                scope = "FULL_ACCOUNT",
                confirmUsername = regA.user.username,
                reason = "Testing grace window",
            )
            assertTrue(delSched.scheduledForPermanentDeletion)
            assertEquals(30, delSched.gracePeriodDays)
            assertTrue(!delSched.deletionScheduledFor.isNullOrBlank())

            val recoveredA = api.recoverWithKey(
                serverUrl = baseUrl,
                usernameOrHandle = regA.user.username,
                recoveryKey = regA.recoveryKey!!,
                deviceName = "Restored Pixel",
                deviceType = DeviceType.PHONE,
                publicKeyBase64 = DeviceKeyManager(null).getOrCreatePublicKeyBase64(),
            )
            assertTrue(recoveredA.deletionCancelledOnLogin)
            assertTrue(!recoveredA.previousDeletionScheduledFor.isNullOrBlank())
            val histAfterReturn = api.getHistory(baseUrl, recoveredA.token)
            assertTrue(histAfterReturn.any { it.fileName == "hello_from_kotlin.txt" })

            wsA.close(1000, "done")
            wsB.close(1000, "done")
            Unit
        } finally {
            proc.destroyForcibly()
            proc.waitFor()
            tempDb.delete()
            File("${tempDb.absolutePath}-wal").delete()
            File("${tempDb.absolutePath}-shm").delete()
        }
    }
}
