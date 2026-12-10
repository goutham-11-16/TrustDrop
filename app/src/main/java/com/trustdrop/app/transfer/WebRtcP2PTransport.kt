package com.trustdrop.app.transfer

import android.content.Context
import android.util.Log
import com.trustdrop.app.data.TransferPath
import com.trustdrop.app.network.IceServerSpec
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.webrtc.DataChannel
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpReceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import java.nio.ByteBuffer
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean

/**
 * WebRTC DataChannel transport enabling direct internet P2P UDP hole-punching
 * (and STUN/TURN fallback via /api/v1/ice-servers) without file bytes touching TrustDrop's servers.
 */
class WebRtcP2PTransport(
    private val appContext: Context,
    private val transferId: String,
    private val targetDeviceId: String,
    iceServerSpecs: List<IceServerSpec>,
    private val sendSignaling: (type: String, targetDeviceId: String, transferId: String, payload: JSONObject) -> Boolean,
) : DriveChannel {

    override val path: TransferPath = TransferPath.WEBRTC_P2P
    override val maxSliceBytes: Int = DriveConstants.WEBRTC_MAX_SLICE_BYTES
    override val highWaterMarkBytes: Long = DriveConstants.DEFAULT_HIGH_WATER_BYTES

    private val closed = AtomicBoolean(false)
    private val remoteDescSet = AtomicBoolean(false)
    private val pendingIceCandidates = Collections.synchronizedList(mutableListOf<IceCandidate>())

    private val incomingFrames = Channel<DriveFrame>(capacity = Channel.UNLIMITED)
    private val channelOpened = CompletableDeferred<Boolean>()
    @Volatile
    private var writableWakeup: CompletableDeferred<Unit>? = null

    @Volatile
    private var peerConnection: PeerConnection? = null
    @Volatile
    private var dataChannel: DataChannel? = null

    init {
        ensureFactoryInitialized(appContext)
        val factory = sharedFactory ?: throw IllegalStateException("WebRTC PeerConnectionFactory unavailable")
        val iceServers = buildIceServersList(iceServerSpecs)
        val rtcConfig = PeerConnection.RTCConfiguration(iceServers).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            iceTransportsType = PeerConnection.IceTransportsType.ALL
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
        }

        peerConnection = factory.createPeerConnection(
            rtcConfig,
            object : PeerConnection.Observer {
                override fun onIceCandidate(candidate: IceCandidate?) {
                    if (candidate == null || closed.get()) return
                    val payload = JSONObject()
                        .put("candidate", candidate.sdp)
                        .put("sdpMid", candidate.sdpMid ?: "")
                        .put("sdpMLineIndex", candidate.sdpMLineIndex)
                    sendSignaling("rtc:ice-candidate", targetDeviceId, transferId, payload)
                }

                override fun onIceConnectionChange(newState: PeerConnection.IceConnectionState?) {
                    if (newState == PeerConnection.IceConnectionState.FAILED ||
                        newState == PeerConnection.IceConnectionState.CLOSED
                    ) {
                        channelOpened.complete(false)
                    }
                }

                override fun onDataChannel(dc: DataChannel?) {
                    if (dc != null && !closed.get()) {
                        attachDataChannel(dc)
                    }
                }

                override fun onSignalingChange(p0: PeerConnection.SignalingState?) = Unit
                override fun onIceConnectionReceivingChange(p0: Boolean) = Unit
                override fun onIceGatheringChange(p0: PeerConnection.IceGatheringState?) = Unit
                override fun onIceCandidatesRemoved(p0: Array<out IceCandidate>?) = Unit
                override fun onAddStream(p0: MediaStream?) = Unit
                override fun onRemoveStream(p0: MediaStream?) = Unit
                override fun onRenegotiationNeeded() = Unit
                override fun onAddTrack(p0: RtpReceiver?, p1: Array<out MediaStream>?) = Unit
            },
        )
    }

    private fun attachDataChannel(dc: DataChannel) {
        dataChannel = dc
        dc.registerObserver(object : DataChannel.Observer {
            override fun onBufferedAmountChange(previousAmount: Long) {
                if (dc.bufferedAmount() < highWaterMarkBytes / 2L) {
                    writableWakeup?.complete(Unit)
                }
            }

            override fun onStateChange() {
                when (dc.state()) {
                    DataChannel.State.OPEN -> channelOpened.complete(true)
                    DataChannel.State.CLOSED, DataChannel.State.CLOSING -> {
                        channelOpened.complete(false)
                        writableWakeup?.complete(Unit)
                        incomingFrames.close()
                    }
                    else -> Unit
                }
            }

            override fun onMessage(buffer: DataChannel.Buffer?) {
                val data = buffer?.data ?: return
                val bytes = ByteArray(data.remaining())
                data.get(bytes)
                val decoded = DriveWireCodec.decode(bytes) ?: return
                incomingFrames.trySend(decoded)
            }
        })
        if (dc.state() == DataChannel.State.OPEN) {
            channelOpened.complete(true)
        }
    }

    suspend fun startAsOffererAndAwaitOpen(timeoutMs: Long = 10_000L): Boolean {
        val pc = peerConnection ?: return false
        val init = DataChannel.Init().apply {
            ordered = true
        }
        val dc = pc.createDataChannel("altersend-drive", init) ?: return false
        attachDataChannel(dc)

        val sdp = createSdpAsync(isOffer = true, pc = pc) ?: return false
        if (!setLocalDescriptionAsync(pc, sdp)) return false
        val sent = sendSignaling(
            "rtc:sdp-offer",
            targetDeviceId,
            transferId,
            JSONObject().put("sdp", sdp.description).put("type", "offer"),
        )
        if (!sent) return false
        return withTimeoutOrNull(timeoutMs) { channelOpened.await() } == true
    }

    suspend fun handleRemoteOfferAndSendAnswer(sdpText: String): Boolean {
        val pc = peerConnection ?: return false
        val remote = SessionDescription(SessionDescription.Type.OFFER, sdpText)
        if (!setRemoteDescriptionAsync(pc, remote)) return false
        drainPendingRemoteIce(pc)

        val answer = createSdpAsync(isOffer = false, pc = pc) ?: return false
        if (!setLocalDescriptionAsync(pc, answer)) return false
        return sendSignaling(
            "rtc:sdp-answer",
            targetDeviceId,
            transferId,
            JSONObject().put("sdp", answer.description).put("type", "answer"),
        )
    }

    suspend fun handleRemoteAnswer(sdpText: String): Boolean {
        val pc = peerConnection ?: return false
        val remote = SessionDescription(SessionDescription.Type.ANSWER, sdpText)
        val ok = setRemoteDescriptionAsync(pc, remote)
        if (ok) drainPendingRemoteIce(pc)
        return ok
    }

    suspend fun awaitChannelOpen(timeoutMs: Long = 12_000L): Boolean {
        return withTimeoutOrNull(timeoutMs) { channelOpened.await() } == true
    }

    fun addRemoteIceCandidate(candidateSdp: String, sdpMid: String, sdpMLineIndex: Int) {
        if (closed.get() || candidateSdp.isBlank()) return
        val candidate = IceCandidate(sdpMid, sdpMLineIndex, candidateSdp)
        val pc = peerConnection ?: return
        if (remoteDescSet.get()) {
            runCatching { pc.addIceCandidate(candidate) }
        } else {
            pendingIceCandidates.add(candidate)
        }
    }

    private fun drainPendingRemoteIce(pc: PeerConnection) {
        remoteDescSet.set(true)
        synchronized(pendingIceCandidates) {
            pendingIceCandidates.forEach { ice ->
                runCatching { pc.addIceCandidate(ice) }
            }
            pendingIceCandidates.clear()
        }
    }

    override suspend fun send(frame: DriveFrame): Boolean {
        val dc = dataChannel ?: return false
        if (closed.get() || dc.state() != DataChannel.State.OPEN) return false
        val raw = DriveWireCodec.encode(frame)
        return runCatching {
            dc.send(DataChannel.Buffer(ByteBuffer.wrap(raw), true))
        }.getOrDefault(false)
    }

    override suspend fun receive(timeoutMs: Long): DriveFrame? {
        return withTimeoutOrNull(timeoutMs) {
            incomingFrames.receiveCatching().getOrNull()
        }
    }

    override suspend fun awaitWritable(highWaterBytes: Long) {
        val dc = dataChannel ?: return
        while (!closed.get() && dc.state() == DataChannel.State.OPEN && dc.bufferedAmount() > highWaterBytes) {
            val waiter = CompletableDeferred<Unit>()
            writableWakeup = waiter
            if (dc.bufferedAmount() <= highWaterBytes) break
            withTimeoutOrNull(150L) { waiter.await() }
            if (writableWakeup === waiter) writableWakeup = null
            if (dc.bufferedAmount() > highWaterBytes) delay(15L)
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
        runCatching { peerConnection?.dispose() }
        dataChannel = null
        peerConnection = null
    }

    private suspend fun createSdpAsync(isOffer: Boolean, pc: PeerConnection): SessionDescription? {
        val deferred = CompletableDeferred<SessionDescription?>()
        val constraints = MediaConstraints()
        val observer = object : SdpObserver {
            override fun onCreateSuccess(desc: SessionDescription?) { deferred.complete(desc) }
            override fun onCreateFailure(err: String?) {
                Log.w("TrustDropWebRTC", "SDP create failed: $err")
                deferred.complete(null)
            }
            override fun onSetSuccess() = Unit
            override fun onSetFailure(err: String?) = Unit
        }
        if (isOffer) pc.createOffer(observer, constraints) else pc.createAnswer(observer, constraints)
        return withTimeoutOrNull(5_000L) { deferred.await() }
    }

    private suspend fun setLocalDescriptionAsync(pc: PeerConnection, desc: SessionDescription): Boolean {
        val deferred = CompletableDeferred<Boolean>()
        pc.setLocalDescription(
            object : SdpObserver {
                override fun onSetSuccess() { deferred.complete(true) }
                override fun onSetFailure(err: String?) {
                    Log.w("TrustDropWebRTC", "setLocalDescription failed: $err")
                    deferred.complete(false)
                }
                override fun onCreateSuccess(p0: SessionDescription?) = Unit
                override fun onCreateFailure(p0: String?) = Unit
            },
            desc,
        )
        return withTimeoutOrNull(5_000L) { deferred.await() } == true
    }

    private suspend fun setRemoteDescriptionAsync(pc: PeerConnection, desc: SessionDescription): Boolean {
        val deferred = CompletableDeferred<Boolean>()
        pc.setRemoteDescription(
            object : SdpObserver {
                override fun onSetSuccess() { deferred.complete(true) }
                override fun onSetFailure(err: String?) {
                    Log.w("TrustDropWebRTC", "setRemoteDescription failed: $err")
                    deferred.complete(false)
                }
                override fun onCreateSuccess(p0: SessionDescription?) = Unit
                override fun onCreateFailure(p0: String?) = Unit
            },
            desc,
        )
        return withTimeoutOrNull(5_000L) { deferred.await() } == true
    }

    companion object {
        @Volatile
        private var factoryReady = false

        @Volatile
        private var sharedFactory: PeerConnectionFactory? = null

        @Synchronized
        fun ensureFactoryInitialized(context: Context) {
            if (factoryReady && sharedFactory != null) return
            runCatching {
                PeerConnectionFactory.initialize(
                    PeerConnectionFactory.InitializationOptions.builder(context.applicationContext)
                        .createInitializationOptions(),
                )
                sharedFactory = PeerConnectionFactory.builder()
                    .createPeerConnectionFactory()
                factoryReady = true
            }.onFailure { err ->
                Log.w("TrustDropWebRTC", "Failed to initialize WebRTC factory", err)
            }
        }

        private fun buildIceServersList(specs: List<IceServerSpec>): List<PeerConnection.IceServer> {
            val servers = mutableListOf<PeerConnection.IceServer>()
            specs.forEach { spec ->
                spec.urls.forEach { url ->
                    val b = PeerConnection.IceServer.builder(url)
                    if (!spec.username.isNullOrBlank()) b.setUsername(spec.username)
                    if (!spec.credential.isNullOrBlank()) b.setPassword(spec.credential)
                    servers.add(b.createIceServer())
                }
            }
            if (servers.isEmpty()) {
                servers.add(PeerConnection.IceServer.builder("stun:stun.l.google.com:19302").createIceServer())
                servers.add(PeerConnection.IceServer.builder("stun:stun1.l.google.com:19302").createIceServer())
            }
            return servers
        }
    }
}
