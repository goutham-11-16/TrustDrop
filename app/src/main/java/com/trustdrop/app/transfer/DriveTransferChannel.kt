package com.trustdrop.app.transfer

import android.content.Context
import android.net.Uri
import com.trustdrop.app.data.TransferPath
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

interface DriveChannel : Closeable {
    val path: TransferPath
    val maxSliceBytes: Int
    val highWaterMarkBytes: Long

    suspend fun send(frame: DriveFrame): Boolean
    suspend fun receive(timeoutMs: Long): DriveFrame?
    suspend fun awaitWritable(highWaterBytes: Long)
}

/**
 * Framed binary TCP channel implementing DriveChannel for high-speed LAN transfers.
 */
class TcpDriveChannel(
    private val socket: Socket,
) : DriveChannel {
    override val path: TransferPath = TransferPath.LAN_DIRECT
    override val maxSliceBytes: Int = DriveConstants.LAN_MAX_SLICE_BYTES
    override val highWaterMarkBytes: Long = DriveConstants.DEFAULT_HIGH_WATER_BYTES

    private val dos = DataOutputStream(BufferedOutputStream(socket.getOutputStream(), 128 * 1024))
    private val dis = DataInputStream(BufferedInputStream(socket.getInputStream(), 128 * 1024))
    private val sendLock = Any()

    override suspend fun send(frame: DriveFrame): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            synchronized(sendLock) {
                DriveWireCodec.writeTcpFrame(dos, frame)
            }
            true
        }.getOrDefault(false)
    }

    override suspend fun receive(timeoutMs: Long): DriveFrame? = withContext(Dispatchers.IO) {
        val prevTimeout = runCatching { socket.soTimeout }.getOrDefault(0)
        runCatching {
            socket.soTimeout = timeoutMs.coerceIn(500L, Int.MAX_VALUE.toLong()).toInt()
            DriveWireCodec.readTcpFrame(dis)
        }.also {
            runCatching { socket.soTimeout = prevTimeout }
        }.getOrNull()
    }

    override suspend fun awaitWritable(highWaterBytes: Long) {
        // TCP kernel send buffer + DataOutputStream handles backpressure naturally on blocking IO.
    }

    override fun close() {
        runCatching { dos.close() }
        runCatching { dis.close() }
        runCatching { socket.close() }
    }
}

sealed interface DriveSendOutcome {
    data class Completed(
        val path: TransferPath,
        val sha256Verified: Boolean,
        val bytesTransferred: Long,
    ) : DriveSendOutcome

    data class Failed(val reason: String) : DriveSendOutcome
    data object Cancelled : DriveSendOutcome
}

data class DriveFinalizationResult(
    val sha256Verified: Boolean,
    val savedToLabel: String,
)

/**
 * Shared AlterSend-inspired Drive protocol driver usable over any DriveChannel
 * (LAN TCP, WebRTC DataChannel, etc.) without transport-specific duplication.
 */
object DriveSessionDriver {

    private interface DriveChunkSource : Closeable {
        fun readSlice(offset: Long, length: Int, dest: ByteArray): Boolean
    }

    private class SeekableFileChannelSource(
        private val closeables: List<Closeable>,
        private val fc: FileChannel,
    ) : DriveChunkSource {
        override fun readSlice(offset: Long, length: Int, dest: ByteArray): Boolean {
            val bb = ByteBuffer.wrap(dest, 0, length)
            var totalRead = 0
            while (totalRead < length) {
                val n = fc.read(bb, offset + totalRead)
                if (n <= 0) break
                totalRead += n
            }
            return totalRead == length
        }

        override fun close() {
            closeables.forEach { runCatching { it.close() } }
        }
    }

    private class SequentialStreamSource(
        private val input: InputStream,
    ) : DriveChunkSource {
        private var cursor = 0L

        override fun readSlice(offset: Long, length: Int, dest: ByteArray): Boolean {
            if (offset < cursor) return false
            while (cursor < offset) {
                val skipped = input.skip(offset - cursor)
                if (skipped > 0L) {
                    cursor += skipped
                } else {
                    if (input.read() < 0) return false
                    cursor += 1L
                }
            }
            var totalRead = 0
            while (totalRead < length) {
                val n = input.read(dest, totalRead, length - totalRead)
                if (n <= 0) break
                totalRead += n
            }
            cursor += totalRead.toLong()
            return totalRead == length
        }

        override fun close() {
            runCatching { input.close() }
        }
    }

