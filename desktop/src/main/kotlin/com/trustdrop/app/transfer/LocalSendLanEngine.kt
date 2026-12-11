package com.trustdrop.app.transfer

import com.trustdrop.app.data.TransferPath
import com.trustdrop.app.platform.PlatformInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.net.DatagramPacket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.min

/**
 * Shared LocalSend-derived constants for zero-overhead LAN discovery and HTTP/1.1 streaming.
 */
object LocalSendLanConstants {
    /** Same 224.0.0.0/24 link-local multicast group proven on Android Wi-Fi drivers in LocalSend. */
    const val MULTICAST_GROUP = "224.0.0.167"

    /** Dedicated TrustDrop LAN discovery UDP port (distinct from LocalSend's 53317). */
    const val MULTICAST_PORT = 53318

    /** LocalSend multicast announcement burst schedule (ms). */
    val ANNOUNCE_DELAYS_MS = longArrayOf(100L, 500L, 2_000L)

    /** 512 KiB coalesced disk/network I/O buffer matching LocalSend `save.rs`. */
    const val WRITE_BUFFER_SIZE = 512 * 1024

    /** Kernel TCP SO_SNDBUF / SO_RCVBUF size for LAN HTTP streaming. */
    const val SOCKET_BUFFER_SIZE = 512 * 1024

    /** Automatic retry count on HTTP 422 checksum mismatch (LocalSend `_maxUploadAttempts`). */
    const val MAX_UPLOAD_ATTEMPTS = 3

    /** Concurrent file uploads over LAN HTTP (`Pool(2)` in LocalSend `upload_isolate.dart`). */
    const val LAN_UPLOAD_CONCURRENCY = 2

    /** Minimum UI progress callback spacing during high-throughput LAN streaming. */
    const val PROGRESS_EMIT_INTERVAL_MS = 80L

    /** Socket connect timeout per candidate LAN IP. */
    const val CONNECT_TIMEOUT_MS = 1_500

    /** Socket read timeout while streaming HTTP requests/responses. */
    const val STREAM_SO_TIMEOUT_MS = 20_000

    /** Protocol tag used in discovery packets and `/info`. */
    const val PROTO_VERSION = "trustdrop-lan-v1"
}

data class LanDiscoveredPeer(
    val deviceId: String,
    val userId: String,
    val deviceName: String,
    val ips: List<String>,
    val port: Int,
    val seenAtMs: Long,
)

object LocalSendLanNetwork {
    private val VIRTUAL_ADAPTER_TOKENS = listOf(
        "vethernet",
        "hyper-v",
        "wsl",
        "vmware",
        "virtualbox",
        "vbox",
        "docker",
        "virbr",
        "tailscale",
        "wireguard",
        "zerotier",
        "hamachi",
        "tap-windows",
        "wintun",
        "npcap",
        "bluetooth",
        "teredo",
        "isatap",
    )

    internal fun isVirtualOrTunnelAdapterName(name: String, displayName: String = ""): Boolean {
        val n = name.trim().lowercase()
        val d = displayName.trim().lowercase()
        if (n.startsWith("tun") || n.startsWith("tap") || n.startsWith("ppp") || n.startsWith("dummy")) {
            return true
        }
        return VIRTUAL_ADAPTER_TOKENS.any { token -> n.contains(token) || d.contains(token) }
    }

    internal fun collectPhysicalMulticastInterfaces(): List<NetworkInterface> {
        val out = mutableListOf<NetworkInterface>()
        runCatching {
            val ifaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching
            while (ifaces.hasMoreElements()) {
                val nif = ifaces.nextElement()
                if (!nif.isUp || nif.isLoopback || nif.isVirtual) continue
                if (!nif.supportsMulticast()) continue
                if (isVirtualOrTunnelAdapterName(nif.name.orEmpty(), nif.displayName.orEmpty())) continue
                val hasPrivateIpv4 = nif.inetAddresses.asSequence().any { addr ->
                    addr is Inet4Address && !addr.isLoopbackAddress && !addr.isLinkLocalAddress && !addr.isMulticastAddress
                }
                if (hasPrivateIpv4) out.add(nif)
            }
        }
        return out
    }

