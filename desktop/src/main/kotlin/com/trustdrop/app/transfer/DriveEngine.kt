package com.trustdrop.app.transfer

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import kotlin.math.ceil
import kotlin.math.min

/**
 * Native Kotlin implementation of AlterSend's @altersend/drive chunked P2P transfer engine:
 * adaptive chunk tiers, offset pread/pwrite, resume bitmap, binary framing, and silence watchdogs.
 */
object DriveConstants {
    const val PEER_SILENCE_TIMEOUT_MS: Long = 60_000L
    const val DEFAULT_HIGH_WATER_BYTES: Long = 4L * 1024L * 1024L
    const val MAX_IN_FLIGHT_BYTES: Long = 1024L * 1024L // 1 MiB end-to-end sliding window
    const val MAX_IN_FLIGHT_CHUNKS: Int = 16 // Max 8-16 un-ACKed chunks in flight
    const val ACK_INTERVAL_CHUNKS: Int = 4
    const val ACK_INTERVAL_BYTES: Long = 256L * 1024L
    const val LAN_MAX_SLICE_BYTES: Int = 256 * 1024
    const val WEBRTC_MAX_SLICE_BYTES: Int = 32 * 1024
    const val MAX_WIRE_FRAME_BYTES: Int = 2 * 1024 * 1024
}

data class ChunkRange(
    val offset: Long,
    val length: Int,
)

object DriveChunker {
    private const val KB = 1024
    private const val MB = 1024 * KB
    private const val GB = 1024L * MB

    fun selectChunkSize(fileSize: Long): Int {
        return when {
            fileSize < 1L * MB -> 64 * KB
            fileSize < 100L * MB -> 256 * KB
            fileSize < 10L * GB -> 1 * MB
            else -> 4 * MB
        }
    }

    fun chunkCount(fileSize: Long, chunkSize: Int): Int {
        if (fileSize <= 0L) return 0
        require(chunkSize > 0) { "chunkSize must be positive" }
        return ceil(fileSize.toDouble() / chunkSize.toDouble()).toInt()
    }

    fun chunkRange(index: Int, fileSize: Long, chunkSize: Int): ChunkRange {
        val offset = index.toLong() * chunkSize.toLong()
        if (offset >= fileSize) return ChunkRange(offset = fileSize, length = 0)
        val remaining = (fileSize - offset).coerceAtMost(chunkSize.toLong()).toInt()
        return ChunkRange(offset = offset, length = remaining)
    }

    fun isValidGeometry(fileSize: Long, chunkSize: Int): Boolean {
        return fileSize >= 0L && chunkSize == selectChunkSize(fileSize)
    }
}

/**
 * Thread-safe chunk completion bitmap compatible with resume serialization.
 */
class ChunkBitmap private constructor(
    val size: Int,
    private val bits: ByteArray,
) {
    private var setBits: Int = 0
    private var highestContiguous: Int = -1

    init {
        var contiguousBroken = false
        for (i in 0 until size) {
            if (getInternal(i)) {
                setBits++
                if (!contiguousBroken) {
                    highestContiguous = i
                }
            } else {
                contiguousBroken = true
            }
        }
    }

    constructor(size: Int) : this(
        size = size.coerceAtLeast(0),
        bits = ByteArray(((size.coerceAtLeast(0) + 7) / 8)),
    )

    private fun getInternal(index: Int): Boolean {
        return (bits[index ushr 3].toInt() and (1 shl (index and 7))) != 0
    }

    @Synchronized
    fun get(index: Int): Boolean {
        if (index < 0 || index >= size) return false
        return getInternal(index)
    }

    @Synchronized
    fun set(index: Int): Boolean {
        require(index in 0 until size) { "Bitmap index $index out of range 0..<$size" }
        val byteIdx = index ushr 3
        val mask = 1 shl (index and 7)
        val cur = bits[byteIdx].toInt()
        return if ((cur and mask) == 0) {
            bits[byteIdx] = (cur or mask).toByte()
            setBits++
            if (index == highestContiguous + 1) {
                var curIdx = index
                while (curIdx < size && getInternal(curIdx)) {
                    highestContiguous = curIdx
                    curIdx++
                }
            }
            true
        } else {
            false
        }
    }

    @Synchronized
    fun highestContiguousIndex(): Int = highestContiguous

    @Synchronized
    fun count(): Int = setBits

    @Synchronized
    fun allSet(): Boolean = setBits == size

    @Synchronized
    fun missingIndices(): IntArray {
        val missingCount = (size - setBits).coerceAtLeast(0)
        val out = IntArray(missingCount)
        var cursor = 0
        for (i in 0 until size) {
            if (!getInternal(i)) {
                out[cursor++] = i
            }
        }
        return out
    }

    @Synchronized
    fun completedBytes(fileSize: Long, chunkSize: Int): Long {
        if (size == 0 || fileSize <= 0L) return 0L
        var total = 0L
        for (i in 0 until size) {
            if (getInternal(i)) {
                total += DriveChunker.chunkRange(i, fileSize, chunkSize).length
            }
        }
        return total.coerceAtMost(fileSize)
    }

    @Synchronized
    fun serialize(): ByteArray = bits.copyOf()

    companion object {
        fun deserialize(size: Int, rawBits: ByteArray): ChunkBitmap {
            val expectedLen = (size.coerceAtLeast(0) + 7) / 8
            require(rawBits.size == expectedLen) {
                "Bitmap length ${rawBits.size} bytes, expected $expectedLen for $size chunks"
            }
            return ChunkBitmap(size, rawBits.copyOf())
        }
    }
}

