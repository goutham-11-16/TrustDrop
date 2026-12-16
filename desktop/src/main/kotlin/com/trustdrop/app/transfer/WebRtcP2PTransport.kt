package com.trustdrop.app.transfer

import com.trustdrop.app.data.TransferPath
import com.trustdrop.app.network.IceServerSpec
import dev.onvoid.webrtc.CreateSessionDescriptionObserver
import dev.onvoid.webrtc.PeerConnectionFactory
import dev.onvoid.webrtc.PeerConnectionObserver
import dev.onvoid.webrtc.RTCAnswerOptions
import dev.onvoid.webrtc.RTCConfiguration
import dev.onvoid.webrtc.RTCDataChannel
import dev.onvoid.webrtc.RTCDataChannelBuffer
import dev.onvoid.webrtc.RTCDataChannelInit
import dev.onvoid.webrtc.RTCDataChannelObserver
import dev.onvoid.webrtc.RTCDataChannelState
import dev.onvoid.webrtc.RTCIceCandidate
import dev.onvoid.webrtc.RTCIceConnectionState
import dev.onvoid.webrtc.RTCIceServer
import dev.onvoid.webrtc.RTCIceTransportPolicy
import dev.onvoid.webrtc.RTCOfferOptions
import dev.onvoid.webrtc.RTCPeerConnection
import dev.onvoid.webrtc.RTCSdpType
import dev.onvoid.webrtc.RTCSessionDescription
import dev.onvoid.webrtc.SetSessionDescriptionObserver
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.nio.ByteBuffer
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean

/**
 * WebRTC DataChannel transport for Desktop (Windows & Linux) powered by `webrtc-java` (libwebrtc JNI),
 * interoperable with TrustDrop Android Phone & TV over `/ws` SDP/ICE signaling.
 */
