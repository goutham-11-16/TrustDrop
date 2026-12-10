package com.trustdrop.app.transfer

import android.content.Context
import android.net.Uri
import com.trustdrop.app.data.TransferPath
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.FileInputStream
import java.net.Socket
import java.nio.ByteBuffer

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
        var doneBytes = resumeBitmap.completedBytes(fileSize, chunkSize)
        if (doneBytes > 0L) {
            onProgress(doneBytes, fileSize)
        }

        val streamError = withContext(Dispatchers.IO) {
            runCatching {
                streamMissingChunks(
                    channel = channel,
                    ctx = ctx,
                    txId = txId,
                    uri = Uri.parse(fileUriStr),
                    fileSize = fileSize,
                    chunkSize = chunkSize,
                    missingIndices = missingIndices,
                    initialDoneBytes = doneBytes,
                    isPaused = isPaused,
                    isCancelled = isCancelled,
                    onBytesSent = { updatedDone ->
                        doneBytes = updatedDone
                        onProgress(updatedDone, fileSize)
                    },
                )
            }.getOrElse { err ->
                if (err is CancellationException) throw err
                err.message ?: "Failed reading $fileName"
            }
        }

        if (streamError == "CANCELLED") {
            channel.send(DriveFrame.Cancel(txId, "Cancelled by sender"))
            return DriveSendOutcome.Cancelled
        }
        if (streamError != null) {
            return DriveSendOutcome.Failed(streamError)
        }

        if (!channel.send(DriveFrame.Complete(txId))) {
            return DriveSendOutcome.Failed("Connection dropped before completion confirmation")
        }

        // Wait up to PEER_SILENCE_TIMEOUT_MS for final SHA-256 verification Ack (handling pause frames if any)
        val deadline = System.currentTimeMillis() + DriveConstants.PEER_SILENCE_TIMEOUT_MS
        while (System.currentTimeMillis() < deadline) {
            if (isCancelled()) return DriveSendOutcome.Cancelled
            val frame = channel.receive(10_000L) ?: continue
            if (frame.transferId != txId) continue
            when (frame) {
                is DriveFrame.Ack -> {
                    return DriveSendOutcome.Completed(
                        path = channel.path,
                        sha256Verified = frame.sha256Verified,
                        bytesTransferred = fileSize,
                    )
                }
                is DriveFrame.Cancel -> {
                    return DriveSendOutcome.Failed(frame.reason.ifBlank { "Transfer aborted by receiver" })
                }
                is DriveFrame.Pause -> onRemotePaused(frame.paused)
                else -> Unit
            }
        }
        return DriveSendOutcome.Failed("Receiver did not confirm SHA-256 completion in time")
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
        ctx: Context,
        txId: String,
        uri: Uri,
        fileSize: Long,
        chunkSize: Int,
        missingIndices: IntArray,
        initialDoneBytes: Long,
        isPaused: () -> Boolean,
        isCancelled: () -> Boolean,
        onBytesSent: suspend (Long) -> Unit,
    ): String? {
        if (fileSize <= 0L || missingIndices.isEmpty()) return null
        var sentSoFar = initialDoneBytes
        var lastUiUpdateMs = 0L
        var pausedSent = false
        val maxSlice = channel.maxSliceBytes
        val sliceBuffer = ByteArray(maxSlice)

        val pfd = runCatching { ctx.contentResolver.openFileDescriptor(uri, "r") }.getOrNull()
        if (pfd != null) {
            pfd.use { fd ->
                FileInputStream(fd.fileDescriptor).use { fis ->
                    val fc = fis.channel
                    for (chunkIdx in missingIndices) {
                        val range = DriveChunker.chunkRange(chunkIdx, fileSize, chunkSize)
                        var subOffset = 0
                        while (subOffset < range.length) {
                            while (true) {
                                if (isCancelled()) return "CANCELLED"
                                val paused = isPaused()
                                if (paused != pausedSent) {
                                    pausedSent = paused
                                    channel.send(DriveFrame.Pause(txId, paused))
                                }
                                if (!paused) break
                                delay(120L)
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
                            sentSoFar += sliceLen
                            val now = System.currentTimeMillis()
                            if (now - lastUiUpdateMs >= 80L || sentSoFar >= fileSize) {
                                lastUiUpdateMs = now
                                onBytesSent(sentSoFar)
                            }
                        }
                    }
                }
            }
            return null
        }

        // Fallback sequential reader when provider doesn't expose seekable FD
        val missingSet = missingIndices.toHashSet()
        ctx.contentResolver.openInputStream(uri)?.use { input ->
            val chunkBuf = ByteArray(chunkSize)
            val totalChunks = DriveChunker.chunkCount(fileSize, chunkSize)
            for (chunkIdx in 0 until totalChunks) {
                val range = DriveChunker.chunkRange(chunkIdx, fileSize, chunkSize)
                var readTotal = 0
                while (readTotal < range.length) {
                    val n = input.read(chunkBuf, readTotal, range.length - readTotal)
                    if (n <= 0) break
                    readTotal += n
                }
                if (readTotal != range.length) return "Unexpected EOF reading source file"
                if (!missingSet.contains(chunkIdx)) continue

                var subOffset = 0
                while (subOffset < range.length) {
                    while (true) {
                        if (isCancelled()) return "CANCELLED"
                        val paused = isPaused()
                        if (paused != pausedSent) {
                            pausedSent = paused
                            channel.send(DriveFrame.Pause(txId, paused))
                        }
                        if (!paused) break
                        delay(120L)
                    }
                    val sliceLen = minOf(maxSlice, range.length - subOffset)
                    channel.awaitWritable(channel.highWaterMarkBytes)
                    val ok = channel.send(
                        DriveFrame.Chunk(
                            transferId = txId,
                            index = chunkIdx,
                            subOffset = subOffset,
                            chunkTotalLength = range.length,
                            data = chunkBuf.copyOfRange(subOffset, subOffset + sliceLen),
                        ),
                    )
                    if (!ok) return "P2P channel closed mid-transfer"
                    subOffset += sliceLen
                    sentSoFar += sliceLen
                    val now = System.currentTimeMillis()
                    if (now - lastUiUpdateMs >= 80L || sentSoFar >= fileSize) {
                        lastUiUpdateMs = now
                        onBytesSent(sentSoFar)
                    }
                }
            }
            return null
        }
        return "Unable to open source file"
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