    /**
     * Enumerates active private IPv4 addresses on physical LAN/Wi-Fi/Ethernet interfaces,
     * excluding Windows virtual switches (Hyper-V/WSL), VPN tunnels, and loopback adapters.
     */
    fun collectLocalLanIpv4s(): List<String> {
        val primary = mutableListOf<String>()
        val secondary = mutableListOf<String>()
        runCatching {
            val ifaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching
            while (ifaces.hasMoreElements()) {
                val iface = ifaces.nextElement()
                if (!iface.isUp || iface.isLoopback || iface.isVirtual) continue
                val name = iface.name.orEmpty().lowercase()
                val display = iface.displayName.orEmpty().lowercase()
                if (isVirtualOrTunnelAdapterName(name, display)) continue
                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress && !addr.isLinkLocalAddress && !addr.isMulticastAddress) {
                        val host = addr.hostAddress?.trim().orEmpty()
                        if (host.isNotBlank()) {
                            val isPhysicalLan = addr.isSiteLocalAddress ||
                                name.startsWith("wlan") || name.startsWith("eth") || name.startsWith("en") ||
                                display.contains("wi-fi") || display.contains("wifi") || display.contains("ethernet")
                            if (isPhysicalLan) {
                                primary.add(host)
                            } else {
                                secondary.add(host)
                            }
                        }
                    }
                }
            }
        }
        return (primary + secondary).distinct()
    }

    /**
     * Races candidate LAN IPs concurrently and returns the first connected TCP socket configured
     * with 512 KiB kernel buffers and `tcpNoDelay = true`.
     */
    suspend fun connectFirstEndpoint(
        ips: List<String>,
        port: Int,
        timeoutMs: Int = LocalSendLanConstants.CONNECT_TIMEOUT_MS,
        soTimeoutMs: Int = LocalSendLanConstants.STREAM_SO_TIMEOUT_MS,
    ): Socket? = withContext(Dispatchers.IO) {
        val distinct = ips.map { it.trim() }.filter { it.isNotBlank() }.distinct().take(6)
        if (distinct.isEmpty() || port !in 1..65535) return@withContext null

        val winner = AtomicBoolean(false)
        val wonSocket = AtomicReference<Socket?>(null)
        coroutineScope {
            val jobs = distinct.map { host ->
                launch {
                    val sock = Socket()
                    try {
                        sock.connect(InetSocketAddress(host, port), timeoutMs)
                        sock.soTimeout = soTimeoutMs
                        sock.tcpNoDelay = true
                        sock.sendBufferSize = LocalSendLanConstants.SOCKET_BUFFER_SIZE
                        sock.receiveBufferSize = LocalSendLanConstants.SOCKET_BUFFER_SIZE
                        if (winner.compareAndSet(false, true)) {
                            wonSocket.set(sock)
                        } else {
                            runCatching { sock.close() }
                        }
                    } catch (_: Throwable) {
                        runCatching { sock.close() }
                    }
                }
            }
            for (job in jobs) {
                if (winner.get()) break
                job.join()
            }
            jobs.forEach { if (it.isActive) it.cancel() }
        }
        wonSocket.get()
    }

    internal fun skipExactly(input: InputStream, bytesToSkip: Long, scratch: ByteArray): Boolean {
        if (bytesToSkip <= 0L) return true
        if (input is FileInputStream) {
            val positioned = runCatching {
                input.channel.position(bytesToSkip)
                true
            }.getOrDefault(false)
            if (positioned) return true
        }
        var remaining = bytesToSkip
        while (remaining > 0L) {
            val toRead = min(remaining, scratch.size.toLong()).toInt()
            val n = input.read(scratch, 0, toRead)
            if (n < 0) return false
            remaining -= n
        }
        return true
    }

    internal fun digestToPrefixedHex(digestBytes: ByteArray): String {
        val hex = StringBuilder(digestBytes.size * 2 + 7)
        hex.append("sha256:")
        for (b in digestBytes) {
            val v = b.toInt() and 0xFF
            if (v < 0x10) hex.append('0')
            hex.append(Integer.toHexString(v))
        }
        return hex.toString()
    }
}

/**
 * LocalSend-style UDP Multicast LAN Peer Discovery (`224.0.0.167:53318`).
 * Discovers TrustDrop peers on the same Wi-Fi/Ethernet subnet in <200 ms even before signaling.
 */
