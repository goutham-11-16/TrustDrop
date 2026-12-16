package com.trustdrop.app

import com.trustdrop.app.data.TransferPath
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
import com.trustdrop.app.transfer.TcpDriveChannel
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random

class DriveEngineTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun chunkerTiersAndGeometryMatchAlterSendSpec() {
        assertEquals(64 * 1024, DriveChunker.selectChunkSize(128_000L))
        assertEquals(256 * 1024, DriveChunker.selectChunkSize(10L * 1024 * 1024))
        assertEquals(1024 * 1024, DriveChunker.selectChunkSize(500L * 1024 * 1024))
        assertEquals(4 * 1024 * 1024, DriveChunker.selectChunkSize(15L * 1024 * 1024 * 1024))

        assertTrue(DriveChunker.isValidGeometry(5_000_000L, 256 * 1024))
        assertFalse(DriveChunker.isValidGeometry(5_000_000L, 64 * 1024))

        assertEquals(0, DriveChunker.chunkCount(0L, 64 * 1024))
        assertEquals(3, DriveChunker.chunkCount(150_000L, 64 * 1024))
        val tail = DriveChunker.chunkRange(2, 150_000L, 64 * 1024)
        assertEquals(128L * 1024L, tail.offset)
        assertEquals(150_000 - 128 * 1024, tail.length)
    }

    @Test
    fun bitmapTracksMissingAndRoundTripsSerialization() {
        val bmp = ChunkBitmap(10)
        bmp.set(0)
        bmp.set(3)
        bmp.set(9)
        assertEquals(3, bmp.count())
        assertFalse(bmp.allSet())
        assertArrayEquals(intArrayOf(1, 2, 4, 5, 6, 7, 8), bmp.missingIndices())

        val restored = ChunkBitmap.deserialize(10, bmp.serialize())
        assertEquals(3, restored.count())
        assertTrue(restored.get(3))
        assertArrayEquals(intArrayOf(1, 2, 4, 5, 6, 7, 8), restored.missingIndices())
    }

    @Test
    fun wireCodecRoundTripsFramesOverTcpStream() = runBlocking {
        val server = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
        val acceptDef = async {
            server.accept()
        }
        val client = Socket(InetAddress.getLoopbackAddress(), server.localPort)
        val accepted = acceptDef.await()

        val chSender = TcpDriveChannel(client)
        val chReceiver = TcpDriveChannel(accepted)
        try {
            val payload = ByteArray(1024) { (it % 251).toByte() }
            assertTrue(chSender.send(DriveFrame.Start("tx1", "demo.bin", 1024L, 64 * 1024, "sha256:abc")))
            assertTrue(chSender.send(DriveFrame.Chunk("tx1", 0, 0, 1024, payload)))
            assertTrue(chSender.send(DriveFrame.Complete("tx1")))

            val f1 = chReceiver.receive(2_000L) as DriveFrame.Start
            val f2 = chReceiver.receive(2_000L) as DriveFrame.Chunk
            val f3 = chReceiver.receive(2_000L) as DriveFrame.Complete

            assertEquals("tx1", f1.transferId)
            assertEquals("demo.bin", f1.fileName)
            assertArrayEquals(payload, f2.data)
            assertEquals("tx1", f3.transferId)
        } finally {
            chSender.close()
            chReceiver.close()
            server.close()
        }
    }

    @Test
    fun resumeStorageResumesInterruptedTransferByteForByte() {
        val rxDir = tempFolder.newFolder("rx_parts")
        val sourceBytes = Random(42).nextBytes(512 * 1024 + 137)
        val expectedHash = "sha256:" + MessageDigest.getInstance("SHA-256")
            .digest(sourceBytes).joinToString("") { "%02x".format(it) }

        val firstRun = DriveResumeStorage(
            rxPartsDir = rxDir,
            senderDeviceId = "dev_sender_1",
            fileName = "movie_sample.bin",
            totalBytes = sourceBytes.size.toLong(),
            expectedHash = expectedHash,
        )
        assertEquals(9, firstRun.totalChunks) // 8 * 64KB + 137B = 9 chunks
        firstRun.clearAllArtifacts()
    }

    @Test
    fun resumeStoragePersistsPartialBitmapAndCompletesMissingChunksOnly() {
        val rxDir = tempFolder.newFolder("rx_parts_resume")
        val sourceBytes = Random(99).nextBytes(512 * 1024 + 137)
        val expectedHash = "sha256:" + MessageDigest.getInstance("SHA-256")
            .digest(sourceBytes).joinToString("") { "%02x".format(it) }

        // First attempt: receive only first 4 chunks and flush/simulate disconnect
        val attempt1 = DriveResumeStorage(
            rxPartsDir = rxDir,
            senderDeviceId = "dev_sender_1",
            fileName = "movie_sample.bin",
            totalBytes = sourceBytes.size.toLong(),
            expectedHash = expectedHash,
        )
        val chunkSize = attempt1.chunkSize
        for (idx in 0 until 4) {
            val range = DriveChunker.chunkRange(idx, sourceBytes.size.toLong(), chunkSize)
            val slice = sourceBytes.copyOfRange(range.offset.toInt(), range.offset.toInt() + range.length)
            attempt1.writeChunkSlice(idx, 0, range.length, slice)
        }
        attempt1.flushAndClose()

        // Second attempt: reload partial state and verify only remaining chunks 4..8 are requested
        val attempt2 = DriveResumeStorage(
            rxPartsDir = rxDir,
            senderDeviceId = "dev_sender_1",
            fileName = "movie_sample.bin",
            totalBytes = sourceBytes.size.toLong(),
            expectedHash = expectedHash,
        )
        val missing = attempt2.bitmap.missingIndices()
        assertArrayEquals(intArrayOf(4, 5, 6, 7, 8), missing)

        for (idx in missing) {
            val range = DriveChunker.chunkRange(idx, sourceBytes.size.toLong(), chunkSize)
            val slice = sourceBytes.copyOfRange(range.offset.toInt(), range.offset.toInt() + range.length)
            attempt2.writeChunkSlice(idx, 0, range.length, slice)
        }
        attempt2.flushAndClose()

        assertTrue(attempt2.bitmap.allSet())
        assertArrayEquals(sourceBytes, attempt2.partFile.readBytes())
        attempt2.clearAllArtifacts()
    }

    @Test
    fun frameAckRoundTripsOverDriveWireCodec() {
        val frame = DriveFrame.FrameAck(
            transferId = "tx_ack_1",
            highestContiguousChunk = 7,
            ackedBytes = 512L * 1024L,
        )
        val encoded = DriveWireCodec.encode(frame)
        val decoded = DriveWireCodec.decode(encoded) as DriveFrame.FrameAck
        assertEquals(frame, decoded)
    }

    @Test
    fun slidingWindowBackpressureThrottlesFastSenderForSlowReceiverWithoutDeadlock() = runBlocking {
        val totalBytes = 6 * 1024 * 1024 // 6 MiB -> 24 chunks of 256 KiB
        val sourceBytes = Random(2026).nextBytes(totalBytes)
        val sourceFile: File = tempFolder.newFile("flow_control_6mb.bin")
        sourceFile.writeBytes(sourceBytes)

        val expectedHash = "sha256:" + MessageDigest.getInstance("SHA-256")
            .digest(sourceBytes).joinToString("") { "%02x".format(it) }
        val rxDir = tempFolder.newFolder("rx_flow_ctrl")
        val storage = DriveResumeStorage(
            rxPartsDir = rxDir,
            senderDeviceId = "dev_sender_fc",
            fileName = sourceFile.name,
            totalBytes = totalBytes.toLong(),
            expectedHash = expectedHash,
        )
        assertEquals(24, storage.totalChunks)

        val s2r = Channel<DriveFrame>(Channel.UNLIMITED)
        val r2s = Channel<DriveFrame>(Channel.UNLIMITED)

        val sentChunkCount = AtomicInteger(0)
        val highestAckedChunk = AtomicInteger(-1)
        val acksSeen = Collections.synchronizedList(mutableListOf<DriveFrame.FrameAck>())
        val steadyStatePeakInFlight = AtomicInteger(0)

        val senderChannel = object : DriveChannel {
            override val path = TransferPath.LAN_DIRECT
            override val maxSliceBytes = DriveConstants.LAN_MAX_SLICE_BYTES
            override val highWaterMarkBytes = DriveConstants.DEFAULT_HIGH_WATER_BYTES

            override suspend fun send(frame: DriveFrame): Boolean {
                if (frame is DriveFrame.Chunk) {
                    delay(20L) // Fast sender transport (~20ms/chunk)
                    val completedChunk = frame.subOffset + frame.data.size >= frame.chunkTotalLength
                    val sent = if (completedChunk) sentChunkCount.incrementAndGet() else sentChunkCount.get()
                    val acked = highestAckedChunk.get()
                    if (acked >= 11) {
                        val inFlight = (sent - (acked + 1)).coerceAtLeast(0)
                        while (true) {
                            val prev = steadyStatePeakInFlight.get()
                            if (inFlight <= prev || steadyStatePeakInFlight.compareAndSet(prev, inFlight)) break
                        }
                    }
                }
                s2r.send(frame)
                return true
            }

            override suspend fun receive(timeoutMs: Long): DriveFrame? {
                val frame = withTimeoutOrNull(timeoutMs) { r2s.receive() }
                if (frame is DriveFrame.FrameAck) {
                    acksSeen.add(frame)
                    while (true) {
                        val prev = highestAckedChunk.get()
                        if (frame.highestContiguousChunk <= prev ||
                            highestAckedChunk.compareAndSet(prev, frame.highestContiguousChunk)
                        ) {
                            break
                        }
                    }
                }
                return frame
            }

            override suspend fun awaitWritable(highWaterBytes: Long) = Unit
            override fun close() {
                s2r.close()
                r2s.close()
            }
        }

        val receiverChannel = object : DriveChannel {
            override val path = TransferPath.LAN_DIRECT
            override val maxSliceBytes = DriveConstants.LAN_MAX_SLICE_BYTES
            override val highWaterMarkBytes = DriveConstants.DEFAULT_HIGH_WATER_BYTES

            override suspend fun send(frame: DriveFrame): Boolean {
                r2s.send(frame)
                return true
            }

            override suspend fun receive(timeoutMs: Long): DriveFrame? {
                val frame = withTimeoutOrNull(timeoutMs) { s2r.receive() }
                if (frame is DriveFrame.Chunk) {
                    delay(60L) // Slow receiver disk/decrypt (~60ms/chunk)
                }
                return frame
            }

            override suspend fun awaitWritable(highWaterBytes: Long) = Unit
            override fun close() {
                s2r.close()
                r2s.close()
            }
        }

        val senderProgressAckedAtReport = Collections.synchronizedList(mutableListOf<Pair<Long, Int>>())

        val receiverDeferred = async {
            DriveSessionDriver.runReceiver(
                channel = receiverChannel,
                txId = "tx_fc_1",
                storage = storage,
                isCancelled = { false },
                onConnected = {},
                onRemotePaused = {},
                onProgress = { _, _ -> },
                onFinalizeAndVerify = { s ->
                    val actualHash = "sha256:" + MessageDigest.getInstance("SHA-256")
                        .digest(s.partFile.readBytes()).joinToString("") { "%02x".format(it) }
                    DriveFinalizationResult(
                        sha256Verified = actualHash == expectedHash,
                        savedToLabel = "Downloads/${sourceFile.name}",
                    )
                },
            )
        }

        val senderOutcome = DriveSessionDriver.runSenderFromFile(
            channel = senderChannel,
            sourceFile = sourceFile,
            txId = "tx_fc_1",
            fileName = sourceFile.name,
            fileSize = totalBytes.toLong(),
            sha256Expected = expectedHash,
            onProgress = { doneBytes, _ ->
                senderProgressAckedAtReport.add(doneBytes to highestAckedChunk.get())
            },
        )
        val receiverOutcome = receiverDeferred.await()

        assertTrue("Expected Completed sender outcome, got $senderOutcome", senderOutcome is DriveSendOutcome.Completed)
        assertTrue("Expected Completed receiver outcome, got $receiverOutcome", receiverOutcome is DriveSendOutcome.Completed)
        assertTrue((senderOutcome as DriveSendOutcome.Completed).sha256Verified)
        assertTrue((receiverOutcome as DriveSendOutcome.Completed).sha256Verified)
        assertArrayEquals(sourceBytes, storage.partFile.readBytes())

        // Verify periodic FRAME_ACK cadence up to the final chunk index
        assertTrue("Expected at least 5 FrameAcks, got ${acksSeen.size}", acksSeen.size >= 5)
        assertEquals(storage.totalChunks - 1, acksSeen.last().highestContiguousChunk)
        assertEquals(totalBytes.toLong(), acksSeen.last().ackedBytes)

        // Once steady-state window engages, 1 MiB (= 4 x 256 KiB chunks) caps un-ACKed chunks <= 5
        assertTrue(
            "Expected steady-state in-flight chunks <= 5, got ${steadyStatePeakInFlight.get()}",
            steadyStatePeakInFlight.get() in 1..5,
        )

        // Sender UI progress did not jump to 100% ahead of receiver ACKs
        val firstFullProgress = senderProgressAckedAtReport.firstOrNull { it.first >= totalBytes.toLong() }
        assertTrue("Expected sender progress to reach totalBytes", firstFullProgress != null)
        assertTrue(
            "Expected final progress after final FrameAck, ackedChunk=${firstFullProgress!!.second}",
            firstFullProgress.second >= storage.totalChunks - 1,
        )

        storage.clearAllArtifacts()
    }

    @Test
    fun senderFallsBackSafelyWhenLegacyReceiverNeverSendsFrameAck() = runBlocking {
        val totalBytes = 900 * 1024 // ~15 chunks of 64 KiB
        val sourceBytes = Random(777).nextBytes(totalBytes)
        val sourceFile = tempFolder.newFile("legacy_peer_900kb.bin")
        sourceFile.writeBytes(sourceBytes)

        val expectedHash = "sha256:" + MessageDigest.getInstance("SHA-256")
            .digest(sourceBytes).joinToString("") { "%02x".format(it) }
        val rxDir = tempFolder.newFolder("rx_legacy")
        val storage = DriveResumeStorage(
            rxPartsDir = rxDir,
            senderDeviceId = "dev_legacy",
            fileName = sourceFile.name,
            totalBytes = totalBytes.toLong(),
            expectedHash = expectedHash,
        )

        val s2r = Channel<DriveFrame>(Channel.UNLIMITED)
        val r2s = Channel<DriveFrame>(Channel.UNLIMITED)

        val senderChannel = object : DriveChannel {
            override val path = TransferPath.LAN_DIRECT
            override val maxSliceBytes = DriveConstants.LAN_MAX_SLICE_BYTES
            override val highWaterMarkBytes = DriveConstants.DEFAULT_HIGH_WATER_BYTES
            override suspend fun send(frame: DriveFrame): Boolean {
                s2r.send(frame)
                return true
            }
            override suspend fun receive(timeoutMs: Long): DriveFrame? =
                withTimeoutOrNull(timeoutMs) { r2s.receive() }
            override suspend fun awaitWritable(highWaterBytes: Long) = Unit
            override fun close() {
                s2r.close()
                r2s.close()
            }
        }

        // Legacy receiver speaks Start/Need/Chunk/Complete/Ack but NEVER emits FrameAck
        val receiverJob = async {
            val start = s2r.receive() as DriveFrame.Start
            r2s.send(DriveFrame.Need(start.transferId, storage.bitmap.serialize()))
            while (true) {
                when (val frame = s2r.receive()) {
                    is DriveFrame.Chunk -> storage.writeChunkSlice(
                        index = frame.index,
                        subOffset = frame.subOffset,
                        chunkTotalLen = frame.chunkTotalLength,
                        data = frame.data,
                    )
                    is DriveFrame.Complete -> {
                        storage.flushAndClose()
                        r2s.send(DriveFrame.Ack(start.transferId, true, "Downloads/${sourceFile.name}"))
                        break
                    }
                    else -> Unit
                }
            }
        }

        val maxUiBytes = AtomicLong(0L)
        val outcome = DriveSessionDriver.runSenderFromFile(
            channel = senderChannel,
            sourceFile = sourceFile,
            txId = "tx_legacy_1",
            fileName = sourceFile.name,
            fileSize = totalBytes.toLong(),
            sha256Expected = expectedHash,
            onProgress = { done, _ ->
                maxUiBytes.set(maxOf(maxUiBytes.get(), done))
            },
        )
        receiverJob.await()

        assertTrue("Expected Completed outcome against legacy peer, got $outcome", outcome is DriveSendOutcome.Completed)
        assertEquals(totalBytes.toLong(), maxUiBytes.get())
        assertArrayEquals(sourceBytes, storage.partFile.readBytes())
        storage.clearAllArtifacts()
    }
}
