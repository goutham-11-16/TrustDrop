package com.trustdrop.app.transfer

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
import java.net.Socket
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

interface DriveChannel : Closeable {
    val path: TransferPath
    val maxSliceBytes: Int
    val highWaterMarkBytes: Long

    suspend fun send(frame: DriveFrame): Boolean
    suspend fun receive(timeoutMs: Long): DriveFrame?
    suspend fun awaitWritable(highWaterBytes: Long)
    fun bufferedAmountBytes(): Long = 0L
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

    override suspend fun awaitWritable(highWaterBytes: Long) = Unit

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
 * (LAN TCP, WebRTC DataChannel, etc.) on Linux Desktop.
 */
object DriveSessionDriver {

    suspend fun runSender(
        channel: DriveChannel,
        txId: String,
        sourceFile: File,
        fileName: String,
        fileSize: Long,
        sha256Expected: String,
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

        val peerSupportsFrameAck = AtomicBoolean(false)
        val sentBytes = AtomicLong(initialDoneBytes)
        val ackedBytes = AtomicLong(initialDoneBytes)
        val ackedMissingChunks = AtomicInteger(0)
        val lastReportedBytes = AtomicLong(initialDoneBytes)
        val lastPeerActivityMs = AtomicLong(System.currentTimeMillis())
        val remotePaused = AtomicBoolean(false)
        val remoteCancelReason = AtomicReference<String?>(null)
        val finalReply = CompletableDeferred<DriveFrame>()
        val ackStateLock = Any()
        var missingAckCursor = 0
        val windowWakeup = AtomicReference<CompletableDeferred<Unit>?>(null)
        var lastAckProgressEmitMs = 0L

        return coroutineScope {
            val readerJob = launch(Dispatchers.IO) {
                while (isActive && !isCancelled() && !finalReply.isCompleted) {
                    val callStart = System.currentTimeMillis()
                    val frame = channel.receive(1_000L)
                    if (frame == null) {
                        if (System.currentTimeMillis() - callStart < 50L) {
                            delay(50L)
                        }
                        continue
                    }
                    if (frame.transferId != txId) continue
                    lastPeerActivityMs.set(System.currentTimeMillis())
                    when (frame) {
                        is DriveFrame.FrameAck -> {
                            var newAckedBytes: Long
                            synchronized(ackStateLock) {
                                peerSupportsFrameAck.set(true)
                                newAckedBytes = ackedBytes.get()
                                var newAckedCount = ackedMissingChunks.get()
                                while (missingAckCursor < missingIndices.size &&
                                    missingIndices[missingAckCursor] <= frame.highestChunkIndex
                                ) {
                                    val ackedIdx = missingIndices[missingAckCursor]
                                    val chunkLen = DriveChunker.chunkRange(ackedIdx, fileSize, chunkSize).length.toLong()
                                    newAckedBytes = (newAckedBytes + chunkLen).coerceAtMost(fileSize)
                                    newAckedCount += 1
                                    missingAckCursor += 1
                                }
                                ackedBytes.set(newAckedBytes)
                                ackedMissingChunks.set(newAckedCount)
                                windowWakeup.get()?.complete(Unit)
                            }
                            val now = System.currentTimeMillis()
                            if (newAckedBytes > lastReportedBytes.get() &&
                                (now - lastAckProgressEmitMs >= 80L || newAckedBytes >= fileSize)
                            ) {
                                lastAckProgressEmitMs = now
                                lastReportedBytes.set(newAckedBytes)
                                onProgress(newAckedBytes, fileSize)
                            }
                        }
                        is DriveFrame.Pause -> {
                            remotePaused.set(frame.paused)
                            windowWakeup.get()?.complete(Unit)
                            onRemotePaused(frame.paused)
                        }
                        is DriveFrame.Cancel -> {
                            remoteCancelReason.compareAndSet(
                                null,
                                frame.reason.ifBlank { "Transfer rejected by receiver" },
                            )
                            finalReply.complete(frame)
                            windowWakeup.get()?.complete(Unit)
                            break
                        }
                        is DriveFrame.Ack -> {
                            finalReply.complete(frame)
                            windowWakeup.get()?.complete(Unit)
                            break
                        }
                        else -> Unit
                    }
                }
            }

            try {
                val streamError = withContext(Dispatchers.IO) {
                    runCatching {
                        streamMissingChunks(
                            channel = channel,
                            sourceFile = sourceFile,
                            txId = txId,
                            fileSize = fileSize,
                            chunkSize = chunkSize,
                            missingIndices = missingIndices,
                            initialDoneBytes = initialDoneBytes,
                            peerSupportsFrameAck = peerSupportsFrameAck,
                            sentBytes = sentBytes,
                            ackedBytes = ackedBytes,
                            ackedMissingChunks = ackedMissingChunks,
                            lastReportedBytes = lastReportedBytes,
                            lastPeerActivityMs = lastPeerActivityMs,
                            remotePaused = remotePaused,
                            remoteCancelReason = remoteCancelReason,
                            finalReply = finalReply,
                            armWakeup = { w -> windowWakeup.set(w) },
                            clearWakeup = { w -> windowWakeup.compareAndSet(w, null) },
                            isPaused = isPaused,
                            isCancelled = isCancelled,
                            onProgress = onProgress,
                        )
                    }.getOrElse { err ->
                        if (err is CancellationException) throw err
                        err.message ?: "Failed reading $fileName"
                    }
                }

                if (streamError == "CANCELLED") {
                    channel.send(DriveFrame.Cancel(txId, "Cancelled by sender"))
                    return@coroutineScope DriveSendOutcome.Cancelled
                }
                if (streamError != null) {
                    return@coroutineScope DriveSendOutcome.Failed(streamError)
                }

                if (!channel.send(DriveFrame.Complete(txId))) {
                    return@coroutineScope DriveSendOutcome.Failed("Connection dropped before completion confirmation")
                }

                val deadline = System.currentTimeMillis() + DriveConstants.PEER_SILENCE_TIMEOUT_MS * 2L
                while (System.currentTimeMillis() < deadline) {
                    if (isCancelled()) return@coroutineScope DriveSendOutcome.Cancelled
                    val frame = withTimeoutOrNull(250L) { finalReply.await() } ?: continue
                    when (frame) {
                        is DriveFrame.Ack -> {
                            if (fileSize > lastReportedBytes.get()) {
                                lastReportedBytes.set(fileSize)
                                onProgress(fileSize, fileSize)
                            }
                            return@coroutineScope DriveSendOutcome.Completed(
                                path = channel.path,
                                sha256Verified = frame.sha256Verified,
                                bytesTransferred = fileSize,
                            )
                        }
                        is DriveFrame.Cancel -> {
                            return@coroutineScope DriveSendOutcome.Failed(
                                frame.reason.ifBlank { "Transfer aborted by receiver" },
                            )
                        }
                        else -> Unit
                    }
                }
                DriveSendOutcome.Failed("Receiver did not confirm SHA-256 completion in time")
            } finally {
                readerJob.cancel()
            }
        }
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
        sourceFile: File,
        txId: String,
        fileSize: Long,
        chunkSize: Int,
        missingIndices: IntArray,
        initialDoneBytes: Long,
        peerSupportsFrameAck: AtomicBoolean,
        sentBytes: AtomicLong,
        ackedBytes: AtomicLong,
        ackedMissingChunks: AtomicInteger,
        lastReportedBytes: AtomicLong,
        lastPeerActivityMs: AtomicLong,
        remotePaused: AtomicBoolean,
        remoteCancelReason: AtomicReference<String?>,
        finalReply: CompletableDeferred<DriveFrame>,
        armWakeup: (CompletableDeferred<Unit>) -> Unit,
        clearWakeup: (CompletableDeferred<Unit>) -> Unit,
        isPaused: () -> Boolean,
        isCancelled: () -> Boolean,
        onProgress: suspend (Long, Long) -> Unit,
    ): String? {
        if (fileSize <= 0L || missingIndices.isEmpty()) return null
        if (!sourceFile.exists() || !sourceFile.canRead()) {
            return "Unable to read source file: ${sourceFile.absolutePath}"
        }
        var lastFallbackUiUpdateMs = 0L
        var pausedSent = false
        var sentChunksStarted = 0
        val maxSlice = channel.maxSliceBytes
        val sliceBuffer = ByteArray(maxSlice)
        val fallbackHighWater = minOf(channel.highWaterMarkBytes, DriveConstants.MAX_IN_FLIGHT_BYTES)

        fun isWindowBlocked(subOffset: Int): Boolean {
            if (!peerSupportsFrameAck.get()) return false
            val inFlightBytes = (sentBytes.get() - ackedBytes.get()).coerceAtLeast(0L)
            val inFlightChunks = (sentChunksStarted - ackedMissingChunks.get()).coerceAtLeast(0)
            val chunkLimitReached = subOffset == 0 && inFlightChunks >= DriveConstants.MAX_IN_FLIGHT_CHUNKS
            val byteLimitReached = if (chunkSize.toLong() <= DriveConstants.MAX_IN_FLIGHT_BYTES) {
                inFlightBytes >= DriveConstants.MAX_IN_FLIGHT_BYTES
            } else {
                // For >= 10 GiB files (4 MiB chunks), gate on >= 1 whole chunk at chunk boundaries
                subOffset == 0 && inFlightChunks >= 1
            }
            return chunkLimitReached || byteLimitReached
        }

        FileInputStream(sourceFile).use { fis ->
            val fc = fis.channel
            for (chunkIdx in missingIndices) {
                val range = DriveChunker.chunkRange(chunkIdx, fileSize, chunkSize)
                var subOffset = 0
                while (subOffset < range.length) {
                    while (true) {
                        if (isCancelled()) return "CANCELLED"
                        remoteCancelReason.get()?.let { return it }
                        val paused = isPaused()
                        if (paused != pausedSent) {
                            pausedSent = paused
                            channel.send(DriveFrame.Pause(txId, paused))
                        }
                        if (paused || remotePaused.get()) {
                            lastPeerActivityMs.set(System.currentTimeMillis())
                            delay(120L)
                            continue
                        }
                        if (!isWindowBlocked(subOffset)) break
                        if (System.currentTimeMillis() - lastPeerActivityMs.get() >= DriveConstants.PEER_SILENCE_TIMEOUT_MS) {
                            return "Receiver stopped acknowledging chunks in time"
                        }
                        val waiter = CompletableDeferred<Unit>()
                        armWakeup(waiter)
                        if (isWindowBlocked(subOffset) && !finalReply.isCompleted && !isCancelled()) {
                            withTimeoutOrNull(120L) { waiter.await() }
                        }
                        clearWakeup(waiter)
                    }

                    val sliceLen = minOf(maxSlice, range.length - subOffset)
                    val bb = ByteBuffer.wrap(sliceBuffer, 0, sliceLen)
                    var totalRead = 0
                    while (totalRead < sliceLen) {
                        val read = fc.read(bb, range.offset + subOffset + totalRead)
                        if (read <= 0) break
                        totalRead += read
                    }
                    if (totalRead != sliceLen) {
                        return "Unexpected EOF reading file chunk $chunkIdx"
                    }

                    channel.awaitWritable(fallbackHighWater)
                    if (subOffset == 0) {
                        sentChunksStarted += 1
                    }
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
                    val sentNow = sentBytes.addAndGet(sliceLen.toLong())
                    // Fallback progress only when legacy peer has not sent any FRAME_ACK past the initial 1 MiB window
                    if (!peerSupportsFrameAck.get() && (sentNow - initialDoneBytes) > DriveConstants.MAX_IN_FLIGHT_BYTES) {
                        val now = System.currentTimeMillis()
                        if (now - lastFallbackUiUpdateMs >= 80L || sentNow >= fileSize) {
                            lastFallbackUiUpdateMs = now
                            val drained = (sentNow - channel.bufferedAmountBytes())
                                .coerceIn(lastReportedBytes.get(), fileSize)
                            if (drained > lastReportedBytes.get()) {
                                lastReportedBytes.set(drained)
                                onProgress(drained, fileSize)
                            }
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
        var chunksSinceAck = 0
        var bytesSinceAck = 0L
        var lastAckedContiguousIdx = storage.bitmap.highestContiguousIndex()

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
                    val writeRes = withContext(Dispatchers.IO) {
                        storage.writeChunkSliceWithStatus(
                            index = frame.index,
                            subOffset = frame.subOffset,
                            chunkTotalLen = frame.chunkTotalLength,
                            data = frame.data,
                        )
                    }
                    if (writeRes.chunkCompleted) {
                        chunksSinceAck += 1
                        bytesSinceAck += frame.chunkTotalLength.toLong()
                    }
                    val doneBytes = writeRes.completedBytes
                    val now = System.currentTimeMillis()
                    if (now - lastUiUpdateMs >= 80L || doneBytes >= storage.totalBytes) {
                        lastUiUpdateMs = now
                        onProgress(doneBytes, storage.totalBytes)
                    }
                    val ackThresholdMet = chunksSinceAck >= DriveConstants.ACK_INTERVAL_CHUNKS ||
                        bytesSinceAck >= DriveConstants.ACK_INTERVAL_BYTES ||
                        writeRes.allCompleted
                    if (ackThresholdMet && writeRes.highestContiguousChunk > lastAckedContiguousIdx) {
                        lastAckedContiguousIdx = writeRes.highestContiguousChunk
                        chunksSinceAck = 0
                        bytesSinceAck = 0L
                        channel.send(DriveFrame.FrameAck(txId, writeRes.highestContiguousChunk))
                    }
                }
                is DriveFrame.Pause -> onRemotePaused(frame.paused)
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