class LocalSendLanDiscovery(
    private val scope: CoroutineScope,
    private val multicastGroup: String = LocalSendLanConstants.MULTICAST_GROUP,
    private val multicastPort: Int = LocalSendLanConstants.MULTICAST_PORT,
) : Closeable {

    val peers = ConcurrentHashMap<String, LanDiscoveredPeer>()

    private val running = AtomicBoolean(false)
    @Volatile private var listenerJob: Job? = null
    @Volatile private var announceJob: Job? = null
    @Volatile private var multicastSocket: MulticastSocket? = null
    
    @Volatile private var deviceIdProvider: () -> String = { "" }
    @Volatile private var userIdProvider: () -> String = { "" }
    @Volatile private var deviceNameProvider: () -> String = { "TrustDrop Device" }
    @Volatile private var httpPortProvider: () -> Int = { 0 }

    fun start(
        deviceIdProvider: () -> String,
        userIdProvider: () -> String,
        deviceNameProvider: () -> String,
        httpPortProvider: () -> Int,
    ) {
        this.deviceIdProvider = deviceIdProvider
        this.userIdProvider = userIdProvider
        this.deviceNameProvider = deviceNameProvider
        this.httpPortProvider = httpPortProvider

        if (!running.compareAndSet(false, true)) {
            announceBurst()
            return
        }

        listenerJob = scope.launch(Dispatchers.IO) {
                        var consecutiveErrors = 0
            while (running.get() && isActive) {
                var sock: MulticastSocket? = null
                try {
                    val groupAddr = InetAddress.getByName(multicastGroup)
                    sock = MulticastSocket(multicastPort).apply {
                        reuseAddress = true
                        soTimeout = 1_500
                        timeToLive = 2
                        runCatching { joinGroup(groupAddr) }
                        runCatching {
                            val ifaces = LocalSendLanNetwork.collectPhysicalMulticastInterfaces()
                            ifaces.forEach { nif ->
                                runCatching { joinGroup(InetSocketAddress(groupAddr, multicastPort), nif) }
                            }
                        }
                    }
                    multicastSocket = sock
                    announceBurst()

                    val rxBuf = ByteArray(4096)
                    val packet = DatagramPacket(rxBuf, rxBuf.size)
                    while (running.get() && isActive) {
                        try {
                            sock.receive(packet)
                            consecutiveErrors = 0
                            handleDatagram(packet, groupAddr)
                            packet.length = rxBuf.size
                        } catch (_: SocketTimeoutException) {
                            // Periodic wakeup to check running flag
                        }
                    }
                } catch (err: Throwable) {
                    consecutiveErrors += 1
                    if (consecutiveErrors >= 10) {
                        System.err.println("[LocalSendDiscovery] Multicast loop backoff: ${err.message}")
                        delay(2_500L)
                        consecutiveErrors = 0
                    } else {
                        delay(350L)
                    }
                } finally {
                    runCatching { sock?.close() }
                    if (multicastSocket === sock) multicastSocket = null
                }
            }
                    }
    }

    fun announceBurst() {
        if (!running.get()) return
        announceJob?.cancel()
        announceJob = scope.launch(Dispatchers.IO) {
            val groupAddr = runCatching { InetAddress.getByName(multicastGroup) }.getOrNull() ?: return@launch
            for (delayMs in LocalSendLanConstants.ANNOUNCE_DELAYS_MS) {
                if (!running.get() || !isActive) return@launch
                delay(delayMs)
                sendPacket(groupAddr, multicastPort, announce = true)
            }
        }
    }

    fun getFreshPeer(deviceId: String, maxAgeMs: Long = 120_000L): LanDiscoveredPeer? {
        if (deviceId.isBlank()) return null
        val peer = peers[deviceId] ?: return null
        return if (System.currentTimeMillis() - peer.seenAtMs <= maxAgeMs) peer else null
    }

    private fun handleDatagram(packet: DatagramPacket, groupAddr: InetAddress) {
        val myDeviceId = deviceIdProvider().trim()
        val raw = runCatching {
            String(packet.data, packet.offset, packet.length, Charsets.UTF_8)
        }.getOrNull() ?: return
        val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return
        if (obj.optString("proto") != LocalSendLanConstants.PROTO_VERSION) return

        val peerDeviceId = obj.optString("deviceId").trim()
        if (peerDeviceId.isBlank() || (myDeviceId.isNotBlank() && peerDeviceId == myDeviceId)) return

        val port = obj.optInt("port", 0)
        if (port !in 1..65535) return

        val ips = LinkedHashSet<String>()
        packet.address?.hostAddress?.trim()?.takeIf { it.isNotBlank() && it != "0.0.0.0" }?.let { ips.add(it) }
        val extraIps = obj.optJSONArray("ips")
        if (extraIps != null) {
            for (i in 0 until extraIps.length()) {
                extraIps.optString(i).trim().takeIf { it.isNotBlank() }?.let { ips.add(it) }
            }
        }
        if (ips.isEmpty()) return

        peers[peerDeviceId] = LanDiscoveredPeer(
            deviceId = peerDeviceId,
            userId = obj.optString("userId").trim(),
            deviceName = obj.optString("deviceName").ifBlank { "TrustDrop Device" },
            ips = ips.toList(),
            port = port,
            seenAtMs = System.currentTimeMillis(),
        )

        if (obj.optBoolean("announce", false)) {
            val replyAddr = packet.address ?: groupAddr
            val replyPort = if (packet.port in 1..65535) packet.port else multicastPort
            sendPacket(replyAddr, replyPort, announce = false)
            if (replyPort != multicastPort) {
                sendPacket(replyAddr, multicastPort, announce = false)
            }
        }
    }

    private fun sendPacket(targetAddr: InetAddress, targetPort: Int, announce: Boolean) {
        val deviceId = deviceIdProvider().trim()
        val port = httpPortProvider()
        if (deviceId.isBlank() || port !in 1..65535) return
        val localIps = LocalSendLanNetwork.collectLocalLanIpv4s()
        if (localIps.isEmpty()) return

        val payload = JSONObject()
            .put("proto", LocalSendLanConstants.PROTO_VERSION)
            .put("deviceId", deviceId)
            .put("userId", userIdProvider().trim())
            .put("deviceName", deviceNameProvider().ifBlank { "TrustDrop Device" })
            .put("port", port)
            .put("ips", JSONArray(localIps))
            .put("announce", announce)
            .toString()
            .toByteArray(Charsets.UTF_8)

        runCatching {
            val sock = multicastSocket ?: return
            sock.send(DatagramPacket(payload, payload.size, targetAddr, targetPort))
        }
        if (PlatformInfo.isWindows && targetAddr.isMulticastAddress) {
            val nifs = LocalSendLanNetwork.collectPhysicalMulticastInterfaces()
            if (nifs.size > 1) {
                nifs.forEach { nif ->
                    runCatching {
                        MulticastSocket().use { ms ->
                            ms.timeToLive = 2
                            ms.networkInterface = nif
                            ms.send(DatagramPacket(payload, payload.size, targetAddr, targetPort))
                        }
                    }
                }
            }
        }
    }

    override fun close() {
        running.set(false)
        announceJob?.cancel()
        announceJob = null
        listenerJob?.cancel()
        listenerJob = null
        runCatching { multicastSocket?.close() }
        multicastSocket = null
                peers.clear()
    }
}

data class LanReceiverSession(
    val transferId: String,
    val expectedToken: String,
    val expectedHash: String,
    val totalBytes: Long,
    val storage: DriveResumeStorage,
    val autoVerifySha256: Boolean,
    val onConnected: suspend (Long) -> Unit,
    val onProgress: suspend (Long, Long) -> Unit,
    val isCancelled: () -> Boolean,
    val isPaused: () -> Boolean,
    val onFinalizeAndVerify: suspend () -> DriveFinalizationResult,
    val onCancelledBySender: suspend () -> Unit,
)