    private class SenderFlowState(
        val totalChunks: Int,
        val fileSize: Long,
        val chunkSize: Int,
        initialBitmap: ChunkBitmap,
        initialDoneBytes: Long,
    ) {
        val lock = Any()
        val ackedBitmap: ChunkBitmap =
            if (totalChunks == 0) ChunkBitmap(0) else ChunkBitmap.deserialize(totalChunks, initialBitmap.serialize())
        val sentChunksBitmap: ChunkBitmap =
            if (totalChunks == 0) ChunkBitmap(0) else ChunkBitmap.deserialize(totalChunks, initialBitmap.serialize())

        @Volatile var receiverSupportsFrameAck: Boolean = false
        @Volatile var remoteCancelledReason: String? = null
        @Volatile var finalAck: DriveFrame.Ack? = null
        @Volatile var streamFinished: Boolean = false
        @Volatile var windowWakeup: CompletableDeferred<Unit>? = null
        @Volatile var lastAckAtMs: Long = System.currentTimeMillis()

        var sentLinearBytes: Long = initialDoneBytes
        var ackedBytes: Long = initialDoneBytes
        var lastUiBytes: Long = initialDoneBytes

        fun onFrameAck(frame: DriveFrame.FrameAck): Long? {
            synchronized(lock) {
                receiverSupportsFrameAck = true
                lastAckAtMs = System.currentTimeMillis()
                val upTo = frame.highestContiguousChunk.coerceAtMost(totalChunks - 1)
                if (upTo >= 0) {
                    for (i in 0..upTo) {
                        ackedBitmap.set(i)
                        sentChunksBitmap.set(i)
                    }
                }
                val fromBitmap = ackedBitmap.completedBytes(fileSize, chunkSize)
                ackedBytes = maxOf(ackedBytes, maxOf(fromBitmap, frame.ackedBytes)).coerceAtMost(fileSize)
                windowWakeup?.complete(Unit)
                if (ackedBytes > lastUiBytes) {
                    lastUiBytes = ackedBytes
                    return ackedBytes
                }
                return null
            }
        }

        fun onSliceSent(chunkIdx: Int, chunkCompleted: Boolean, sliceLen: Int): Long? {
            synchronized(lock) {
                sentLinearBytes = (sentLinearBytes + sliceLen.toLong()).coerceAtMost(fileSize)
                if (chunkCompleted && chunkIdx in 0 until totalChunks) {
                    sentChunksBitmap.set(chunkIdx)
                }
                if (!receiverSupportsFrameAck && sentLinearBytes > lastUiBytes) {
                    lastUiBytes = sentLinearBytes
                    return sentLinearBytes
                }
                return null
            }
        }

        fun inFlightLimitReached(
            maxInFlightBytes: Long = DriveConstants.FLOW_CONTROL_MAX_IN_FLIGHT_BYTES,
            maxInFlightChunks: Int = DriveConstants.FLOW_CONTROL_MAX_IN_FLIGHT_CHUNKS,
        ): Boolean {
            synchronized(lock) {
                if (!receiverSupportsFrameAck) return false
                val inFlightBytes = (sentLinearBytes - ackedBytes).coerceAtLeast(0L)
                val inFlightChunks = (sentChunksBitmap.count() - ackedBitmap.count()).coerceAtLeast(0)
                return inFlightBytes >= maxInFlightBytes || inFlightChunks >= maxInFlightChunks
            }
        }

        fun wakeAll() {
            windowWakeup?.complete(Unit)
        }
    }