class WebRtcP2PTransport(
    private val transferId: String,
    private val targetDeviceId: String,
    iceServerSpecs: List<IceServerSpec>,
    private val sendSignaling: (type: String, targetDeviceId: String, transferId: String, payload: JSONObject) -> Boolean,
) : DriveChannel {

    override val path: TransferPath = TransferPath.WEBRTC_P2P
    override val maxSliceBytes: Int = DriveConstants.WEBRTC_MAX_SLICE_BYTES
    override val highWaterMarkBytes: Long = DriveConstants.MAX_IN_FLIGHT_BYTES

    private val closed = AtomicBoolean(false)
    private val remoteDescSet = AtomicBoolean(false)
    private val pendingIceCandidates = Collections.synchronizedList(mutableListOf<RTCIceCandidate>())
    private val sendLock = Any()

    private val incomingFrames = Channel<DriveFrame>(capacity = Channel.UNLIMITED)
    private val channelOpened = CompletableDeferred<Boolean>()
    @Volatile
    private var writableWakeup: CompletableDeferred<Unit>? = null

    @Volatile
    private var peerConnection: RTCPeerConnection? = null
    @Volatile
    private var dataChannel: RTCDataChannel? = null

    init {
        ensureFactoryInitialized()
        val factory = sharedFactory ?: throw IllegalStateException("WebRTC PeerConnectionFactory unavailable on Desktop")
        val rtcConfig = RTCConfiguration().apply {
            iceServers = buildIceServersList(iceServerSpecs)
            iceTransportPolicy = RTCIceTransportPolicy.ALL
        }

        peerConnection = factory.createPeerConnection(
            rtcConfig,
            object : PeerConnectionObserver {
                override fun onIceCandidate(candidate: RTCIceCandidate?) {
                    if (candidate == null || closed.get()) return
                    val payload = JSONObject()
                        .put("candidate", candidate.sdp)
                        .put("sdpMid", candidate.sdpMid ?: "")
                        .put("sdpMLineIndex", candidate.sdpMLineIndex)
                    sendSignaling("rtc:ice-candidate", targetDeviceId, transferId, payload)
                }

                override fun onIceConnectionChange(state: RTCIceConnectionState?) {
                    if (state == RTCIceConnectionState.FAILED || state == RTCIceConnectionState.CLOSED) {
                        channelOpened.complete(false)
                    }
                }

                override fun onDataChannel(dc: RTCDataChannel?) {
                    if (dc != null && !closed.get()) {
                        attachDataChannel(dc)
                    }
                }
            },
        )
    }

    private fun attachDataChannel(dc: RTCDataChannel) {
        dataChannel = dc
        dc.registerObserver(object : RTCDataChannelObserver {
            override fun onBufferedAmountChange(previousAmount: Long) {
                if (dc.bufferedAmount <= highWaterMarkBytes / 2L) {
                    writableWakeup?.complete(Unit)
                }
            }

            override fun onStateChange() {
                when (dc.state) {
                    RTCDataChannelState.OPEN -> channelOpened.complete(true)
                    RTCDataChannelState.CLOSED, RTCDataChannelState.CLOSING -> {
                        channelOpened.complete(false)
                        writableWakeup?.complete(Unit)
                        incomingFrames.close()
                    }
                    else -> Unit
                }
            }

            override fun onMessage(buffer: RTCDataChannelBuffer?) {
                val data = buffer?.data ?: return
                val bytes = ByteArray(data.remaining())
                data.get(bytes)
                val decoded = DriveWireCodec.decode(bytes) ?: return
                incomingFrames.trySend(decoded)
            }
        })
        if (dc.state == RTCDataChannelState.OPEN) {
            channelOpened.complete(true)
        }
    }

    suspend fun startAsOffererAndAwaitOpen(timeoutMs: Long = 10_000L): Boolean {
        val pc = peerConnection ?: return false
        val init = RTCDataChannelInit().apply {
            ordered = true
        }
        val dc = pc.createDataChannel("altersend-drive", init) ?: return false
        attachDataChannel(dc)

        val sdp = createOfferAsync(pc) ?: return false
        if (!setLocalDescriptionAsync(pc, sdp)) return false
        val sent = sendSignaling(
            "rtc:sdp-offer",
            targetDeviceId,
            transferId,
            JSONObject().put("sdp", sdp.sdp).put("type", "offer"),
        )
        if (!sent) return false
        return withTimeoutOrNull(timeoutMs) { channelOpened.await() } == true
    }

    suspend fun handleRemoteOfferAndSendAnswer(sdpText: String): Boolean {
        val pc = peerConnection ?: return false
        val remote = RTCSessionDescription(RTCSdpType.OFFER, sdpText)
        if (!setRemoteDescriptionAsync(pc, remote)) return false
        drainPendingRemoteIce(pc)

        val answer = createAnswerAsync(pc) ?: return false
        if (!setLocalDescriptionAsync(pc, answer)) return false
        return sendSignaling(
            "rtc:sdp-answer",
            targetDeviceId,
            transferId,
            JSONObject().put("sdp", answer.sdp).put("type", "answer"),
        )
    }

    suspend fun handleRemoteAnswer(sdpText: String): Boolean {
        val pc = peerConnection ?: return false
        val remote = RTCSessionDescription(RTCSdpType.ANSWER, sdpText)
        val ok = setRemoteDescriptionAsync(pc, remote)
        if (ok) drainPendingRemoteIce(pc)
        return ok
    }

    suspend fun awaitChannelOpen(timeoutMs: Long = 12_000L): Boolean {
        return withTimeoutOrNull(timeoutMs) { channelOpened.await() } == true
    }

    fun addRemoteIceCandidate(candidateSdp: String, sdpMid: String, sdpMLineIndex: Int) {
        if (closed.get() || candidateSdp.isBlank()) return
        val candidate = RTCIceCandidate(sdpMid, sdpMLineIndex, candidateSdp)
        val pc = peerConnection ?: return
        if (remoteDescSet.get()) {
            runCatching { pc.addIceCandidate(candidate) }
        } else {
            pendingIceCandidates.add(candidate)
        }
    }

    private fun drainPendingRemoteIce(pc: RTCPeerConnection) {
        remoteDescSet.set(true)
        synchronized(pendingIceCandidates) {
            pendingIceCandidates.forEach { ice ->
                runCatching { pc.addIceCandidate(ice) }
            }
            pendingIceCandidates.clear()
        }
    }

    override fun bufferedAmountBytes(): Long = dataChannel?.bufferedAmount?.coerceAtLeast(0L) ?: 0L

    override suspend fun send(frame: DriveFrame): Boolean {
        val dc = dataChannel ?: return false
        if (closed.get() || dc.state != RTCDataChannelState.OPEN) return false
        val raw = DriveWireCodec.encode(frame)
        return runCatching {
            synchronized(sendLock) {
                if (closed.get() || dc.state != RTCDataChannelState.OPEN) return false
                dc.send(RTCDataChannelBuffer(ByteBuffer.wrap(raw), true))
            }
            true
        }.getOrDefault(false)
    }

    override suspend fun receive(timeoutMs: Long): DriveFrame? {
        return withTimeoutOrNull(timeoutMs) {
            incomingFrames.receiveCatching().getOrNull()
        }
    }

    override suspend fun awaitWritable(highWaterBytes: Long) {
        val dc = dataChannel ?: return
        val limit = highWaterBytes.coerceAtLeast(DriveConstants.WEBRTC_MAX_SLICE_BYTES.toLong())
        while (!closed.get() && dc.state == RTCDataChannelState.OPEN && dc.bufferedAmount > limit) {
            val waiter = CompletableDeferred<Unit>()
            writableWakeup = waiter
            if (dc.bufferedAmount <= limit) {
                if (writableWakeup === waiter) writableWakeup = null
                break
            }
            withTimeoutOrNull(150L) { waiter.await() }
            if (writableWakeup === waiter) writableWakeup = null
            if (dc.bufferedAmount > limit) delay(15L)
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        channelOpened.complete(false)
        writableWakeup?.complete(Unit)
        runCatching { incomingFrames.close() }
        runCatching { dataChannel?.unregisterObserver() }
        runCatching { dataChannel?.close() }
        runCatching { dataChannel?.dispose() }
        runCatching { peerConnection?.close() }
        dataChannel = null
        peerConnection = null
    }

    private suspend fun createOfferAsync(pc: RTCPeerConnection): RTCSessionDescription? {
        val deferred = CompletableDeferred<RTCSessionDescription?>()
        pc.createOffer(
            RTCOfferOptions(),
            object : CreateSessionDescriptionObserver {
                override fun onSuccess(description: RTCSessionDescription?) { deferred.complete(description) }
                override fun onFailure(error: String?) { deferred.complete(null) }
            },
        )
        return withTimeoutOrNull(5_000L) { deferred.await() }
    }

    private suspend fun createAnswerAsync(pc: RTCPeerConnection): RTCSessionDescription? {
        val deferred = CompletableDeferred<RTCSessionDescription?>()
        pc.createAnswer(
            RTCAnswerOptions(),
            object : CreateSessionDescriptionObserver {
                override fun onSuccess(description: RTCSessionDescription?) { deferred.complete(description) }
                override fun onFailure(error: String?) { deferred.complete(null) }
            },
        )
        return withTimeoutOrNull(5_000L) { deferred.await() }
    }

    private suspend fun setLocalDescriptionAsync(pc: RTCPeerConnection, desc: RTCSessionDescription): Boolean {
        val deferred = CompletableDeferred<Boolean>()
        pc.setLocalDescription(
            desc,
            object : SetSessionDescriptionObserver {
                override fun onSuccess() { deferred.complete(true) }
                override fun onFailure(error: String?) { deferred.complete(false) }
            },
        )
        return withTimeoutOrNull(5_000L) { deferred.await() } == true
    }

    private suspend fun setRemoteDescriptionAsync(pc: RTCPeerConnection, desc: RTCSessionDescription): Boolean {
        val deferred = CompletableDeferred<Boolean>()
        pc.setRemoteDescription(
            desc,
            object : SetSessionDescriptionObserver {
                override fun onSuccess() { deferred.complete(true) }
                override fun onFailure(error: String?) { deferred.complete(false) }
            },
        )
        return withTimeoutOrNull(5_000L) { deferred.await() } == true
    }

    companion object {
        @Volatile
        private var factoryReady = false

        @Volatile
        private var sharedFactory: PeerConnectionFactory? = null

        @Synchronized
        fun ensureFactoryInitialized() {
            if (factoryReady && sharedFactory != null) return
            runCatching {
                sharedFactory = PeerConnectionFactory()
                factoryReady = true
            }.onFailure { err ->
                System.err.println("[TrustDropWebRTC] Failed to initialize Linux PeerConnectionFactory: ${err.message}")
            }
        }

        private fun buildIceServersList(specs: List<IceServerSpec>): List<RTCIceServer> {
            val servers = mutableListOf<RTCIceServer>()
            specs.forEach { spec ->
                if (spec.urls.isNotEmpty()) {
                    servers.add(
                        RTCIceServer().apply {
                            urls = spec.urls
                            if (!spec.username.isNullOrBlank()) username = spec.username
                            if (!spec.credential.isNullOrBlank()) password = spec.credential
                        },
                    )
                }
            }
            if (servers.isEmpty()) {
                servers.add(
                    RTCIceServer().apply {
                        urls = listOf("stun:stun.l.google.com:19302", "stun:stun1.l.google.com:19302")
                    },
                )
            }
            return servers
        }
    }
}