/**
 * Persistent LocalSend-style HTTP/1.1 LAN receiver server (`ServerSocket(0)`).
 *
 * Implements:
 * - `GET /api/trustdrop/lan/v1/info`
 * - `POST /api/trustdrop/lan/v1/prepare-upload` -> validates `lanToken`, returns `{accepted, resumeOffset}`
 * - `POST /api/trustdrop/lan/v1/upload?txId=...&token=...&offset=...` -> raw streaming into `512 KiB`
 *   buffered disk handle with inline SHA-256 verification (`HTTP 422` on checksum mismatch)
 * - `POST /api/trustdrop/lan/v1/cancel?txId=...&token=...`
 */
class LocalSendLanServer(
    private val scope: CoroutineScope,
    private val deviceIdProvider: () -> String,
    private val deviceNameProvider: () -> String,
    private val sessionLookup: (String) -> LanReceiverSession?,
    private val uiDispatcher: CoroutineDispatcher = Dispatchers.Main,
) : Closeable {

    private val running = AtomicBoolean(false)
    private val acceptExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val clientPool: ExecutorService = Executors.newCachedThreadPool()
    private val transferTokens = ConcurrentHashMap<String, String>()

    @Volatile private var serverSocket: ServerSocket? = null

    val localPort: Int
        get() = serverSocket?.localPort ?: 0

    fun ensureStarted(): Int {
        val current = serverSocket
        if (running.get() && current != null && !current.isClosed) {
            return current.localPort
        }
        return synchronized(this) {
            val existing = serverSocket
            if (running.get() && existing != null && !existing.isClosed) {
                return@synchronized existing.localPort
            }
            val srv = ServerSocket(0).apply {
                reuseAddress = true
                receiveBufferSize = LocalSendLanConstants.SOCKET_BUFFER_SIZE
                soTimeout = 0
            }
            serverSocket = srv
            running.set(true)
            acceptExecutor.execute { acceptLoop(srv) }
            srv.localPort
        }
    }

    fun registerTransferToken(transferId: String, token: String) {
        if (transferId.isNotBlank() && token.isNotBlank()) {
            transferTokens[transferId] = token
        }
    }

    fun unregisterTransferToken(transferId: String) {
        transferTokens.remove(transferId)
    }

    private fun acceptLoop(srv: ServerSocket) {
        while (running.get() && !srv.isClosed) {
            try {
                val client = srv.accept()
                client.soTimeout = LocalSendLanConstants.STREAM_SO_TIMEOUT_MS
                client.tcpNoDelay = true
                client.receiveBufferSize = LocalSendLanConstants.SOCKET_BUFFER_SIZE
                client.sendBufferSize = LocalSendLanConstants.SOCKET_BUFFER_SIZE
                clientPool.execute { handleClient(client) }
            } catch (_: Throwable) {
                if (!running.get() || srv.isClosed) break
            }
        }
    }

    private fun handleClient(client: Socket) {
        try {
            val input = BufferedInputStream(client.getInputStream(), 64 * 1024)
            val output = BufferedOutputStream(client.getOutputStream(), 8 * 1024)

            val requestLine = readHeaderLine(input) ?: return
            val parts = requestLine.split(' ')
            if (parts.size < 2) {
                writeJsonResponse(output, 400, "Bad Request", JSONObject().put("error", "Malformed request"))
                return
            }
            val method = parts[0].uppercase()
            val fullTarget = parts[1]
            val qIdx = fullTarget.indexOf('?')
            val path = if (qIdx >= 0) fullTarget.substring(0, qIdx) else fullTarget
            val query = parseQuery(if (qIdx >= 0) fullTarget.substring(qIdx + 1) else "")

            val headers = HashMap<String, String>()
            while (true) {
                val line = readHeaderLine(input) ?: break
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon > 0) {
                    headers[line.substring(0, colon).trim().lowercase()] =
                        line.substring(colon + 1).trim()
                }
            }

            when {
                method == "GET" && path == "/api/trustdrop/lan/v1/info" -> {
                    writeJsonResponse(
                        output,
                        200,
                        "OK",
                        JSONObject()
                            .put("proto", LocalSendLanConstants.PROTO_VERSION)
                            .put("deviceId", deviceIdProvider())
                            .put("deviceName", deviceNameProvider())
                            .put("port", localPort),
                    )
                }

                method == "POST" && path == "/api/trustdrop/lan/v1/prepare-upload" -> {
                    val contentLength = headers["content-length"]?.toIntOrNull()?.coerceIn(0, 64 * 1024) ?: 0
                    val bodyBytes = readFixedBytes(input, contentLength)
                    val body = runCatching { JSONObject(String(bodyBytes, Charsets.UTF_8)) }.getOrNull()
                        ?: return writeJsonResponse(output, 400, "Bad Request", JSONObject().put("error", "Invalid JSON"))

                    val txId = body.optString("txId").trim()
                    val token = body.optString("token").trim()
                    val session = authorize(txId, token)
                    if (session == null) {
                        writeJsonResponse(output, 403, "Forbidden", JSONObject().put("error", "Invalid session or token"))
                        return
                    }
                    val resumeOffset = session.storage.contiguousCompletedOffset()
                    writeJsonResponse(
                        output,
                        200,
                        "OK",
                        JSONObject()
                            .put("accepted", true)
                            .put("resumeOffset", resumeOffset)
                            .put("totalBytes", session.totalBytes),
                    )
                }

                method == "POST" && path == "/api/trustdrop/lan/v1/upload" -> {
                    val txId = query["txId"].orEmpty()
                    val token = query["token"].orEmpty().ifBlank { headers["x-trustdrop-token"].orEmpty() }
                    val offset = query["offset"]?.toLongOrNull() ?: 0L
                    val contentLength = headers["content-length"]?.toLongOrNull() ?: -1L
                    handleStreamingUpload(input, output, txId, token, offset, contentLength)
                }

                method == "POST" && path == "/api/trustdrop/lan/v1/cancel" -> {
                    val txId = query["txId"].orEmpty()
                    val token = query["token"].orEmpty().ifBlank { headers["x-trustdrop-token"].orEmpty() }
                    val session = authorize(txId, token)
                    if (session == null) {
                        writeJsonResponse(output, 403, "Forbidden", JSONObject().put("error", "Unauthorized"))
                        return
                    }
                    transferTokens.remove(txId)
                    kotlinx.coroutines.runBlocking { session.onCancelledBySender() }
                    writeJsonResponse(output, 200, "OK", JSONObject().put("cancelled", true))
                }

                else -> {
                    writeJsonResponse(output, 404, "Not Found", JSONObject().put("error", "Unknown endpoint"))
                }
            }
        } catch (err: Throwable) {
            if (err !is IOException) {
                System.err.println("[LocalSendLanServer] Unhandled LAN request exception: ${err.message}")
            }
        } finally {
            runCatching { client.close() }
        }
    }

    private fun authorize(txId: String, token: String): LanReceiverSession? {
        if (txId.isBlank() || token.isBlank()) return null
        val session = sessionLookup(txId) ?: return null
        val registeredToken = transferTokens[txId]
        val expected = registeredToken ?: session.expectedToken
        if (expected.isBlank() || expected != token) return null
        return session
    }

    private fun handleStreamingUpload(
        input: BufferedInputStream,
        output: BufferedOutputStream,
        txId: String,
        token: String,
        offset: Long,
        contentLength: Long,
    ) {
        val session = authorize(txId, token)
        if (session == null) {
            writeJsonResponse(output, 403, "Forbidden", JSONObject().put("error", "Unauthorized transfer"))
            return
        }
        val totalBytes = session.totalBytes.coerceAtLeast(0L)
        if (offset < 0L || offset > totalBytes) {
            writeJsonResponse(output, 400, "Bad Request", JSONObject().put("error", "Offset out of range"))
            return
        }
        val expectedRemaining = totalBytes - offset
        if (contentLength < 0L) {
            writeJsonResponse(output, 411, "Length Required", JSONObject().put("error", "Content-Length required"))
            return
        }
        if (contentLength != expectedRemaining) {
            writeJsonResponse(
                output,
                409,
                "Conflict",
                JSONObject()
                    .put("error", "Expected $expectedRemaining bytes from offset $offset, got $contentLength"),
            )
            return
        }

        kotlinx.coroutines.runBlocking { session.onConnected(offset) }

        val storage = session.storage
        val ioBuf = ByteArray(LocalSendLanConstants.WRITE_BUFFER_SIZE)
        val digest = MessageDigest.getInstance("SHA-256")
        if (offset > 0L) {
            // Feed already-persisted prefix [0, offset) into SHA-256 before continuing inline hashing
            var prefixLeft = offset
            FileInputStream(storage.partFile).use { fis ->
                while (prefixLeft > 0L) {
                    val n = fis.read(ioBuf, 0, min(prefixLeft, ioBuf.size.toLong()).toInt())
                    if (n <= 0) {
                        storage.clearAllArtifacts()
                        writeJsonResponse(output, 409, "Conflict", JSONObject().put("error", "Resume prefix missing"))
                        return
                    }
                    digest.update(ioBuf, 0, n)
                    prefixLeft -= n
                }
            }
        }

        val raf = storage.openContiguousHandle(offset)
        var writtenEnd = offset
        var remaining = contentLength
        var lastEmitAt = 0L

        while (remaining > 0L) {
            if (session.isCancelled()) {
                storage.clearAllArtifacts()
                transferTokens.remove(txId)
                writeJsonResponse(output, 499, "Client Closed Request", JSONObject().put("cancelled", true))
                return
            }
            val toRead = min(remaining, ioBuf.size.toLong()).toInt()
            val n = try {
                input.read(ioBuf, 0, toRead)
            } catch (timeout: SocketTimeoutException) {
                if (session.isPaused() && !session.isCancelled()) {
                    continue
                }
                throw timeout
            }
            if (n < 0) {
                // Early EOF (pause or drop) — save contiguous resume progress cleanly without discarding file
                storage.markContiguousBytesWritten(writtenEnd, forcePersist = true)
                storage.flushAndClose()
                writeJsonResponse(
                    output,
                    499,
                    "Partial Saved",
                    JSONObject().put("resumeOffset", storage.contiguousCompletedOffset()),
                )
                return
            }
            raf.write(ioBuf, 0, n)
            digest.update(ioBuf, 0, n)
            writtenEnd += n
            remaining -= n
            storage.markContiguousBytesWritten(writtenEnd, forcePersist = (remaining == 0L))

            val now = System.currentTimeMillis()
            if (now - lastEmitAt >= LocalSendLanConstants.PROGRESS_EMIT_INTERVAL_MS || remaining == 0L) {
                lastEmitAt = now
                scope.launch(uiDispatcher) { session.onProgress(writtenEnd, totalBytes) }
            }
        }

        storage.flushAndClose()

        val actualHash = LocalSendLanNetwork.digestToPrefixedHex(digest.digest())
        val expectedNorm = session.expectedHash.trim().lowercase()
        val shouldCheckHash = session.autoVerifySha256 && expectedNorm.isNotBlank() && expectedNorm != "sha256:pending"
        if (shouldCheckHash && actualHash != expectedNorm) {
            // Match LocalSend `save.rs` (`422` HashMismatch): wipe corrupt partial file so retry starts fresh
            storage.clearAllArtifacts()
            writeJsonResponse(
                output,
                422,
                "Unprocessable Entity",
                JSONObject()
                    .put("verified", false)
                    .put("error", "SHA-256 checksum mismatch"),
            )
            return
        }

        val finalization = kotlinx.coroutines.runBlocking { session.onFinalizeAndVerify() }
        transferTokens.remove(txId)
        writeJsonResponse(
            output,
            200,
            "OK",
            JSONObject()
                .put("verified", finalization.sha256Verified)
                .put("savedTo", finalization.savedToLabel),
        )
    }

    private fun readHeaderLine(input: BufferedInputStream, maxLen: Int = 8 * 1024): String? {
        val baos = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b == -1) return if (baos.size() == 0) null else baos.toString("UTF-8")
            if (b == '\n'.code) break
            if (b != '\r'.code) {
                baos.write(b)
                if (baos.size() > maxLen) return null
            }
        }
        return baos.toString("UTF-8")
    }

    private fun readFixedBytes(input: BufferedInputStream, len: Int): ByteArray {
        val buf = ByteArray(len)
        var off = 0
        while (off < len) {
            val n = input.read(buf, off, len - off)
            if (n <= 0) break
            off += n
        }
        return if (off == len) buf else buf.copyOf(off)
    }

    private fun parseQuery(rawQuery: String): Map<String, String> {
        if (rawQuery.isBlank()) return emptyMap()
        val out = HashMap<String, String>()
        rawQuery.split('&').forEach { pair ->
            val eq = pair.indexOf('=')
            if (eq > 0) {
                val k = URLDecoder.decode(pair.substring(0, eq), "UTF-8")
                val v = URLDecoder.decode(pair.substring(eq + 1), "UTF-8")
                out[k] = v
            }
        }
        return out
    }

    private fun writeJsonResponse(
        output: BufferedOutputStream,
        statusCode: Int,
        reason: String,
        body: JSONObject,
    ) {
        val bytes = body.toString().toByteArray(Charsets.UTF_8)
        val headers = buildString {
            append("HTTP/1.1 ").append(statusCode).append(' ').append(reason).append("\r\n")
            append("Content-Type: application/json; charset=utf-8\r\n")
            append("Content-Length: ").append(bytes.size).append("\r\n")
            append("Connection: close\r\n\r\n")
        }.toByteArray(Charsets.US_ASCII)
        runCatching {
            output.write(headers)
            output.write(bytes)
            output.flush()
        }
    }

    override fun close() {
        running.set(false)
        transferTokens.clear()
        runCatching { serverSocket?.close() }
        serverSocket = null
        runCatching { acceptExecutor.shutdownNow() }
        runCatching { clientPool.shutdownNow() }
    }
}

