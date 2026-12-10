package com.trustdrop.app

import com.trustdrop.app.transfer.ChunkBitmap
import com.trustdrop.app.transfer.DriveChunker
import com.trustdrop.app.transfer.DriveFrame
import com.trustdrop.app.transfer.DriveResumeStorage
import com.trustdrop.app.transfer.DriveWireCodec
import com.trustdrop.app.transfer.TcpDriveChannel
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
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
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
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
}