    suspend fun runSender(
        channel: DriveChannel,
        ctx: Context,
        txId: String,
        fileUriStr: String,
        fileName: String,
        fileSize: Long,
        sha256Expected: String,
        isPaused: () -> Boolean,
        isCancelled: () -> Boolean,
        onRemotePaused: (Boolean) -> Unit,
        onProgress: suspend (doneBytes: Long, totalBytes: Long) -> Unit,
    ): DriveSendOutcome {
        return runSenderWithSource(
            channel = channel,
            txId = txId,
            fileName = fileName,
            fileSize = fileSize,
            sha256Expected = sha256Expected,
            openSource = {
                val uri = Uri.parse(fileUriStr)
                val pfd = runCatching { ctx.contentResolver.openFileDescriptor(uri, "r") }.getOrNull()
                if (pfd != null) {
                    val fis = FileInputStream(pfd.fileDescriptor)
                    SeekableFileChannelSource(listOf(fis, pfd), fis.channel)
                } else {
                    ctx.contentResolver.openInputStream(uri)?.let { SequentialStreamSource(it) }
                }
            },
            isPaused = isPaused,
            isCancelled = isCancelled,
            onRemotePaused = onRemotePaused,
            onProgress = onProgress,
        )
    }

    suspend fun runSenderFromFile(
        channel: DriveChannel,
        sourceFile: File,
        txId: String,
        fileName: String,
        fileSize: Long,
        sha256Expected: String,
        isPaused: () -> Boolean = { false },
        isCancelled: () -> Boolean = { false },
        onRemotePaused: (Boolean) -> Unit = {},
        onProgress: suspend (doneBytes: Long, totalBytes: Long) -> Unit = { _, _ -> },
    ): DriveSendOutcome {
        return runSenderWithSource(
            channel = channel,
            txId = txId,
            fileName = fileName,
            fileSize = fileSize,
            sha256Expected = sha256Expected,
            openSource = {
                if (!sourceFile.exists()) null
                else {
                    val fis = FileInputStream(sourceFile)
                    SeekableFileChannelSource(listOf(fis), fis.channel)
                }
            },
            isPaused = isPaused,
            isCancelled = isCancelled,
            onRemotePaused = onRemotePaused,
            onProgress = onProgress,
        )
    }