enum class LocalSendLanUploadStatus {
    DELIVERED,
    HANDSHAKE_FAILED,
    STREAM_FAILED,
    CANCELLED,
}

data class LocalSendLanUploadResult(
    val status: LocalSendLanUploadStatus,
    val errorMessage: String? = null,
)

/**
 * LocalSend-style streaming HTTP/1.1 LAN uploader:
 * - Pre-check & byte-offset resume via `POST /prepare-upload`
 * - Raw HTTP body streaming via `POST /upload?txId=...&token=...&offset=...` with `512 KiB` buffer
 * - Up to 3 automatic retries on HTTP `422` checksum mismatch (`MAX_UPLOAD_ATTEMPTS`)
 * - Graceful pause/resume & immediate cancel propagation (`POST /cancel`)
 */
object LocalSendLanClient {

    suspend fun uploadFile(
        ips: List<String>,
        port: Int,
        txId: String,
        token: String,
        fileSizeBytes: Long,
        openInputStream: () -> InputStream?,
        isPaused: () -> Boolean,
        isCancelled: () -> Boolean,
        onConnected: suspend (Long) -> Unit,
        onProgress: suspend (Long, Long) -> Unit,
        uiDispatcher: CoroutineDispatcher = Dispatchers.Main,
    ): LocalSendLanUploadResult {
        if (ips.isEmpty() || port !in 1..65535 || token.isBlank()) {
            return LocalSendLanUploadResult(LocalSendLanUploadStatus.HANDSHAKE_FAILED)
        }

        val initialOffset = queryPrepareUpload(ips, port, txId, token)
            ?: return LocalSendLanUploadResult(LocalSendLanUploadStatus.HANDSHAKE_FAILED)

        onConnected(initialOffset)
        var currentOffset = initialOffset
        var lastError: String? = null

        for (attempt in 1..LocalSendLanConstants.MAX_UPLOAD_ATTEMPTS) {
            if (isCancelled()) {
                sendCancelSignal(ips, port, txId, token)
                return LocalSendLanUploadResult(LocalSendLanUploadStatus.CANCELLED)
            }
            if (attempt > 1) {
                currentOffset = queryPrepareUpload(ips, port, txId, token)
                    ?: return LocalSendLanUploadResult(
                        LocalSendLanUploadStatus.STREAM_FAILED,
                        lastError ?: "LAN peer disconnected during retry",
                    )
            }

            while (isPaused()) {
                if (isCancelled()) {
                    sendCancelSignal(ips, port, txId, token)
                    return LocalSendLanUploadResult(LocalSendLanUploadStatus.CANCELLED)
                }
                delay(120L)
            }

            val outcome = streamOnce(
                ips = ips,
                port = port,
                txId = txId,
                token = token,
                fileSizeBytes = fileSizeBytes,
                resumeOffset = currentOffset,
                openInputStream = openInputStream,
                isPaused = isPaused,
                isCancelled = isCancelled,
                onProgress = onProgress,
                uiDispatcher = uiDispatcher,
            )

            when (outcome) {
                is AttemptOutcome.Delivered -> {
                    onProgress(fileSizeBytes, fileSizeBytes)
                    return LocalSendLanUploadResult(LocalSendLanUploadStatus.DELIVERED)
                }
                is AttemptOutcome.Cancelled -> {
                    sendCancelSignal(ips, port, txId, token)
                    return LocalSendLanUploadResult(LocalSendLanUploadStatus.CANCELLED)
                }
                is AttemptOutcome.PausedInterrupt -> {
                    while (isPaused()) {
                        if (isCancelled()) {
                            sendCancelSignal(ips, port, txId, token)
                            return LocalSendLanUploadResult(LocalSendLanUploadStatus.CANCELLED)
                        }
                        delay(120L)
                    }
                    // Loop back to re-prepare and resume from exact saved offset without burning attempts
                    lastError = null
                    continue
                }
                is AttemptOutcome.RetryableChecksumMismatch -> {
                    lastError = outcome.message
                    if (attempt < LocalSendLanConstants.MAX_UPLOAD_ATTEMPTS) {
                        delay(160L)
                    }
                }
                is AttemptOutcome.Failed -> {
                    lastError = outcome.message
                    if (attempt >= LocalSendLanConstants.MAX_UPLOAD_ATTEMPTS) break
                    delay(200L)
                }
            }
        }

        return LocalSendLanUploadResult(
            LocalSendLanUploadStatus.STREAM_FAILED,
            lastError ?: "LAN transfer interrupted",
        )
    }

