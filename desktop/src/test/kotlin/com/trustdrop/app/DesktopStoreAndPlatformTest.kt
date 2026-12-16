package com.trustdrop.app

import com.trustdrop.app.crypto.DeviceKeyManager
import com.trustdrop.app.data.AppSettingsState
import com.trustdrop.app.data.FileCategory
import com.trustdrop.app.data.TrustDropSessionPrefs
import com.trustdrop.app.data.TransferPath
import com.trustdrop.app.platform.LinuxFilePicker
import com.trustdrop.app.transfer.ChunkBitmap
import com.trustdrop.app.transfer.DriveChannel
import com.trustdrop.app.transfer.DriveChunker
import com.trustdrop.app.transfer.DriveConstants
import com.trustdrop.app.transfer.DriveFinalizationResult
import com.trustdrop.app.transfer.DriveFrame
import com.trustdrop.app.transfer.DriveResumeStorage
import com.trustdrop.app.transfer.DriveSendOutcome
import com.trustdrop.app.transfer.DriveSessionDriver
import com.trustdrop.app.transfer.DriveWireCodec
import com.trustdrop.app.ui.theme.ThemeMode
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Base64
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

class DesktopStoreAndPlatformTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun deviceKeyManagerGeneratesAndSignsEd25519Challenge() {
        val dir = tempFolder.newFolder("keys")
        val km = DeviceKeyManager(dataDir = dir)
        val pubB64 = km.getOrCreatePublicKeyBase64()
        val pubBytes = Base64.getDecoder().decode(pubB64)
        assertEquals(32, pubBytes.size)
        assertTrue(km.getFingerprint().startsWith("ED25519: "))

        val sigB64 = km.signChallengeNonce("nonce_linux_123")
        val sigBytes = Base64.getDecoder().decode(sigB64)
        assertEquals(64, sigBytes.size)