    private suspend fun runSenderWithSource(
        channel: DriveChannel,
        txId: String,
        fileName: String,
        fileSize: Long,
        sha256Expected: String,
        openSource: () -> DriveChunkSource?,
        isPaused: () -> Boolean,
        isCancelled: () -> Boolean,
        onRemotePaused: (Boolean) -> Unit,
        onProgress: suspend (doneBytes: Long, totalBytes: Long) -> Unit,
    ): DriveSendOutcome {
        val chunkSize = DriveChunker.selectChunkSize(fileSize.coerceAtLeast(0L))
        val totalChunks = DriveChunker.chunkCount(fileSize.coerceAtLeast(0L), chunkSize)

        if (!channel.send(DriveFrame.Start(txId, fileName, fileSize, chunkSize, sha256Expected))) {
            return DriveSendOutcome.Failed("Peer channel closed before transfer start")
        }

        val firstReply = waitForControlFrame(
            channel = channel,
            txId = txId,
            timeoutMs = DriveConstants.PEER_SILENCE_TIMEOUT_MS,
            isCancelled = isCancelled,
        ) ?: return DriveSendOutcome.Failed("Receiver did not acknowledge transfer start")

        if (firstReply is DriveFrame.Cancel) {
            return if (isCancelled()) DriveSendOutcome.Cancelled
            else DriveSendOutcome.Failed(firstReply.reason.ifBlank { "Transfer rejected by receiver" })
        }
        val needFrame = firstReply as? DriveFrame.Need
            ?: return DriveSendOutcome.Failed("Unexpected handshake reply from receiver")

        val resumeBitmap = if (totalChunks == 0) {
            ChunkBitmap(0)
        } else {
            runCatching { ChunkBitmap.deserialize(totalChunks, needFrame.completedBitmap) }.getOrNull()
                ?: return DriveSendOutcome.Failed("Incompatible resume bitmap from receiver")
        }
        val missingIndices = resumeBitmap.missingIndices()
        val initialDoneBytes = resumeBitmap.completedBytes(fileSize, chunkSize)
        if (initialDoneBytes > 0L) {
            onProgress(initialDoneBytes, fileSize)
        }

        val flow = SenderFlowState(
            totalChunks = totalChunks,
            fileSize = fileSize,
            chunkSize = chunkSize,
            initialBitmap = resumeBitmap,
            initialDoneBytes = initialDoneBytes,
        )

        var streamError: String? = null
        coroutineScope {
            val readerJob = launch {
                val ackWaitLimitAfterSendMs = System.currentTimeMillis() + DriveConstants.PEER_SILENCE_TIMEOUT_MS * 2L
                while (isActive) {
                    if (isCancelled() || flow.remoteCancelledReason != null || flow.finalAck != null) break
                    if (flow.streamFinished && System.currentTimeMillis() > ackWaitLimitAfterSendMs) break
                    val frame = channel.receive(1_000L) ?: continue
                    if (frame.transferId != txId) continue
                    when (frame) {
                        is DriveFrame.FrameAck -> {
                            val updatedAcked = flow.onFrameAck(frame)
                            if (updatedAcked != null) {
                                onProgress(updatedAcked, fileSize)
                            }
                        }
                        is DriveFrame.Ack -> {
                            flow.finalAck = frame
                            flow.wakeAll()
                            break
                        }
                        is DriveFrame.Cancel -> {
                            flow.remoteCancelledReason = frame.reason.ifBlank { "Transfer aborted by receiver" }
                            flow.wakeAll()
                            break
                        }
                        is DriveFrame.Pause -> onRemotePaused(frame.paused)
                        else -> Unit
                    }
                }
            }

            streamError = withContext(Dispatchers.IO) {
                runCatching {
                    streamMissingChunks(
                        channel = channel,
                        openSource = openSource,
                        txId = txId,
                        fileSize = fileSize,
                        chunkSize = chunkSize,
                        missingIndices = missingIndices,
                        flow = flow,
                        isPaused = isPaused,
                        isCancelled = isCancelled,
                        onProgress = onProgress,
                    )
                }.getOrElse { err ->
                    if (err is CancellationException) throw err
                    err.message ?: "Failed reading $fileName"
                }
            }
            flow.streamFinished = true

            if (streamError == null && flow.remoteCancelledReason == null && !isCancelled()) {
                if (!channel.send(DriveFrame.Complete(txId))) {
                    streamError = "Connection dropped before completion confirmation"
                    readerJob.cancel()
                } else {
                    val deadline = System.currentTimeMillis() + DriveConstants.PEER_SILENCE_TIMEOUT_MS
                    while (flow.finalAck == null && flow.remoteCancelledReason == null && !isCancelled() && System.currentTimeMillis() < deadline) {
                        delay(40L)
                    }
                    readerJob.cancel()
                }
            } else {
                readerJob.cancel()
            }
        }

        if (isCancelled() || streamError == "CANCELLED") {
            channel.send(DriveFrame.Cancel(txId, "Cancelled by sender"))
            return DriveSendOutcome.Cancelled
        }
        flow.remoteCancelledReason?.let { reason ->
            return DriveSendOutcome.Failed(reason)
        }
        if (streamError != null) {
            return DriveSendOutcome.Failed(streamError!!)
        }
        val finalAck = flow.finalAck
            ?: return DriveSendOutcome.Failed("Receiver did not confirm SHA-256 completion in time")
        onProgress(fileSize, fileSize)
        return DriveSendOutcome.Completed(
            path = channel.path,
            sha256Verified = finalAck.sha256Verified,
            bytesTransferred = fileSize,
        )
    }