    private sealed interface AttemptOutcome {
        data object Delivered : AttemptOutcome
        data object Cancelled : AttemptOutcome
        data object PausedInterrupt : AttemptOutcome
        data class RetryableChecksumMismatch(val message: String) : AttemptOutcome
        data class Failed(val message: String) : AttemptOutcome
    }

    private suspend fun queryPrepareUpload(
        ips: List<String>,
        port: Int,
        txId: String,
        token: String,
    ): Long? {
        val sock = LocalSendLanNetwork.connectFirstEndpoint(ips, port) ?: return null
        return withContext(Dispatchers.IO) {
            try {
                val payload = JSONObject()
                    .put("txId", txId)
                    .put("token", token)
                    .toString()
                    .toByteArray(Charsets.UTF_8)
                val out = BufferedOutputStream(sock.getOutputStream(), 4096)
                val req = buildString {
                    append("POST /api/trustdrop/lan/v1/prepare-upload HTTP/1.1\r\n")
                    append("Host: ").append(sock.inetAddress?.hostAddress ?: "localhost").append(':').append(port).append("\r\n")
                    append("Content-Type: application/json; charset=utf-8\r\n")
                    append("Content-Length: ").append(payload.size).append("\r\n")
                    append("Connection: close\r\n\r\n")
                }.toByteArray(Charsets.US_ASCII)
                out.write(req)
                out.write(payload)
                out.flush()

                val resp = readHttpResponse(BufferedInputStream(sock.getInputStream(), 8192))
                    ?: return@withContext null
                if (resp.statusCode != 200) return@withContext null
                val json = JSONObject(resp.body)
                if (!json.optBoolean("accepted", false)) return@withContext null
                json.optLong("resumeOffset", 0L).coerceAtLeast(0L)
            } catch (_: Throwable) {
                null
            } finally {
                runCatching { sock.close() }
            }
        }
    }