sealed interface DriveFrame {
    val transferId: String

    data class Start(
        override val transferId: String,
        val fileName: String,
        val fileSize: Long,
        val chunkSize: Int,
        val sha256Expected: String,
    ) : DriveFrame

    data class Need(
        override val transferId: String,
        val completedBitmap: ByteArray,
    ) : DriveFrame

    data class Chunk(
        override val transferId: String,
        val index: Int,
        val subOffset: Int,
        val chunkTotalLength: Int,
        val data: ByteArray,
    ) : DriveFrame

    data class Complete(
        override val transferId: String,
    ) : DriveFrame

    data class Ack(
        override val transferId: String,
        val sha256Verified: Boolean,
        val savedTo: String,
    ) : DriveFrame

    data class Cancel(
        override val transferId: String,
        val reason: String,
    ) : DriveFrame

    data class Pause(
        override val transferId: String,
        val paused: Boolean,
    ) : DriveFrame

    data class FrameAck(
        override val transferId: String,
        val highestChunkIndex: Int,
    ) : DriveFrame
}

object DriveWireCodec {
    private const val TYPE_START: Byte = 0x01
    private const val TYPE_NEED: Byte = 0x02
    private const val TYPE_CHUNK: Byte = 0x03
    private const val TYPE_COMPLETE: Byte = 0x04
    private const val TYPE_ACK: Byte = 0x05
    private const val TYPE_CANCEL: Byte = 0x06
    private const val TYPE_PAUSE: Byte = 0x07
    private const val TYPE_FRAME_ACK: Byte = 0x08

    fun encode(frame: DriveFrame): ByteArray {
        val baos = ByteArrayOutputStream(256)
        val dos = DataOutputStream(baos)
        when (frame) {
            is DriveFrame.Start -> {
                dos.writeByte(TYPE_START.toInt())
                writeStr(dos, frame.transferId)
                writeStr(dos, frame.fileName)
                dos.writeLong(frame.fileSize)
                dos.writeInt(frame.chunkSize)
                writeStr(dos, frame.sha256Expected)
            }
            is DriveFrame.Need -> {
                dos.writeByte(TYPE_NEED.toInt())
                writeStr(dos, frame.transferId)
                dos.writeInt(frame.completedBitmap.size)
                dos.write(frame.completedBitmap)
            }
            is DriveFrame.Chunk -> {
                dos.writeByte(TYPE_CHUNK.toInt())
                writeStr(dos, frame.transferId)
                dos.writeInt(frame.index)
                dos.writeInt(frame.subOffset)
                dos.writeInt(frame.chunkTotalLength)
                dos.writeInt(frame.data.size)
                dos.write(frame.data)
            }
            is DriveFrame.Complete -> {
                dos.writeByte(TYPE_COMPLETE.toInt())
                writeStr(dos, frame.transferId)
            }
            is DriveFrame.Ack -> {
                dos.writeByte(TYPE_ACK.toInt())
                writeStr(dos, frame.transferId)
                dos.writeBoolean(frame.sha256Verified)
                writeStr(dos, frame.savedTo)
            }
            is DriveFrame.Cancel -> {
                dos.writeByte(TYPE_CANCEL.toInt())
                writeStr(dos, frame.transferId)
                writeStr(dos, frame.reason)
            }
            is DriveFrame.Pause -> {
                dos.writeByte(TYPE_PAUSE.toInt())
                writeStr(dos, frame.transferId)
                dos.writeBoolean(frame.paused)
            }
            is DriveFrame.FrameAck -> {
                dos.writeByte(TYPE_FRAME_ACK.toInt())
                writeStr(dos, frame.transferId)
                dos.writeInt(frame.highestChunkIndex)
            }
        }
        dos.flush()
        return baos.toByteArray()
    }

