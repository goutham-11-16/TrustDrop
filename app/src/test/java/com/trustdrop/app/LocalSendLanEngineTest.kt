package com.trustdrop.app

import com.trustdrop.app.transfer.DriveFinalizationResult
import com.trustdrop.app.transfer.DriveResumeStorage
import com.trustdrop.app.transfer.LanReceiverSession
import com.trustdrop.app.transfer.LocalSendLanClient
import com.trustdrop.app.transfer.LocalSendLanConstants
import com.trustdrop.app.transfer.LocalSendLanServer
import com.trustdrop.app.transfer.LocalSendLanUploadStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LocalSendLanEngineTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun sha256Prefixed(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return "sha256:" + digest.joinToString("") { "%02x".format(it) }
    }

    @Test
    fun loopbackStreamingTransferVerifiesSha256ByteForByte() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val payload = Random(42).nextBytes(1_536 * 1024) // 1.5 MiB
        val expectedHash = sha256Prefixed(payload)
        val rxDir = tempFolder.newFolder("rx_full")
        val sourceFile = tempFolder.newFile("source.bin").apply { writeBytes(payload) }

        val storage = DriveResumeStorage(
            rxPartsDir = rxDir,
            senderDeviceId = "dev_sender",
            fileName = "source.bin",
            totalBytes = payload.size.toLong(),
            expectedHash = expectedHash,
        )

        val sessions = ConcurrentHashMap<String, LanReceiverSession>()
        val finalized = AtomicInteger(0)
        val lastProgress = AtomicLong(0L)
        val server = LocalSendLanServer(
            scope = scope,
            deviceIdProvider = { "dev_receiver" },
            deviceNameProvider = { "Test Receiver" },
            sessionLookup = { txId -> sessions[txId] },
            uiDispatcher = Dispatchers.Unconfined,
        )
        try {
            val port = server.ensureStarted()
            val txId = "tx_loopback_1"
            val token = "tok_secret_1"
            sessions[txId] = LanReceiverSession(
                transferId = txId,
                expectedToken = token,
                expectedHash = expectedHash,
                totalBytes = payload.size.toLong(),
                storage = storage,
                autoVerifySha256 = true,
                onConnected = {},
                onProgress = { done, _ -> lastProgress.set(done) },
                isCancelled = { false },
                isPaused = { false },
                onFinalizeAndVerify = {
                    finalized.incrementAndGet()
                    DriveFinalizationResult(sha256Verified = true, savedToLabel = "Downloads/source.bin")
                },
                onCancelledBySender = {},
            )
            server.registerTransferToken(txId, token)

            val result = LocalSendLanClient.uploadFile(
                ips = listOf("127.0.0.1"),
                port = port,
                txId = txId,
                token = token,
                fileSizeBytes = payload.size.toLong(),
                openInputStream = { FileInputStream(sourceFile) },
                isPaused = { false },
                isCancelled = { false },
                onConnected = {},
                onProgress = { _, _ -> },
                uiDispatcher = Dispatchers.Unconfined,
            )

            assertEquals(LocalSendLanUploadStatus.DELIVERED, result.status)
            assertEquals(1, finalized.get())
            assertEquals(payload.size.toLong(), lastProgress.get())
            assertArrayEquals(payload, storage.partFile.readBytes())
        } finally {
            server.close()
            scope.cancel()
        }
    }

    @Test
    fun retriesAutomaticallyAfterHttp422ChecksumMismatch() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val goodPayload = Random(99).nextBytes(700 * 1024)
        val badPayload = goodPayload.copyOf().also { it[100] = (it[100].toInt() xor 0xFF).toByte() }
        val expectedHash = sha256Prefixed(goodPayload)
        val rxDir = tempFolder.newFolder("rx_422")
        val storage = DriveResumeStorage(
            rxPartsDir = rxDir,
            senderDeviceId = "dev_sender",
            fileName = "retry.bin",
            totalBytes = goodPayload.size.toLong(),
            expectedHash = expectedHash,
        )

        val sessions = ConcurrentHashMap<String, LanReceiverSession>()
        val finalized = AtomicInteger(0)
        val server = LocalSendLanServer(
            scope = scope,
            deviceIdProvider = { "dev_receiver" },
            deviceNameProvider = { "Test Receiver" },
            sessionLookup = { txId -> sessions[txId] },
            uiDispatcher = Dispatchers.Unconfined,
        )
        try {
            val port = server.ensureStarted()
            val txId = "tx_422_retry"
            val token = "tok_422_retry"
            sessions[txId] = LanReceiverSession(
                transferId = txId,
                expectedToken = token,
                expectedHash = expectedHash,
                totalBytes = goodPayload.size.toLong(),
                storage = storage,
                autoVerifySha256 = true,
                onConnected = {},
                onProgress = { _, _ -> },
                isCancelled = { false },
                isPaused = { false },
                onFinalizeAndVerify = {
                    finalized.incrementAndGet()
                    DriveFinalizationResult(sha256Verified = true, savedToLabel = "Downloads/retry.bin")
                },
                onCancelledBySender = {},
            )
            server.registerTransferToken(txId, token)

            val streamAttempt = AtomicInteger(0)
            val result = LocalSendLanClient.uploadFile(
                ips = listOf("127.0.0.1"),
                port = port,
                txId = txId,
                token = token,
                fileSizeBytes = goodPayload.size.toLong(),
                openInputStream = {
                    val idx = streamAttempt.incrementAndGet()
                    if (idx == 1) ByteArrayInputStream(badPayload) else ByteArrayInputStream(goodPayload)
                },
                isPaused = { false },
                isCancelled = { false },
                onConnected = {},
                onProgress = { _, _ -> },
                uiDispatcher = Dispatchers.Unconfined,
            )

            assertEquals(LocalSendLanUploadStatus.DELIVERED, result.status)
            assertEquals(2, streamAttempt.get())
            assertTrue(2 <= LocalSendLanConstants.MAX_UPLOAD_ATTEMPTS)
            assertEquals(1, finalized.get())
            assertArrayEquals(goodPayload, storage.partFile.readBytes())
        } finally {
            server.close()
            scope.cancel()
        }
    }

    @Test
    fun resumesInterruptedTransferFromExactContiguousOffset() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val payload = Random(7).nextBytes(600 * 1024)
        val expectedHash = sha256Prefixed(payload)
        val rxDir = tempFolder.newFolder("rx_resume")
        val storage = DriveResumeStorage(
            rxPartsDir = rxDir,
            senderDeviceId = "dev_sender",
            fileName = "resumed.bin",
            totalBytes = payload.size.toLong(),
            expectedHash = expectedHash,
        )

        // Pre-populate first chunk using DriveResumeStorage and verify exact contiguous resume offset
        val firstChunk = payload.copyOfRange(0, storage.chunkSize)
        storage.openContiguousHandle(0L).write(firstChunk)
        storage.markContiguousBytesWritten(storage.chunkSize.toLong(), forcePersist = true)
        storage.flushAndClose()
        assertEquals(storage.chunkSize.toLong(), storage.contiguousCompletedOffset())

        val sessions = ConcurrentHashMap<String, LanReceiverSession>()
        val observedConnectOffset = AtomicLong(-1L)
        val finalized = AtomicInteger(0)
        val server = LocalSendLanServer(
            scope = scope,
            deviceIdProvider = { "dev_receiver" },
            deviceNameProvider = { "Test Receiver" },
            sessionLookup = { txId -> sessions[txId] },
            uiDispatcher = Dispatchers.Unconfined,
        )
        try {
            val port = server.ensureStarted()
            val txId = "tx_resume_1"
            val token = "tok_resume_1"
            sessions[txId] = LanReceiverSession(
                transferId = txId,
                expectedToken = token,
                expectedHash = expectedHash,
                totalBytes = payload.size.toLong(),
                storage = storage,
                autoVerifySha256 = true,
                onConnected = {},
                onProgress = { _, _ -> },
                isCancelled = { false },
                isPaused = { false },
                onFinalizeAndVerify = {
                    finalized.incrementAndGet()
                    DriveFinalizationResult(sha256Verified = true, savedToLabel = "Downloads/resumed.bin")
                },
                onCancelledBySender = {},
            )
            server.registerTransferToken(txId, token)

            val result = LocalSendLanClient.uploadFile(
                ips = listOf("127.0.0.1"),
                port = port,
                txId = txId,
                token = token,
                fileSizeBytes = payload.size.toLong(),
                openInputStream = { ByteArrayInputStream(payload) },
                isPaused = { false },
                isCancelled = { false },
                onConnected = { offset -> observedConnectOffset.set(offset) },
                onProgress = { _, _ -> },
                uiDispatcher = Dispatchers.Unconfined,
            )

            assertEquals(storage.chunkSize.toLong(), observedConnectOffset.get())
            assertEquals(LocalSendLanUploadStatus.DELIVERED, result.status)
            assertEquals(1, finalized.get())
            assertArrayEquals(payload, storage.partFile.readBytes())
        } finally {
            server.close()
            scope.cancel()
        }
    }

    @Test
    fun rejectsUnauthorizedTokenWithHandshakeFailed() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val payload = "hello".toByteArray()
        val rxDir = tempFolder.newFolder("rx_unauth")
        val storage = DriveResumeStorage(
            rxPartsDir = rxDir,
            senderDeviceId = "dev_sender",
            fileName = "secret.txt",
            totalBytes = payload.size.toLong(),
            expectedHash = sha256Prefixed(payload),
        )
        val sessions = ConcurrentHashMap<String, LanReceiverSession>()
        val server = LocalSendLanServer(
            scope = scope,
            deviceIdProvider = { "dev_receiver" },
            deviceNameProvider = { "Test Receiver" },
            sessionLookup = { txId -> sessions[txId] },
            uiDispatcher = Dispatchers.Unconfined,
        )
        try {
            val port = server.ensureStarted()
            val txId = "tx_auth_check"
            sessions[txId] = LanReceiverSession(
                transferId = txId,
                expectedToken = "valid_secret_token",
                expectedHash = sha256Prefixed(payload),
                totalBytes = payload.size.toLong(),
                storage = storage,
                autoVerifySha256 = true,
                onConnected = {},
                onProgress = { _, _ -> },
                isCancelled = { false },
                isPaused = { false },
                onFinalizeAndVerify = { DriveFinalizationResult(true, "Downloads/secret.txt") },
                onCancelledBySender = {},
            )
            server.registerTransferToken(txId, "valid_secret_token")

            val result = LocalSendLanClient.uploadFile(
                ips = listOf("127.0.0.1"),
                port = port,
                txId = txId,
                token = "wrong_attacker_token",
                fileSizeBytes = payload.size.toLong(),
                openInputStream = { ByteArrayInputStream(payload) },
                isPaused = { false },
                isCancelled = { false },
                onConnected = {},
                onProgress = { _, _ -> },
                uiDispatcher = Dispatchers.Unconfined,
            )

            assertEquals(LocalSendLanUploadStatus.HANDSHAKE_FAILED, result.status)
        } finally {
            server.close()
            scope.cancel()
        }
    }
}