    private suspend fun streamOnce(
        ips: List<String>,
        port: Int,
        txId: String,
        token: String,
        fileSizeBytes: Long,
        resumeOffset: Long,
        openInputStream: () -> InputStream?,
        isPaused: () -> Boolean,
        isCancelled: () -> Boolean,
        onProgress: suspend (Long, Long) -> Unit,
        uiDispatcher: CoroutineDispatcher = Dispatchers.Main,
    ): AttemptOutcome {
        val sock = LocalSendLanNetwork.connectFirstEndpoint(
            ips = ips,
            port = port,
            soTimeoutMs = 45_000,
        ) ?: return AttemptOutcome.Failed("Unable to reconnect to LAN receiver")

        return withContext(Dispatchers.IO) {
            try {
                val contentLength = (fileSizeBytes - resumeOffset).coerceAtLeast(0L)
                val out = BufferedOutputStream(sock.getOutputStream(), LocalSendLanConstants.WRITE_BUFFER_SIZE)
                val encodedTxId = URLEncoder.encode(txId, "UTF-8")
                val encodedToken = URLEncoder.encode(token, "UTF-8")
                val reqHead = buildString {
                    append("POST /api/trustdrop/lan/v1/upload?txId=").append(encodedTxId)
                    append("&token=").append(encodedToken)
                    append("&offset=").append(resumeOffset)
                    append(" HTTP/1.1\r\n")
                    append("Host: ").append(sock.inetAddress?.hostAddress ?: "localhost").append(':').append(port).append("\r\n")
                    append("Content-Type: application/octet-stream\r\n")
                    append("Content-Length: ").append(contentLength).append("\r\n")
                    append("Connection: close\r\n\r\n")
                }.toByteArray(Charsets.US_ASCII)
                out.write(reqHead)
                out.flush()

                var sentTotal = resumeOffset
                val ioBuf = ByteArray(LocalSendLanConstants.WRITE_BUFFER_SIZE)

                if (contentLength > 0L) {
                    val fileStream = openInputStream()
                        ?: return@withContext AttemptOutcome.Failed("Unable to open source file for LAN upload")
                    fileStream.use { fis ->
                        if (resumeOffset > 0L && !LocalSendLanNetwork.skipExactly(fis, resumeOffset, ioBuf)) {
                            return@withContext AttemptOutcome.Failed("Unable to seek file to resume offset $resumeOffset")
                        }
                        var remaining = contentLength
                        var lastUiUpdateMs = 0L
                        while (remaining > 0L) {
                            if (isCancelled()) return@withContext AttemptOutcome.Cancelled
                            if (isPaused()) {
                                out.flush()
                                return@withContext AttemptOutcome.PausedInterrupt
                            }
                            val toRead = min(remaining, ioBuf.size.toLong()).toInt()
                            val n = fis.read(ioBuf, 0, toRead)
                            if (n < 0) return@withContext AttemptOutcome.Failed("Unexpected EOF reading local file")
                            out.write(ioBuf, 0, n)
                            sentTotal += n
                            remaining -= n
                            val now = System.currentTimeMillis()
                            if (now - lastUiUpdateMs >= LocalSendLanConstants.PROGRESS_EMIT_INTERVAL_MS || remaining == 0L) {
                                lastUiUpdateMs = now
                                out.flush()
                                withContext(uiDispatcher) {
                                    onProgress(sentTotal, fileSizeBytes)
                                }
                            }
                        }
                    }
                }
                out.flush()

                val resp = readHttpResponse(BufferedInputStream(sock.getInputStream(), 8192))
                    ?: return@withContext AttemptOutcome.Failed("LAN receiver closed connection before final receipt")
                when (resp.statusCode) {
                    200 -> AttemptOutcome.Delivered
                    422 -> AttemptOutcome.RetryableChecksumMismatch("SHA-256 verification retry needed")
                    499 -> if (isCancelled()) AttemptOutcome.Cancelled else AttemptOutcome.PausedInterrupt
                    else -> {
                        val msg = runCatching { JSONObject(resp.body).optString("error") }.getOrNull()
                            ?.takeIf { it.isNotBlank() } ?: "LAN HTTP ${resp.statusCode}"
                        AttemptOutcome.Failed(msg)
                    }
                }
            } catch (err: Throwable) {
                if (err is CancellationException) throw err
                if (isCancelled()) AttemptOutcome.Cancelled
                else if (isPaused()) AttemptOutcome.PausedInterrupt
                else AttemptOutcome.Failed(err.message ?: "LAN stream error")
            } finally {
                runCatching { sock.close() }
            }
        }
    }