    fun decode(bytes: ByteArray): DriveFrame? {
        if (bytes.isEmpty()) return null
        return runCatching {
            val dis = DataInputStream(ByteArrayInputStream(bytes))
            when (dis.readByte()) {
                TYPE_START -> {
                    val txId = readStr(dis)
                    val fileName = readStr(dis)
                    val fileSize = dis.readLong()
                    val chunkSize = dis.readInt()
                    val sha = readStr(dis)
                    DriveFrame.Start(txId, fileName, fileSize, chunkSize, sha)
                }
                TYPE_NEED -> {
                    val txId = readStr(dis)
                    val len = dis.readInt()
                    require(len in 0..DriveConstants.MAX_WIRE_FRAME_BYTES)
                    val bmp = ByteArray(len)
                    dis.readFully(bmp)
                    DriveFrame.Need(txId, bmp)
                }
                TYPE_CHUNK -> {
                    val txId = readStr(dis)
                    val index = dis.readInt()
                    val subOffset = dis.readInt()
                    val chunkTotal = dis.readInt()
                    val len = dis.readInt()
                    require(len in 0..DriveConstants.MAX_WIRE_FRAME_BYTES)
                    val data = ByteArray(len)
                    dis.readFully(data)
                    DriveFrame.Chunk(txId, index, subOffset, chunkTotal, data)
                }
                TYPE_COMPLETE -> DriveFrame.Complete(readStr(dis))
                TYPE_ACK -> {
                    val txId = readStr(dis)
                    val verified = dis.readBoolean()
                    val savedTo = readStr(dis)
                    DriveFrame.Ack(txId, verified, savedTo)
                }
                TYPE_CANCEL -> {
                    val txId = readStr(dis)
                    val reason = readStr(dis)
                    DriveFrame.Cancel(txId, reason)
                }
                TYPE_PAUSE -> {
                    val txId = readStr(dis)
                    val paused = dis.readBoolean()
                    DriveFrame.Pause(txId, paused)
                }
                TYPE_FRAME_ACK -> {
                    val txId = readStr(dis)
                    val highestChunk = dis.readInt()
                    DriveFrame.FrameAck(txId, highestChunk)
                }
                else -> null
            }
        }.getOrNull()
    }

    fun writeTcpFrame(dos: DataOutputStream, frame: DriveFrame) {
        val encoded = encode(frame)
        dos.writeInt(encoded.size)
        dos.write(encoded)
        dos.flush()
    }

    fun readTcpFrame(dis: DataInputStream): DriveFrame? {
        val len = try {
            dis.readInt()
        } catch (_: EOFException) {
            return null
        }
        if (len <= 0 || len > DriveConstants.MAX_WIRE_FRAME_BYTES) {
            throw IllegalStateException("Invalid Drive frame length: $len")
        }
        val payload = ByteArray(len)
        dis.readFully(payload)
        return decode(payload) ?: throw IllegalStateException("Malformed Drive frame payload")
    }

    private fun writeStr(dos: DataOutputStream, text: String) {
        val raw = text.toByteArray(Charsets.UTF_8)
        dos.writeInt(raw.size)
        dos.write(raw)
    }

    private fun readStr(dis: DataInputStream): String {
        val len = dis.readInt()
        require(len in 0..65_536) { "Invalid string length $len" }
        val raw = ByteArray(len)
        dis.readFully(raw)
        return String(raw, Charsets.UTF_8)
    }
}

/**
 * Manages offset random-access partial files and resume bitmaps under <cacheDir>/rx_parts.
 */