        // Reload from disk preserves exact same public key
        val kmReloaded = DeviceKeyManager(dataDir = dir)
        assertEquals(pubB64, kmReloaded.getOrCreatePublicKeyBase64())
    }

    @Test
    fun sessionPrefsPersistsDesktopSettingsAndAuthCleanly() {
        val cfg = tempFolder.newFolder("cfg")
        val data = tempFolder.newFolder("data")
        val prefs = TrustDropSessionPrefs(configDir = cfg, dataDir = data)

        prefs.saveSession(
            serverUrl = "https://3000-agrfsfzpytccx5pfvelbqk77cu.instabox.tech",
            authToken = "jwt_abc",
            refreshToken = "rt_xyz",
            userId = "td_usr_1",
            deviceId = "dev_linux_1",
            username = "@linuxfox_1234",
            displayName = "Linux Tester",
            inviteCode = "TD-ABCD-1234",
        )
        prefs.saveLinkedGoogleEmail("tester@gmail.com")
        prefs.saveSettings(
            AppSettingsState(
                themeMode = ThemeMode.LIGHT,
                liquidGlassEnabled = false,
                autoAcceptOwnDevices = true,
                minimizeToTrayOnClose = false,
                saveDirectoryPath = data.absolutePath,
            ),
        )

        val loaded = prefs.load()
        assertTrue(loaded.hasSession)
        assertEquals("dev_linux_1", loaded.deviceId)
        assertEquals("tester@gmail.com", loaded.linkedGoogleEmail)
        assertEquals(ThemeMode.LIGHT, loaded.themeMode)
        assertFalse(loaded.liquidGlassEnabled)
        assertTrue(loaded.autoAcceptOwnDevices)
        assertFalse(loaded.minimizeToTrayOnClose)
        assertEquals(data.absolutePath, loaded.saveDirectoryPath)

        prefs.clearAuth()
        val afterClear = prefs.load()
        assertFalse(afterClear.hasSession)
        assertNull(afterClear.linkedGoogleEmail)
    }

    @Test
    fun filePickerMapsCategoriesAndDriveWireCodecRoundTrips() {
        val sample = File(tempFolder.newFolder("files"), "report.pdf").apply {
            writeBytes(ByteArray(2048) { 7 })
        }
        val items = LinuxFilePicker.toPickedFileItems(listOf(sample))
        assertEquals(1, items.size)
        assertEquals(FileCategory.DOCUMENT, items.first().category)
        assertEquals(2048L, items.first().sizeBytes)

        val frame = DriveFrame.Chunk(
            transferId = "tx_1",
            index = 0,
            subOffset = 0,
            chunkTotalLength = 2048,
            data = byteArrayOf(1, 2, 3, 4),
        )
        val encoded = DriveWireCodec.encode(frame)
        val decoded = DriveWireCodec.decode(encoded) as? DriveFrame.Chunk
        assertNotNull(decoded)
        assertEquals("tx_1", decoded?.transferId)
        assertEquals(4, decoded?.data?.size)

        val bm = ChunkBitmap(10)
        bm.set(3)
        assertFalse(bm.allSet())
        assertEquals(1, bm.count())
        assertEquals(9, bm.missingIndices().size)
        assertTrue(DriveChunker.selectChunkSize(1024L * 1024L) > 0)
    }

    @Test
    fun lanNetworkDiscoversAtLeastOneIpv4OrHandlesLoopbackCleanly() {
        val ips = com.trustdrop.app.transfer.LocalSendLanNetwork.collectLocalLanIpv4s()
        // All returned IPs must be valid non-empty IPv4 strings
        ips.forEach { ip ->
            assertTrue("Expected IPv4 address, got $ip", ip.count { it == '.' } == 3)
        }
    }

    @Test
    fun frameAckCodecRoundTripsAndBitmapTracksHighestContiguousIndex() {
        val ack = DriveFrame.FrameAck(transferId = "tx_ack_1", highestChunkIndex = 7)
        val encoded = DriveWireCodec.encode(ack)
        val decoded = DriveWireCodec.decode(encoded) as? DriveFrame.FrameAck
        assertNotNull(decoded)
        assertEquals("tx_ack_1", decoded?.transferId)
        assertEquals(7, decoded?.highestChunkIndex)

        val bm = ChunkBitmap(8)
        assertEquals(-1, bm.highestContiguousIndex())
        bm.set(0)
        bm.set(1)
        bm.set(3)
        assertEquals(1, bm.highestContiguousIndex())
        bm.set(2)
        assertEquals(3, bm.highestContiguousIndex())
    }

    @Test
    fun slidingWindowFlowControlKeepsInFlightBoundedAndDrivesSenderFromFrameAcks() = runBlocking {
        val dir = tempFolder.newFolder("flow")
        val rxDir = File(dir, "rx_parts")
        val fileSize = (2 * 1024 * 1024 + 128 * 1024).toLong() // 2.125 MiB -> 256 KiB chunks (9 chunks)
        val srcFile = File(dir, "payload.bin").apply {
            writeBytes(ByteArray(fileSize.toInt()) { i -> (i % 251).toByte() })
        }

        val senderToReceiver = Channel<ByteArray>(Channel.UNLIMITED)
        val receiverToSender = Channel<ByteArray>(Channel.UNLIMITED)
        val recordedFrameAcks = Collections.synchronizedList(mutableListOf<Int>())
        val recordedSenderProgress = Collections.synchronizedList(mutableListOf<Long>())
        val totalSentSliceBytes = AtomicLong(0L)
        val maxObservedInFlightAfterFirstAck = AtomicLong(0L)
        val firstAckSeen = AtomicBoolean(false)
        val chunkSize = DriveChunker.selectChunkSize(fileSize)

        val senderCh = object : DriveChannel {
            override val path: TransferPath = TransferPath.WEBRTC_P2P
            override val maxSliceBytes: Int = DriveConstants.WEBRTC_MAX_SLICE_BYTES
            override val highWaterMarkBytes: Long = DriveConstants.MAX_IN_FLIGHT_BYTES

            override suspend fun send(frame: DriveFrame): Boolean {
                if (frame is DriveFrame.Chunk) {
                    val sent = totalSentSliceBytes.addAndGet(frame.data.size.toLong())
                    if (firstAckSeen.get()) {
                        val lastAckIdx = recordedFrameAcks.lastOrNull() ?: -1
                        val ackedBytes = if (lastAckIdx >= 0) {
                            ((lastAckIdx + 1L) * chunkSize.toLong()).coerceAtMost(fileSize)
                        } else 0L
                        val inFlight = sent - ackedBytes
                        maxObservedInFlightAfterFirstAck.updateAndGet { cur -> maxOf(cur, inFlight) }
                    }
                }
                return senderToReceiver.trySend(DriveWireCodec.encode(frame)).isSuccess
            }

            override suspend fun receive(timeoutMs: Long): DriveFrame? {
                val raw = withTimeoutOrNull(timeoutMs) { receiverToSender.receiveCatching().getOrNull() } ?: return null
                val decoded = DriveWireCodec.decode(raw)
                if (decoded is DriveFrame.FrameAck) {
                    firstAckSeen.set(true)
                    recordedFrameAcks.add(decoded.highestChunkIndex)
                }
                return decoded
            }

            override suspend fun awaitWritable(highWaterBytes: Long) = Unit
            override fun close() {
                senderToReceiver.close()
                receiverToSender.close()
            }
        }

        val receiverCh = object : DriveChannel {
            override val path: TransferPath = TransferPath.WEBRTC_P2P
            override val maxSliceBytes: Int = DriveConstants.WEBRTC_MAX_SLICE_BYTES
            override val highWaterMarkBytes: Long = DriveConstants.MAX_IN_FLIGHT_BYTES

            override suspend fun send(frame: DriveFrame): Boolean {
                return receiverToSender.trySend(DriveWireCodec.encode(frame)).isSuccess
            }

            override suspend fun receive(timeoutMs: Long): DriveFrame? {
                val raw = withTimeoutOrNull(timeoutMs) { senderToReceiver.receiveCatching().getOrNull() } ?: return null
                val decoded = DriveWireCodec.decode(raw)
                if (decoded is DriveFrame.Chunk && decoded.subOffset == 0) {
                    delay(12L)
                }
                return decoded
            }

            override suspend fun awaitWritable(highWaterBytes: Long) = Unit
            override fun close() = Unit
        }

        val storage = DriveResumeStorage(
            rxPartsDir = rxDir,
            senderDeviceId = "dev_a",
            fileName = "payload.bin",
            totalBytes = fileSize,
            expectedHash = "sha256:0000",
        )

        val rxDeferred = async {
            DriveSessionDriver.runReceiver(
                channel = receiverCh,
                txId = "tx_flow_1",
                storage = storage,
                isCancelled = { false },
                onConnected = {},
                onRemotePaused = {},
                onProgress = { _, _ -> },
                onFinalizeAndVerify = { st ->
                    st.flushAndClose()
                    DriveFinalizationResult(sha256Verified = true, savedToLabel = "Downloads/TrustDrop/payload.bin")
                },
            )
        }

        val txDeferred = async {
            DriveSessionDriver.runSender(
                channel = senderCh,
                txId = "tx_flow_1",
                sourceFile = srcFile,
                fileName = "payload.bin",
                fileSize = fileSize,
                sha256Expected = "sha256:0000",
                isPaused = { false },
                isCancelled = { false },
                onRemotePaused = {},
                onProgress = { done, _ -> recordedSenderProgress.add(done) },
            )
        }

        val txOutcome = txDeferred.await()
        val rxOutcome = rxDeferred.await()

        assertTrue("Expected Completed send outcome, got $txOutcome", txOutcome is DriveSendOutcome.Completed)
        assertTrue("Expected Completed recv outcome, got $rxOutcome", rxOutcome is DriveSendOutcome.Completed)
        assertTrue("Expected multiple FRAME_ACKs, got $recordedFrameAcks", recordedFrameAcks.size >= 4)
        assertEquals(DriveChunker.chunkCount(fileSize, chunkSize) - 1, recordedFrameAcks.last())
        assertTrue(
            "Expected max in-flight <= MAX_IN_FLIGHT_BYTES (${DriveConstants.MAX_IN_FLIGHT_BYTES}), was ${maxObservedInFlightAfterFirstAck.get()}",
            maxObservedInFlightAfterFirstAck.get() <= DriveConstants.MAX_IN_FLIGHT_BYTES,
        )
        assertEquals(fileSize, recordedSenderProgress.lastOrNull())
        assertTrue(storage.partFile.readBytes().contentEquals(srcFile.readBytes()))
        storage.clearAllArtifacts()
    }
}