    private suspend fun sendCancelSignal(ips: List<String>, port: Int, txId: String, token: String) {
        val sock = LocalSendLanNetwork.connectFirstEndpoint(ips, port, timeoutMs = 900, soTimeoutMs = 1_500) ?: return
        withContext(Dispatchers.IO) {
            runCatching {
                val out = BufferedOutputStream(sock.getOutputStream(), 1024)
                val req = buildString {
                    append("POST /api/trustdrop/lan/v1/cancel?txId=")
                    append(URLEncoder.encode(txId, "UTF-8"))
                    append("&token=").append(URLEncoder.encode(token, "UTF-8"))
                    append(" HTTP/1.1\r\n")
                    append("Host: ").append(sock.inetAddress?.hostAddress ?: "localhost").append(':').append(port).append("\r\n")
                    append("Content-Length: 0\r\nConnection: close\r\n\r\n")
                }.toByteArray(Charsets.US_ASCII)
                out.write(req)
                out.flush()
            }
            runCatching { sock.close() }
        }
    }

    private data class HttpResponse(val statusCode: Int, val body: String)

    private fun readHttpResponse(input: BufferedInputStream): HttpResponse? {
        val statusLine = readLine(input) ?: return null
        val parts = statusLine.split(' ', limit = 3)
        val statusCode = parts.getOrNull(1)?.toIntOrNull() ?: return null
        var contentLength = -1
        while (true) {
            val line = readLine(input) ?: break
            if (line.isEmpty()) break
            val colon = line.indexOf(':')
            if (colon > 0) {
                val k = line.substring(0, colon).trim().lowercase()
                val v = line.substring(colon + 1).trim()
                if (k == "content-length") contentLength = v.toIntOrNull() ?: -1
            }
        }
        val bodyBytes = ByteArrayOutputStream()
        if (contentLength >= 0) {
            val buf = ByteArray(4096)
            var rem = contentLength
            while (rem > 0) {
                val n = input.read(buf, 0, min(rem, buf.size))
                if (n <= 0) break
                bodyBytes.write(buf, 0, n)
                rem -= n
            }
        } else {
            val buf = ByteArray(4096)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                bodyBytes.write(buf, 0, n)
            }
        }
        return HttpResponse(statusCode, bodyBytes.toString("UTF-8"))
    }

    private fun readLine(input: BufferedInputStream): String? {
        val baos = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b == -1) return if (baos.size() == 0) null else baos.toString("UTF-8")
            if (b == '\n'.code) break
            if (b != '\r'.code) baos.write(b)
        }
        return baos.toString("UTF-8")
    }
}
