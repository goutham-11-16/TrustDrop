package com.trustdrop.app.platform

import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.channels.FileLock
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Ensures only a single TrustDrop Desktop instance holds the LAN HTTP/multicast ports and
 * WebSocket session. When launched again (e.g. via Windows Explorer `Send to -> TrustDrop`),
 * the secondary launch forwards CLI file paths to the primary instance over loopback IPC and exits.
 */
class SingleInstanceLock(
    private val dataDir: File = PlatformInfo.dataDir(),
) : Closeable {

    private var lockFileStream: RandomAccessFile? = null
    private var fileLock: FileLock? = null
    private var ipcServer: ServerSocket? = null
    private val running = AtomicBoolean(false)
    private val executor = Executors.newSingleThreadExecutor()

    private val lockFile = File(dataDir, "instance.lock")
    private val portFile = File(dataDir, "instance.port")

    /**
     * Attempts to become the primary instance. Returns `true` if acquired; if `false`,
     * forwards [args] (file paths / flags) to the active primary instance.
     */
    fun acquireOrForward(
        args: Array<String>,
        onExternalActivation: (List<String>) -> Unit,
    ): Boolean {
        dataDir.mkdirs()
        val raf = RandomAccessFile(lockFile, "rw")
        val lock = runCatching { raf.channel.tryLock() }.getOrNull()
        if (lock == null) {
            runCatching { raf.close() }
            forwardToPrimary(args.toList())
            return false
        }

        lockFileStream = raf
        fileLock = lock
        running.set(true)

        val server = ServerSocket(0, 8, InetAddress.getLoopbackAddress())
        ipcServer = server
        portFile.writeText(server.localPort.toString(), Charsets.UTF_8)

        executor.submit {
            while (running.get() && !server.isClosed) {
                runCatching {
                    server.accept().use { client ->
                        client.soTimeout = 2_000
                        val raw = client.getInputStream().bufferedReader(Charsets.UTF_8).readText().trim()
                        val arr = runCatching { JSONObject(raw).optJSONArray("args") }.getOrNull()
                        val forwarded = buildList {
                            if (arr != null) {
                                for (i in 0 until arr.length()) {
                                    val s = arr.optString(i).trim()
                                    if (s.isNotBlank()) add(s)
                                }
                            }
                        }
                        onExternalActivation(forwarded)
                    }
                }
            }
        }
        return true
    }

    private fun forwardToPrimary(args: List<String>): Boolean {
        val port = runCatching { portFile.readText(Charsets.UTF_8).trim().toInt() }.getOrNull() ?: return false
        if (port !in 1..65535) return false
        return runCatching {
            Socket().use { sock ->
                sock.connect(InetSocketAddress(InetAddress.getLoopbackAddress(), port), 1_500)
                val payload = JSONObject().put("args", JSONArray(args)).toString()
                sock.getOutputStream().use { out ->
                    out.write(payload.toByteArray(Charsets.UTF_8))
                    out.flush()
                }
            }
            true
        }.getOrDefault(false)
    }

    override fun close() {
        running.set(false)
        runCatching { ipcServer?.close() }
        ipcServer = null
        runCatching { portFile.delete() }
        runCatching { fileLock?.release() }
        fileLock = null
        runCatching { lockFileStream?.close() }
        lockFileStream = null
        runCatching { executor.shutdownNow() }
    }
}