class DriveResumeStorage(
    private val rxPartsDir: File,
    private val senderDeviceId: String,
    private val fileName: String,
    val totalBytes: Long,
    val expectedHash: String,
) {
    val chunkSize: Int = DriveChunker.selectChunkSize(totalBytes.coerceAtLeast(0L))
    val totalChunks: Int = DriveChunker.chunkCount(totalBytes.coerceAtLeast(0L), chunkSize)

    private val safeKey: String = buildResumeKey(senderDeviceId, fileName, totalBytes, expectedHash)
    val partFile: File = File(rxPartsDir.apply { mkdirs() }, "rx_$safeKey.part")
    private val bitmapFile: File = File(rxPartsDir, "rx_$safeKey.bitmap")
    private val metaFile: File = File(rxPartsDir, "rx_$safeKey.meta")

    val writeLock = Any()
    private var raf: RandomAccessFile? = null
    private val sliceCounters = IntArray(totalChunks)
    private var writesSinceFlush = 0

    val bitmap: ChunkBitmap = loadOrCreateBitmap()

    private fun loadOrCreateBitmap(): ChunkBitmap {
        pruneOldPartials(rxPartsDir)
        val expectedMeta = "$totalBytes|$chunkSize|${expectedHash.trim().lowercase()}"
        if (partFile.exists() && bitmapFile.exists() && metaFile.exists()) {
            val savedMeta = runCatching { metaFile.readText(Charsets.UTF_8).trim() }.getOrNull()
            if (savedMeta == expectedMeta && totalChunks > 0) {
                val restored = runCatching {
                    ChunkBitmap.deserialize(totalChunks, bitmapFile.readBytes())
                }.getOrNull()
                if (restored != null) {
                    for (i in 0 until totalChunks) {
                        if (restored.get(i)) {
                            sliceCounters[i] = DriveChunker.chunkRange(i, totalBytes, chunkSize).length
                        }
                    }
                    return restored
                }
            }
        }
        runCatching {
            if (partFile.exists()) partFile.delete()
            if (bitmapFile.exists()) bitmapFile.delete()
            metaFile.writeText(expectedMeta, Charsets.UTF_8)
        }
        return ChunkBitmap(totalChunks)
    }

    fun initialCompletedBytes(): Long = bitmap.completedBytes(totalBytes, chunkSize)

    /**
     * Returns the exact contiguous byte offset from 0 verified in the resume bitmap and present
     * in [partFile], suitable for linear HTTP stream resume (LocalSend LAN path).
     */
    fun contiguousCompletedOffset(): Long {
        if (totalBytes <= 0L) return 0L
        synchronized(writeLock) {
            var contiguous = 0L
            for (i in 0 until totalChunks) {
                if (!bitmap.get(i)) break
                val range = DriveChunker.chunkRange(i, totalBytes, chunkSize)
                contiguous = range.offset + range.length.toLong()
            }
            if (contiguous > 0L && (!partFile.exists() || partFile.length() < contiguous)) {
                return 0L
            }
            return contiguous.coerceAtMost(totalBytes)
        }
    }

    /**
     * Opens [partFile] for contiguous buffered HTTP streaming starting at [offset].
     */
    fun openContiguousHandle(offset: Long): RandomAccessFile {
        synchronized(writeLock) {
            runCatching { raf?.close() }
            val handle = RandomAccessFile(partFile, "rw")
            if (totalBytes > 0L && handle.length() < totalBytes) {
                runCatching { handle.setLength(totalBytes) }
            }
            handle.seek(offset.coerceAtLeast(0L))
            raf = handle
            return handle
        }
    }

    /**
     * Marks chunks fully covered by contiguous bytes `[0, contiguousEnd]` as completed.
     */
    fun markContiguousBytesWritten(contiguousEnd: Long, forcePersist: Boolean = false) {
        if (totalBytes <= 0L || totalChunks <= 0) return
        synchronized(writeLock) {
            var dirty = false
            for (i in 0 until totalChunks) {
                val range = DriveChunker.chunkRange(i, totalBytes, chunkSize)
                val chunkEnd = range.offset + range.length.toLong()
                if (contiguousEnd >= chunkEnd) {
                    if (!bitmap.get(i)) {
                        bitmap.set(i)
                        sliceCounters[i] = range.length
                        dirty = true
                        writesSinceFlush += 1
                    }
                } else {
                    break
                }
            }
            if (forcePersist || (dirty && (writesSinceFlush >= 8 || bitmap.allSet()))) {
                persistBitmapLocked()
                writesSinceFlush = 0
            }
        }
    }

    data class SliceWriteResult(
        val completedBytes: Long,
        val chunkCompleted: Boolean,
        val highestContiguousChunk: Int,
        val allCompleted: Boolean,
    )

    fun writeChunkSlice(index: Int, subOffset: Int, chunkTotalLen: Int, data: ByteArray): Long {
        return writeChunkSliceWithStatus(index, subOffset, chunkTotalLen, data).completedBytes
    }

    fun writeChunkSliceWithStatus(
        index: Int,
        subOffset: Int,
        chunkTotalLen: Int,
        data: ByteArray,
    ): SliceWriteResult {
        if (totalBytes == 0L) {
            return SliceWriteResult(
                completedBytes = 0L,
                chunkCompleted = false,
                highestContiguousChunk = -1,
                allCompleted = true,
            )
        }
        require(index in 0 until totalChunks) { "Chunk $index out of range 0..<$totalChunks" }
        val expectedRange = DriveChunker.chunkRange(index, totalBytes, chunkSize)
        require(chunkTotalLen == expectedRange.length) {
            "Chunk $index expected length ${expectedRange.length}, got $chunkTotalLen"
        }
        require(subOffset >= 0 && subOffset + data.size <= expectedRange.length) {
            "Slice bounds $subOffset+${data.size} exceed chunk length ${expectedRange.length}"
        }

        synchronized(writeLock) {
            if (bitmap.get(index)) {
                return SliceWriteResult(
                    completedBytes = bitmap.completedBytes(totalBytes, chunkSize),
                    chunkCompleted = false,
                    highestContiguousChunk = bitmap.highestContiguousIndex(),
                    allCompleted = bitmap.allSet(),
                )
            }
            val handle = raf ?: RandomAccessFile(partFile, "rw").also {
                if (totalBytes > 0L && it.length() == 0L) {
                    runCatching { it.setLength(totalBytes) }
                }
                raf = it
            }
            handle.seek(expectedRange.offset + subOffset.toLong())
            handle.write(data)
            sliceCounters[index] += data.size
            var newlyCompleted = false
            if (sliceCounters[index] >= expectedRange.length) {
                newlyCompleted = bitmap.set(index)
                writesSinceFlush += 1
                if (writesSinceFlush >= 4 || bitmap.allSet()) {
                    persistBitmapLocked()
                    writesSinceFlush = 0
                }
            }
            return SliceWriteResult(
                completedBytes = bitmap.completedBytes(totalBytes, chunkSize),
                chunkCompleted = newlyCompleted,
                highestContiguousChunk = bitmap.highestContiguousIndex(),
                allCompleted = bitmap.allSet(),
            )
        }
    }

    fun writeWholeWsChunk(index: Int, chunkOffset: Long, data: ByteArray): Long {
        if (totalBytes == 0L) {
            synchronized(writeLock) {
                if (!partFile.exists()) partFile.createNewFile()
            }
            return 0L
        }
        val expectedRange = DriveChunker.chunkRange(index, totalBytes, chunkSize)
        if (expectedRange.length == data.size && chunkOffset == expectedRange.offset) {
            return writeChunkSlice(index, 0, data.size, data)
        }
        // Fallback when WS peer used smaller packet size (e.g. 32 KB) than Drive tier
        synchronized(writeLock) {
            val handle = raf ?: RandomAccessFile(partFile, "rw").also { raf = it }
            handle.seek(chunkOffset)
            handle.write(data)
            return min(totalBytes, chunkOffset + data.size)
        }
    }

    fun persistBitmap() {
        synchronized(writeLock) {
            persistBitmapLocked()
        }
    }

    private fun persistBitmapLocked() {
        runCatching {
            if (!rxPartsDir.exists()) rxPartsDir.mkdirs()
            bitmapFile.writeBytes(bitmap.serialize())
        }
    }

    fun flushAndClose() {
        synchronized(writeLock) {
            persistBitmapLocked()
            runCatching { raf?.fd?.sync() }
            runCatching { raf?.close() }
            raf = null
        }
    }

    fun clearAllArtifacts() {
        synchronized(writeLock) {
            runCatching { raf?.close() }
            raf = null
            runCatching { partFile.delete() }
            runCatching { bitmapFile.delete() }
            runCatching { metaFile.delete() }
        }
    }

    companion object {
        private const val MAX_PARTIAL_AGE_MS = 48L * 60L * 60L * 1000L

        private fun buildResumeKey(
            senderDeviceId: String,
            fileName: String,
            totalBytes: Long,
            expectedHash: String,
        ): String {
            val raw = "${senderDeviceId.trim()}|${fileName.trim()}|$totalBytes|${expectedHash.trim().lowercase()}"
            val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
            return digest.joinToString("") { "%02x".format(it) }.take(24)
        }

        private fun pruneOldPartials(dir: File) {
            val cutoff = System.currentTimeMillis() - MAX_PARTIAL_AGE_MS
            dir.listFiles()?.forEach { file ->
                if (file.isFile && file.lastModified() < cutoff) {
                    runCatching { file.delete() }
                }
            }
        }
    }
}