    private suspend fun waitForControlFrame(
        channel: DriveChannel,
        txId: String,
        timeoutMs: Long,
        isCancelled: () -> Boolean,
    ): DriveFrame? {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (isCancelled()) return DriveFrame.Cancel(txId, "Cancelled")
            val frame = channel.receive(5_000L) ?: continue
            if (frame.transferId == txId && (frame is DriveFrame.Need || frame is DriveFrame.Cancel)) {
                return frame
            }
        }
        return null
    }

    private suspend fun streamMissingChunks(
        channel: DriveChannel,
        openSource: () -> DriveChunkSource?,
        txId: String,
        fileSize: Long,
        chunkSize: Int,
        missingIndices: IntArray,
        flow: SenderFlowState,
        isPaused: () -> Boolean,
        isCancelled: () -> Boolean,
        onProgress: suspend (doneBytes: Long, totalBytes: Long) -> Unit,
    ): String? {
        if (fileSize <= 0L || missingIndices.isEmpty()) return null
        var lastUiUpdateMs = 0L
        var pausedSent = false
        val maxSlice = channel.maxSliceBytes
        val sliceBuffer = ByteArray(maxSlice)

        val source = openSource() ?: return "Unable to open source file"
        source.use { reader ->
            for (chunkIdx in missingIndices) {
                val range = DriveChunker.chunkRange(chunkIdx, fileSize, chunkSize)
                var subOffset = 0
                while (subOffset < range.length) {
                    while (true) {
                        if (isCancelled()) return "CANCELLED"
                        flow.remoteCancelledReason?.let { return it }
                        val paused = isPaused()
                        if (paused != pausedSent) {
                            pausedSent = paused
                            channel.send(DriveFrame.Pause(txId, paused))
                        }
                        if (paused) {
                            flow.lastAckAtMs = System.currentTimeMillis()
                            delay(120L)
                            continue
                        }
                        if (!flow.inFlightLimitReached()) break
                        if (System.currentTimeMillis() - flow.lastAckAtMs >= DriveConstants.PEER_SILENCE_TIMEOUT_MS) {
                            return "Receiver stopped acknowledging chunks"
                        }
                        val waiter = CompletableDeferred<Unit>()
                        flow.windowWakeup = waiter
                        if (!flow.inFlightLimitReached()) break
                        withTimeoutOrNull(120L) { waiter.await() }
                        if (flow.windowWakeup === waiter) flow.windowWakeup = null
                    }

                    val sliceLen = minOf(maxSlice, range.length - subOffset)
                    if (!reader.readSlice(range.offset + subOffset.toLong(), sliceLen, sliceBuffer)) {
                        return "Unexpected EOF reading file chunk $chunkIdx"
                    }

                    channel.awaitWritable(channel.highWaterMarkBytes)
                    val dataCopy = sliceBuffer.copyOf(sliceLen)
                    val ok = channel.send(
                        DriveFrame.Chunk(
                            transferId = txId,
                            index = chunkIdx,
                            subOffset = subOffset,
                            chunkTotalLength = range.length,
                            data = dataCopy,
                        ),
                    )
                    if (!ok) return "P2P channel closed mid-transfer"

                    subOffset += sliceLen
                    val chunkDone = subOffset >= range.length
                    val progressBytes = flow.onSliceSent(chunkIdx, chunkDone, sliceLen)
                    if (progressBytes != null) {
                        val now = System.currentTimeMillis()
                        if (now - lastUiUpdateMs >= 80L || progressBytes >= fileSize) {
                            lastUiUpdateMs = now
                            onProgress(progressBytes, fileSize)
                        }
                    }
                }
            }
        }
        return null
    }

    suspend fun runReceiver(
        channel: DriveChannel,
        txId: String,
        storage: DriveResumeStorage,
        isCancelled: () -> Boolean,
        onConnected: suspend (initialCompletedBytes: Long) -> Unit,
        onRemotePaused: suspend (Boolean) -> Unit,
        onProgress: suspend (completedBytes: Long, totalBytes: Long) -> Unit,
        onFinalizeAndVerify: suspend (DriveResumeStorage) -> DriveFinalizationResult,
    ): DriveSendOutcome {
        val startFrame = withTimeoutOrNull(12_000L) {
            var found: DriveFrame.Start? = null
            while (found == null) {
                if (isCancelled()) break
                val msg = channel.receive(4_000L) ?: break
                if (msg.transferId != txId) continue
                if (msg is DriveFrame.Start) {
                    found = msg
                } else if (msg is DriveFrame.Cancel) {
                    throw IllegalStateException(msg.reason.ifBlank { "Cancelled" })
                }
            }
            found
        } ?: return DriveSendOutcome.Failed("Did not receive Drive Start header")

        if (!DriveChunker.isValidGeometry(startFrame.fileSize, startFrame.chunkSize) ||
            startFrame.fileSize != storage.totalBytes ||
            startFrame.chunkSize != storage.chunkSize
        ) {
            channel.send(DriveFrame.Cancel(txId, "Transfer geometry mismatch"))
            return DriveSendOutcome.Failed("Rejected mismatched file geometry")
        }

        val initialBytes = storage.initialCompletedBytes()
        onConnected(initialBytes)

        if (!channel.send(DriveFrame.Need(txId, storage.bitmap.serialize()))) {
            return DriveSendOutcome.Failed("Channel closed while sending resume bitmap")
        }

        var lastActivityMs = System.currentTimeMillis()
        var lastUiUpdateMs = 0L
        var lastAckedChunk = storage.highestContiguousChunkIndex()
        var lastAckedBytes = storage.contiguousCompletedOffset()

        while (true) {
            if (isCancelled()) {
                channel.send(DriveFrame.Cancel(txId, "Cancelled by receiver"))
                storage.clearAllArtifacts()
                return DriveSendOutcome.Cancelled
            }
            val elapsedSilence = System.currentTimeMillis() - lastActivityMs
            if (elapsedSilence >= DriveConstants.PEER_SILENCE_TIMEOUT_MS) {
                storage.flushAndClose()
                channel.send(DriveFrame.Cancel(txId, "Receiver timed out waiting for data"))
                return DriveSendOutcome.Failed("No data received for ${DriveConstants.PEER_SILENCE_TIMEOUT_MS / 1000}s")
            }

            val frame = channel.receive(5_000L) ?: continue
            if (frame.transferId != txId) continue
            lastActivityMs = System.currentTimeMillis()

            when (frame) {
                is DriveFrame.Chunk -> {
                    val doneBytes = withContext(Dispatchers.IO) {
                        storage.writeChunkSlice(
                            index = frame.index,
                            subOffset = frame.subOffset,
                            chunkTotalLen = frame.chunkTotalLength,
                            data = frame.data,
                        )
                    }
                    val highestContiguous = storage.highestContiguousChunkIndex()
                    if (highestContiguous > lastAckedChunk) {
                        val contiguousBytes = storage.contiguousCompletedOffset()
                        val chunksDelta = highestContiguous - lastAckedChunk
                        val bytesDelta = contiguousBytes - lastAckedBytes
                        val isFinalChunk = storage.totalChunks > 0 && highestContiguous >= storage.totalChunks - 1
                        if (chunksDelta >= DriveConstants.FLOW_CONTROL_ACK_EVERY_CHUNKS ||
                            bytesDelta >= DriveConstants.FLOW_CONTROL_ACK_EVERY_BYTES ||
                            isFinalChunk
                        ) {
                            withContext(Dispatchers.IO) { storage.flushForAck() }
                            channel.send(DriveFrame.FrameAck(txId, highestContiguous, contiguousBytes))
                            lastAckedChunk = highestContiguous
                            lastAckedBytes = contiguousBytes
                        }
                    }
                    val now = System.currentTimeMillis()
                    if (now - lastUiUpdateMs >= 80L || doneBytes >= storage.totalBytes) {
                        lastUiUpdateMs = now
                        onProgress(doneBytes, storage.totalBytes)
                    }
                }
                is DriveFrame.Pause -> {
                    onRemotePaused(frame.paused)
                }
                is DriveFrame.Cancel -> {
                    storage.clearAllArtifacts()
                    return DriveSendOutcome.Cancelled
                }
                is DriveFrame.Complete -> {
                    storage.flushAndClose()
                    if (!storage.bitmap.allSet()) {
                        return DriveSendOutcome.Failed(
                            "Incomplete transfer: ${storage.bitmap.count()}/${storage.totalChunks} chunks",
                        )
                    }
                    val highestFinal = storage.highestContiguousChunkIndex()
                    if (highestFinal > lastAckedChunk) {
                        val contiguousFinal = storage.contiguousCompletedOffset()
                        channel.send(DriveFrame.FrameAck(txId, highestFinal, contiguousFinal))
                    }
                    val finalResult = onFinalizeAndVerify(storage)
                    channel.send(DriveFrame.Ack(txId, finalResult.sha256Verified, finalResult.savedToLabel))
                    return DriveSendOutcome.Completed(
                        path = channel.path,
                        sha256Verified = finalResult.sha256Verified,
                        bytesTransferred = storage.totalBytes,
                    )
                }
                else -> Unit
            }
        }
    }
}
