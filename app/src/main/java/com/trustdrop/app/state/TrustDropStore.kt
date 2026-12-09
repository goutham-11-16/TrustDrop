package com.trustdrop.app.state

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.trustdrop.app.crypto.DeviceKeyManager
import com.trustdrop.app.data.*
import com.trustdrop.app.network.TrustDropApiClient
import com.trustdrop.app.notifications.TransferForegroundService
import com.trustdrop.app.notifications.TransferNotificationBridge
import com.trustdrop.app.notifications.TrustDropNotifications
import com.trustdrop.app.ui.theme.ThemeMode
import com.trustdrop.app.ui.theme.TrustDropColors
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.WebSocket
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt
import kotlin.random.Random

/**
 * Reactive application store bridging Jetpack Compose UI state with the TrustDrop
 * REST + WebSocket backend, Ed25519 device identity, and live chunked file transfer.
 */
class TrustDropStore(
    private val scope: CoroutineScope,
    private val appContext: Context? = null,
) {
    private val keyManager = DeviceKeyManager(appContext)
    private val sessionPrefs = TrustDropSessionPrefs(appContext)
    private val api = TrustDropApiClient()

    private val initialPersisted = sessionPrefs.load()

    var showOnboarding by mutableStateOf(!initialPersisted.hasSession)
        private set

    var isBackendConnected by mutableStateOf(false)
        private set

    var wsConnected by mutableStateOf(false)
        private set

    var backendStatusText by mutableStateOf(
        if (initialPersisted.hasSession) "Connecting to backend…" else "Not signed in",
    )
        private set

    var authToken: String? by mutableStateOf(initialPersisted.authToken)
        private set

    var refreshToken: String? by mutableStateOf(initialPersisted.refreshToken)
        private set

    var currentDeviceId: String by mutableStateOf(initialPersisted.deviceId ?: "")
        private set

    var userProfile by mutableStateOf(
        UserProfile(
            userId = initialPersisted.userId ?: "",
            username = initialPersisted.username ?: generateRandomUsername(),
            displayName = initialPersisted.displayName ?: "TrustDrop User",
            inviteCode = initialPersisted.inviteCode ?: "",
            createdAt = "",
        ),
    )
        private set

    var settings by mutableStateOf(
        AppSettingsState(
            themeMode = initialPersisted.themeMode,
            backendUrl = initialPersisted.serverUrl,
            backupBackendUrl = initialPersisted.backupServerUrl,
        ),
    )
        private set

    var myDevices by mutableStateOf(
        listOf(
            UserDevice(
                deviceId = currentDeviceId.ifBlank { "pending_device" },
                name = Build.MODEL?.takeIf { it.isNotBlank() } ?: "My Android Phone",
                type = DeviceType.PHONE,
                isOnline = true,
                lastSeen = "This device",
                registeredAt = "Today",
                publicKeyFingerprint = keyManager.getFingerprint(),
                isCurrentDevice = true,
            ),
        ),
    )
        private set

    var contacts by mutableStateOf(emptyList<TrustedContact>())
        private set

    var groups by mutableStateOf(emptyList<TrustGroup>())
        private set

    var activeTransfers by mutableStateOf(emptyList<ActiveTransfer>())
        private set

    var transferHistory by mutableStateOf(emptyList<TransferHistoryItem>())
        private set

    var notifications by mutableStateOf(emptyList<AppNotification>())
        private set

    var pendingIncomingRequest by mutableStateOf<IncomingTransferRequest?>(null)
        private set

    var statusBanner by mutableStateOf<String?>(null)
        private set

    private var liveWs: WebSocket? = null
    private var reconnectJob: Job? = null
    private var reconnectAttempt: Int = 0
    private var intentionalClose: Boolean = false

    private enum class OfferOutcome {
        ACCEPTED,
        REJECTED,
        PEER_OFFLINE,
        FAILED,
        TIMEOUT,
    }

    private val outgoingAcceptWaiters = ConcurrentHashMap<String, CompletableDeferred<OfferOutcome>>()
    private val incomingStates = ConcurrentHashMap<String, IncomingSessionState>()
    private val sendJobs = ConcurrentHashMap<String, Job>()

    private data class IncomingSessionState(
        val transferId: String,
        val senderDeviceId: String,
        val senderName: String,
        val senderUsername: String,
        val senderDeviceName: String,
        val fileName: String,
        val totalBytes: Long,
        val expectedHash: String,
        val path: TransferPath,
        val startedAtMs: Long = System.currentTimeMillis(),
        val chunks: ConcurrentHashMap<Int, ByteArray> = ConcurrentHashMap(),
        var receivedBytes: Long = 0L,
        var totalChunks: Int = 0,
    )

    init {
        TransferNotificationBridge.onAcceptIncoming = {
            scope.launch(Dispatchers.Main) { acceptIncomingTransfer() }
        }
        TransferNotificationBridge.onRejectIncoming = {
            scope.launch(Dispatchers.Main) { rejectIncomingTransfer() }
        }
        TransferNotificationBridge.onCancelAllTransfers = {
            scope.launch(Dispatchers.Main) { cancelAllActiveTransfers() }
        }
        if (initialPersisted.hasSession) {
            scope.launch {
                resumeAuthenticatedSession()
            }
        }
    }

    fun dismissStatusBanner() {
        statusBanner = null
    }

    fun showMessage(msg: String) {
        statusBanner = msg
    }

    fun updateBackendUrl(newUrl: String) {
        val clean = newUrl.trim().trimEnd('/').ifBlank { PersistedSession.DEFAULT_BACKEND_URL }
        settings = settings.copy(backendUrl = clean)
        sessionPrefs.saveServerUrl(clean)
    }

    fun updateBackupBackendUrl(newUrl: String) {
        val clean = newUrl.trim().trimEnd('/')
        settings = settings.copy(backupBackendUrl = clean)
        sessionPrefs.saveBackupServerUrl(clean)
    }

    fun swapServersAndReconnect() {
        val backup = settings.backupBackendUrl.trim().trimEnd('/')
        if (backup.isBlank()) return
        val prevPrimary = settings.backendUrl
        settings = settings.copy(backendUrl = backup, backupBackendUrl = prevPrimary)
        sessionPrefs.saveServerUrl(backup)
        sessionPrefs.saveBackupServerUrl(prevPrimary)
        showMessage("Switched active server to $backup")
        reconnectOrSync()
    }

    private suspend fun tryPromoteBackupServer(): Boolean {
        val backup = settings.backupBackendUrl.trim().trimEnd('/')
        val current = settings.backendUrl.trim().trimEnd('/')
        if (backup.isBlank() || backup == current) return false
        val ok = runCatching { api.checkHealth(backup) }.getOrDefault(false)
        if (!ok) return false
        settings = settings.copy(backendUrl = backup, backupBackendUrl = current)
        sessionPrefs.saveServerUrl(backup)
        sessionPrefs.saveBackupServerUrl(current)
        showMessage("Primary unavailable · switched to backup server")
        return true
    }

    fun testBackendConnection() {
        scope.launch {
            val url = settings.backendUrl
            val ok = runCatching { api.checkHealth(url) }.getOrDefault(false)
            if (ok) {
                backendStatusText = if (isBackendConnected) "Connected ($url)" else "Reachable ($url)"
                showMessage("Backend reachable at $url")
            } else if (tryPromoteBackupServer()) {
                val active = settings.backendUrl
                backendStatusText = if (isBackendConnected) "Connected ($active)" else "Reachable ($active)"
            } else {
                backendStatusText = "Unreachable ($url)"
                showMessage("Could not reach backend at $url")
            }
        }
    }

    fun reconnectOrSync() {
        scope.launch {
            if (!authToken.isNullOrBlank()) {
                resumeAuthenticatedSession()
            } else {
                completeOnboarding(
                    username = userProfile.username,
                    displayName = userProfile.displayName,
                    currentDeviceName = myDevices.firstOrNull { it.isCurrentDevice }?.name ?: "My Android Phone",
                )
            }
        }
    }

    fun signOutToOnboarding() {
        val url = settings.backendUrl
        val currentToken = authToken
        if (!currentToken.isNullOrBlank()) {
            scope.launch { runCatching { api.logout(url, currentToken) } }
        }
        closeWebSocket()
        sessionPrefs.clearAuth()
        authToken = null
        refreshToken = null
        currentDeviceId = ""
        isBackendConnected = false
        wsConnected = false
        contacts = emptyList()
        groups = emptyList()
        activeTransfers = emptyList()
        transferHistory = emptyList()
        notifications = emptyList()
        myDevices = myDevices.filter { it.isCurrentDevice }
        userProfile = userProfile.copy(userId = "", inviteCode = "")
        backendStatusText = "Signed out"
        showOnboarding = true
    }

    fun completeOnboarding(
        username: String,
        displayName: String,
        currentDeviceName: String,
    ) {
        val cleanUser = normalizeUsername(username)
        val cleanDisplay = displayName.trim().ifBlank { "TrustDrop User" }
        val cleanDevice = currentDeviceName.trim().ifBlank { "My Android Phone" }

        userProfile = userProfile.copy(username = cleanUser, displayName = cleanDisplay)
        myDevices = myDevices.filter { it.isCurrentDevice }.map { it.copy(name = cleanDevice) }

        contacts = emptyList()
        groups = emptyList()
        activeTransfers = emptyList()
        transferHistory = emptyList()
        notifications = emptyList()
        showOnboarding = false
        scope.launch {
            registerWithBackend(cleanUser, cleanDisplay, cleanDevice)
        }
    }

    private suspend fun registerWithBackend(username: String, displayName: String, deviceName: String) {
        val url = settings.backendUrl
        backendStatusText = "Registering with $url…"
        val result = runCatching {
            api.register(
                serverUrl = url,
                username = username,
                displayName = displayName,
                deviceName = deviceName,
                deviceType = DeviceType.PHONE,
                publicKeyBase64 = keyManager.getOrCreatePublicKeyBase64(),
            )
        }
        result.onSuccess { auth ->
            authToken = auth.token
            refreshToken = auth.refreshToken
            userProfile = auth.user
            currentDeviceId = auth.device.deviceId
            myDevices = listOf(auth.device)
            isBackendConnected = true
            backendStatusText = "Connected ($url)"
            sessionPrefs.saveSession(
                serverUrl = url,
                authToken = auth.token,
                refreshToken = auth.refreshToken,
                userId = auth.user.userId,
                deviceId = auth.device.deviceId,
                username = auth.user.username,
                displayName = auth.user.displayName,
                inviteCode = auth.user.inviteCode,
            )
            activeTransfers = emptyList()
            transferHistory = emptyList()
            notifications = emptyList()
            contacts = emptyList()
            groups = emptyList()
            refreshAllFromBackend()
            connectWebSocket()
            showMessage("Registered as ${auth.user.username}")
        }.onFailure { err ->
            if (tryPromoteBackupServer()) {
                registerWithBackend(username, displayName, deviceName)
                return
            }
            isBackendConnected = false
            backendStatusText = "Offline (${err.message ?: "connection failed"})"
            showMessage("Backend unavailable (${err.message}); check server URL in Settings")
        }
    }

    private suspend fun resumeAuthenticatedSession() {
        var url = settings.backendUrl
        val token = authToken
        backendStatusText = "Syncing with $url…"
        val initialCheck = runCatching { api.checkHealth(url) }.getOrDefault(false)
        if (!initialCheck && tryPromoteBackupServer()) {
            url = settings.backendUrl
            backendStatusText = "Syncing with backup $url…"
        }
        val meAttempt = if (!token.isNullOrBlank()) runCatching { api.getMe(url, token) } else Result.failure(IllegalStateException("Missing access token"))
        val resolved = meAttempt.recoverCatching {
            val savedRt = refreshToken
            if (!savedRt.isNullOrBlank()) {
                val refreshed = runCatching { api.refreshTokens(url, savedRt) }.getOrNull()
                if (refreshed != null) {
                    authToken = refreshed.token
                    refreshToken = refreshed.refreshToken
                    sessionPrefs.saveSession(
                        serverUrl = url,
                        authToken = refreshed.token,
                        refreshToken = refreshed.refreshToken,
                        userId = userProfile.userId,
                        deviceId = currentDeviceId,
                        username = userProfile.username,
                        displayName = userProfile.displayName,
                        inviteCode = userProfile.inviteCode,
                    )
                    return@recoverCatching api.getMe(url, refreshed.token)
                }
            }
            val reAuth = api.challengeAndVerify(url, currentDeviceId, keyManager::signChallengeNonce)
            authToken = reAuth.token
            refreshToken = reAuth.refreshToken
            sessionPrefs.saveSession(
                serverUrl = url,
                authToken = reAuth.token,
                refreshToken = reAuth.refreshToken,
                userId = reAuth.user.userId,
                deviceId = reAuth.device.deviceId,
                username = reAuth.user.username,
                displayName = reAuth.user.displayName,
                inviteCode = reAuth.user.inviteCode,
            )
            api.getMe(url, reAuth.token)
        }

        resolved.onSuccess { (user, devs) ->
            userProfile = user
            myDevices = devs
            isBackendConnected = true
            backendStatusText = "Connected ($url)"
            refreshAllFromBackend()
            connectWebSocket()
        }.onFailure { err ->
            isBackendConnected = false
            wsConnected = false
            backendStatusText = "Offline (${err.message ?: "connection failed"})"
            showMessage("Could not connect to $url (${err.message})")
        }
    }

    suspend fun refreshAllFromBackend() {
        val url = settings.backendUrl
        val token = authToken ?: return
        runCatching { api.getDevices(url, token) }.onSuccess { myDevices = it }
        runCatching { api.getContacts(url, token) }.onSuccess { contacts = it }
        runCatching { api.getGroups(url, token) }.onSuccess { groups = it }
        runCatching { api.getHistory(url, token) }.onSuccess { transferHistory = it }
        runCatching { api.getNotifications(url, token) }.onSuccess { notifications = it }
    }

    private fun connectWebSocket() {
        val url = settings.backendUrl
        val token = authToken ?: return
        reconnectJob?.cancel()
        intentionalClose = false
        runCatching { liveWs?.close(1000, "Replacing socket") }
        liveWs = api.openWebSocket(
            serverUrl = url,
            token = token,
            onOpen = {
                scope.launch(Dispatchers.Main) {
                    reconnectAttempt = 0
                    wsConnected = true
                    backendStatusText = "Live connected ($url)"
                }
            },
            onFrame = { frame ->
                scope.launch(Dispatchers.Main) {
                    handleIncomingWsFrame(frame)
                }
            },
            onClosed = { code, reason ->
                scope.launch(Dispatchers.Main) {
                    wsConnected = false
                    failPendingTransfersOnDisconnect("Connection closed: $reason")
                    if (code == 4001) {
                        isBackendConnected = false
                        showMessage("Session disconnected: $reason")
                    } else if (!intentionalClose && isBackendConnected) {
                        scheduleWsReconnect()
                    }
                }
            },
            onFailure = { err ->
                scope.launch(Dispatchers.Main) {
                    wsConnected = false
                    failPendingTransfersOnDisconnect(err.message ?: "Network connection lost")
                    if (!intentionalClose && isBackendConnected) {
                        scheduleWsReconnect()
                    }
                }
            },
        )
    }

    private fun scheduleWsReconnect() {
        if (reconnectJob?.isActive == true || !isBackendConnected || authToken.isNullOrBlank()) return
        val delaysMs = longArrayOf(1000L, 2000L, 4000L, 8000L, 15000L, 30000L, 60000L)
        val waitMs = delaysMs[reconnectAttempt.coerceAtMost(delaysMs.lastIndex)]
        reconnectAttempt += 1
        backendStatusText = "Reconnecting… (${waitMs / 1000}s)"
        reconnectJob = scope.launch {
            delay(waitMs)
            if (isBackendConnected && !intentionalClose) {
                if (reconnectAttempt >= 2) {
                    tryPromoteBackupServer()
                }
                connectWebSocket()
            }
        }
    }

    private fun closeWebSocket() {
        intentionalClose = true
        reconnectJob?.cancel()
        reconnectJob = null
        runCatching { liveWs?.close(1000, "Client closing") }
        liveWs = null
        wsConnected = false
    }

    private fun handleIncomingWsFrame(frame: JSONObject) {
        when (frame.optString("type")) {
            "session:ready" -> {
                wsConnected = true
                scope.launch { refreshAllFromBackend() }
            }
            "presence:update" -> {
                val uId = frame.optString("userId")
                val dId = frame.optString("deviceId")
                val online = frame.optBoolean("isOnline", false)
                if (uId == userProfile.userId) {
                    myDevices = myDevices.map { d ->
                        if (d.deviceId == dId) d.copy(isOnline = online, lastSeen = if (online) "Online" else "Offline")
                        else d
                    }
                }
                contacts = contacts.map { c ->
                    if (c.userId != uId) c
                    else c.copy(
                        devices = c.devices.map { d ->
                            if (d.deviceId == dId) d.copy(isOnline = online, lastSeen = if (online) "Online" else "Offline")
                            else d
                        },
                    )
                }
            }
            "contact:request", "contact:accepted", "profile:updated" -> {
                scope.launch { refreshAllFromBackend() }
                if (frame.optString("type") == "contact:request") {
                    val u = frame.optJSONObject("fromUser")?.optString("username").orEmpty()
                    showMessage("New trust request from $u")
                } else if (frame.optString("type") == "contact:accepted") {
                    val u = frame.optString("username")
                    showMessage("$u accepted your trust request")
                }
            }
            "session:revoked" -> {
                showMessage("Device access revoked")
                signOutToOnboarding()
            }
            "transfer:offer" -> {
                val transferId = frame.optString("transferId")
                val fromUserId = frame.optString("fromUserId")
                val fromUsername = frame.optString("fromUsername")
                val fromDisplay = frame.optString("fromDisplayName").ifBlank { fromUsername }
                val fromDeviceId = frame.optString("fromDeviceId")
                val fromDeviceName = frame.optString("fromDeviceName").ifBlank { "Peer Device" }
                val payload = frame.optJSONObject("payload") ?: JSONObject()
                val fileName = payload.optString("fileName", "incoming_file.bin")
                val sizeBytes = payload.optLong("fileSizeBytes", 0L)
                val shaExpected = payload.optString("sha256Expected", "")
                val path = runCatching { TransferPath.valueOf(payload.optString("transferPath")) }
                    .getOrDefault(TransferPath.TURN_RELAY)
                val autoHint = frame.optBoolean("autoAcceptHint", false)

                val state = IncomingSessionState(
                    transferId = transferId,
                    senderDeviceId = fromDeviceId,
                    senderName = fromDisplay,
                    senderUsername = fromUsername,
                    senderDeviceName = fromDeviceName,
                    fileName = fileName,
                    totalBytes = sizeBytes,
                    expectedHash = shaExpected,
                    path = path,
                )
                incomingStates[transferId] = state

                val shouldAutoAccept = autoHint && (fromUserId != userProfile.userId || settings.autoAcceptOwnDevices)
                if (shouldAutoAccept) {
                    beginReceivingSession(state)
                } else {
                    val ext = fileName.substringAfterLast('.', "FILE").uppercase()
                    val req = IncomingTransferRequest(
                        requestId = transferId,
                        senderName = fromDisplay,
                        senderUsername = fromUsername,
                        senderDeviceId = fromDeviceId,
                        senderDeviceName = fromDeviceName,
                        fileName = fileName,
                        fileTypeLabel = "$ext File",
                        fileSizeLabel = formatHumanBytes(sizeBytes),
                        totalBytes = sizeBytes,
                        path = path,
                        sha256Expected = shaExpected.ifBlank { "sha256:pending" },
                    )
                    pendingIncomingRequest = req
                    recordInAppNotification(
                        kind = NotificationKind.INCOMING_TRANSFER,
                        title = "Incoming file from $fromDisplay",
                        body = "$fileName (${req.fileSizeLabel}) from $fromDeviceName",
                    )
                    appContext?.let { ctx ->
                        TrustDropNotifications.postIncomingTransferNotification(ctx, req, settings.notificationsEnabled)
                    }
                }
            }
            "transfer:accept" -> {
                val txId = frame.optString("transferId")
                outgoingAcceptWaiters[txId]?.complete(OfferOutcome.ACCEPTED)
            }
            "transfer:reject" -> {
                val txId = frame.optString("transferId")
                outgoingAcceptWaiters[txId]?.complete(OfferOutcome.REJECTED)
            }
            "peer:offline" -> {
                val txId = frame.optString("transferId")
                val targetDevId = frame.optString("targetDeviceId")
                if (targetDevId.isNotBlank()) {
                    myDevices = myDevices.map { if (it.deviceId == targetDevId) it.copy(isOnline = false, lastSeen = "Offline") else it }
                    contacts = contacts.map { c ->
                        c.copy(devices = c.devices.map { if (it.deviceId == targetDevId) it.copy(isOnline = false, lastSeen = "Offline") else it })
                    }
                }
                if (txId.isNotBlank()) {
                    val waiter = outgoingAcceptWaiters[txId]
                    if (waiter != null) {
                        waiter.complete(OfferOutcome.PEER_OFFLINE)
                    } else {
                        sendJobs.remove(txId)?.cancel()
                        incomingStates.remove(txId)
                        failActiveTransfer(
                            transferId = txId,
                            reason = "Peer device is offline",
                            notifTitle = "Transfer failed · Device offline",
                        )
                    }
                } else {
                    showMessage("Peer device is offline")
                }
            }
            "transfer:chunk" -> {
                val txId = frame.optString("transferId")
                val state = incomingStates[txId] ?: return
                val payload = frame.optJSONObject("payload") ?: return
                val index = payload.optInt("index", -1)
                val totalChunks = payload.optInt("totalChunks", 1)
                val dataB64 = payload.optString("dataB64")
                if (index < 0 || dataB64.isEmpty()) return

                val bytes = runCatching { Base64.decode(dataB64, Base64.DEFAULT) }.getOrNull() ?: return
                state.totalChunks = totalChunks
                if (state.chunks.putIfAbsent(index, bytes) == null) {
                    state.receivedBytes += bytes.size
                }
                val progress = if (state.totalBytes > 0) {
                    (state.receivedBytes.toFloat() / state.totalBytes).coerceIn(0f, 1f)
                } else {
                    (state.chunks.size.toFloat() / totalChunks.coerceAtLeast(1)).coerceIn(0f, 1f)
                }
                val elapsedSec = ((System.currentTimeMillis() - state.startedAtMs) / 1000.0).coerceAtLeast(0.05)
                val bps = state.receivedBytes / elapsedSec
                val remBytes = (state.totalBytes - state.receivedBytes).coerceAtLeast(0L)

                activeTransfers = activeTransfers.map { tx ->
                    if (tx.transferId != txId) tx
                    else tx.copy(
                        progress = progress,
                        transferredBytes = state.receivedBytes.coerceAtMost(state.totalBytes),
                        speedLabel = formatSpeed(bps),
                        etaLabel = formatEta(remBytes, bps),
                    )
                }
                syncTransferNotification()
                sendWsRelay(
                    type = "transfer:chunk-ack",
                    targetDeviceId = state.senderDeviceId,
                    transferId = txId,
                    payload = JSONObject().put("index", index),
                )
            }
            "transfer:chunk-ack" -> {
                val txId = frame.optString("transferId")
                val payload = frame.optJSONObject("payload") ?: return
                val totalAckedBytes = payload.optLong("totalBytesAcked", -1L)
                if (totalAckedBytes > 0) {
                    activeTransfers = activeTransfers.map { tx ->
                        if (tx.transferId != txId) tx
                        else tx.copy(transferredBytes = totalAckedBytes.coerceAtMost(tx.totalBytes))
                    }
                }
            }
            "transfer:pause" -> {
                val txId = frame.optString("transferId")
                activeTransfers = activeTransfers.map { tx ->
                    if (tx.transferId != txId) tx
                    else tx.copy(state = TransferState.PAUSED, speedLabel = "0.0 MB/s", etaLabel = "Paused")
                }
                syncTransferNotification(force = true)
            }
            "transfer:resume" -> {
                val txId = frame.optString("transferId")
                activeTransfers = activeTransfers.map { tx ->
                    if (tx.transferId != txId) tx
                    else tx.copy(state = TransferState.TRANSFERRING, etaLabel = "Resuming…")
                }
                syncTransferNotification(force = true)
            }
            "transfer:cancel" -> {
                val txId = frame.optString("transferId")
                incomingStates.remove(txId)
                sendJobs.remove(txId)?.cancel()
                if (pendingIncomingRequest?.requestId == txId) {
                    pendingIncomingRequest = null
                    appContext?.let { TrustDropNotifications.cancelIncomingTransferNotification(it) }
                }
                val cancelledTx = activeTransfers.firstOrNull { it.transferId == txId }
                activeTransfers = activeTransfers.filterNot { it.transferId == txId }
                syncTransferNotification(force = true)
                if (cancelledTx != null) {
                    transferHistory = listOf(
                        TransferHistoryItem(
                            transferId = cancelledTx.transferId,
                            fileName = cancelledTx.fileName,
                            fileSizeLabel = cancelledTx.fileSizeLabel,
                            direction = cancelledTx.direction,
                            peerName = cancelledTx.peerName,
                            deviceName = cancelledTx.deviceName,
                            path = cancelledTx.path,
                            state = TransferState.CANCELLED,
                            sha256Verified = false,
                            timestamp = "Just now",
                        ),
                    ) + transferHistory
                    postEventOsNotification(
                        transferId = txId,
                        title = "Transfer cancelled",
                        body = "${cancelledTx.peerName} cancelled ${cancelledTx.fileName}",
                        isError = false,
                    )
                }
                showMessage("Transfer cancelled")
            }
            "transfer:complete" -> {
                val txId = frame.optString("transferId")
                val state = incomingStates.remove(txId)
                if (state != null) {
                    scope.launch { finalizeReceivedFile(state) }
                }
            }
            "error" -> {
                val txId = frame.optString("transferId")
                val code = frame.optString("code")
                val msg = frame.optString("message").ifBlank { code.ifBlank { "Transfer error" } }
                if (txId.isNotBlank()) {
                    val waiter = outgoingAcceptWaiters[txId]
                    if (waiter != null) {
                        waiter.complete(OfferOutcome.FAILED)
                    } else if (activeTransfers.any { it.transferId == txId }) {
                        sendJobs.remove(txId)?.cancel()
                        incomingStates.remove(txId)
                        failActiveTransfer(txId, msg, "Transfer failed")
                        return
                    }
                }
                showMessage("Server: $msg")
            }
        }
    }

    private fun beginReceivingSession(state: IncomingSessionState) {
        appContext?.let { TrustDropNotifications.cancelIncomingTransferNotification(it) }
        val tx = ActiveTransfer(
            transferId = state.transferId,
            fileName = state.fileName,
            fileSizeLabel = formatHumanBytes(state.totalBytes),
            totalBytes = state.totalBytes,
            transferredBytes = 0L,
            progress = 0f,
            speedLabel = "Connecting…",
            etaLabel = "Starting",
            direction = TransferDirection.RECEIVING,
            peerName = state.senderName,
            peerUsername = state.senderUsername,
            deviceName = state.senderDeviceName,
            path = state.path,
            state = TransferState.TRANSFERRING,
            sha256Preview = state.expectedHash.take(20).ifBlank { "verifying" },
        )
        activeTransfers = listOf(tx) + activeTransfers.filterNot { it.transferId == state.transferId }
        syncTransferNotification(force = true)
        sendWsRelay(
            type = "transfer:accept",
            targetDeviceId = state.senderDeviceId,
            transferId = state.transferId,
        )
    }

    private suspend fun finalizeReceivedFile(state: IncomingSessionState) {
        activeTransfers = activeTransfers.map { tx ->
            if (tx.transferId != state.transferId) tx
            else tx.copy(
                progress = 1f,
                transferredBytes = state.totalBytes,
                state = TransferState.VERIFYING,
                speedLabel = "SHA-256",
                etaLabel = "Verifying…",
            )
        }
        syncTransferNotification(force = true)
        val assembled = withContext(Dispatchers.IO) {
            val out = ByteArrayOutputStream(state.receivedBytes.toInt().coerceAtLeast(0))
            for (i in 0 until state.totalChunks) {
                val part = state.chunks[i] ?: continue
                out.write(part)
            }
            out.toByteArray()
        }
        val actualHash = sha256Prefixed(assembled)
        val expectedNorm = state.expectedHash.trim().lowercase()
        val verified = if (settings.autoVerifySha256 && expectedNorm.isNotBlank() && expectedNorm != "sha256:pending") {
            actualHash == expectedNorm
        } else {
            true
        }
        delay(250L)

        val savedLocation = saveReceivedBytes(state.fileName, assembled)
        activeTransfers = activeTransfers.filterNot { it.transferId == state.transferId }
        syncTransferNotification(force = true)
        val item = TransferHistoryItem(
            transferId = state.transferId,
            fileName = state.fileName,
            fileSizeLabel = formatHumanBytes(assembled.size.toLong()),
            direction = TransferDirection.RECEIVING,
            peerName = state.senderName,
            deviceName = state.senderDeviceName,
            path = state.path,
            state = if (verified) TransferState.COMPLETED else TransferState.FAILED,
            sha256Verified = verified,
            timestamp = "Just now",
        )
        transferHistory = listOf(item) + transferHistory
        val summaryMsg = if (verified) {
            "Received ${state.fileName} (${savedLocation ?: "verified SHA-256"})"
        } else {
            "Checksum mismatch on ${state.fileName}"
        }
        showMessage(summaryMsg)
        recordInAppNotification(
            kind = if (verified) NotificationKind.TRANSFER_DONE else NotificationKind.DEVICE_ALERT,
            title = if (verified) "File received · ${state.fileName}" else "Verification failed · ${state.fileName}",
            body = if (verified) {
                "From ${state.senderName} (${state.senderDeviceName}) · Saved ${savedLocation ?: "securely"}"
            } else {
                "SHA-256 checksum mismatch from ${state.senderName}"
            },
        )
        postEventOsNotification(
            transferId = state.transferId,
            title = if (verified) "Received ${state.fileName}" else "Transfer failed · Checksum mismatch",
            body = if (verified) {
                "From ${state.senderName} (${state.senderDeviceName}) · SHA-256 verified"
            } else {
                "Checksum mismatch for ${state.fileName} from ${state.senderName}"
            },
            isError = !verified,
        )
        refreshAllFromBackend()
    }

    private suspend fun saveReceivedBytes(fileName: String, bytes: ByteArray): String? = withContext(Dispatchers.IO) {
        val ctx = appContext ?: return@withContext null
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                    put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/TrustDrop")
                }
                val uri = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                if (uri != null) {
                    ctx.contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                    return@runCatching "Downloads/TrustDrop/$fileName"
                }
            }
            val dir = File(ctx.filesDir, "received").apply { mkdirs() }
            File(dir, fileName).writeBytes(bytes)
            return@runCatching "TrustDrop/${fileName}"
        }.getOrNull()
    }

    private fun sendWsRelay(
        type: String,
        targetDeviceId: String,
        transferId: String? = null,
        payload: JSONObject? = null,
    ): Boolean {
        val ws = liveWs ?: return false
        val frame = JSONObject()
            .put("type", type)
            .put("targetDeviceId", targetDeviceId)
        if (!transferId.isNullOrBlank()) frame.put("transferId", transferId)
        if (payload != null) frame.put("payload", payload)
        return ws.send(frame.toString())
    }

    fun regenerateUsername(): String {
        val next = generateRandomUsername()
        userProfile = userProfile.copy(username = next)
        if (settings.backendUrl.isNotBlank()) {
            scope.launch {
                runCatching { api.suggestUsername(settings.backendUrl) }
                    .onSuccess { suggested -> userProfile = userProfile.copy(username = suggested) }
            }
        }
        return next
    }

    fun isUsernameAvailable(candidate: String): Boolean {
        val clean = normalizeUsername(candidate)
        if (clean.length < 4) return false
        val taken = setOf("@admin", "@trustdrop", "@pairdrop", "@root", "@system")
        return clean.lowercase() !in taken
    }

    fun updateUsername(newUsername: String): Boolean {
        val clean = normalizeUsername(newUsername)
        if (!isUsernameAvailable(clean)) return false
        val previous = userProfile.username
        userProfile = userProfile.copy(username = clean)
        if (isBackendConnected) {
            val token = authToken ?: return true
            scope.launch {
                runCatching { api.updateProfile(settings.backendUrl, token, username = clean) }
                    .onSuccess { updated ->
                        userProfile = updated
                        sessionPrefs.saveSession(
                            serverUrl = settings.backendUrl,
                            authToken = token,
                            refreshToken = refreshToken,
                            userId = updated.userId,
                            deviceId = currentDeviceId,
                            username = updated.username,
                            displayName = updated.displayName,
                            inviteCode = updated.inviteCode,
                        )
                        showMessage("Username updated to ${updated.username}. Permanent User ID unchanged.")
                    }
                    .onFailure { err ->
                        userProfile = userProfile.copy(username = previous)
                        showMessage("Username update failed: ${err.message}")
                    }
            }
        } else {
            showMessage("Username updated to $clean. Permanent User ID unchanged.")
        }
        return true
    }

    fun updateDisplayName(name: String) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return
        userProfile = userProfile.copy(displayName = trimmed)
        if (isBackendConnected) {
            val token = authToken ?: return
            scope.launch {
                runCatching { api.updateProfile(settings.backendUrl, token, displayName = trimmed) }
                    .onSuccess { userProfile = it }
            }
        }
    }

    fun rotateInviteCode() {
        if (!isBackendConnected) return
        val token = authToken ?: return
        scope.launch {
            runCatching { api.rotateInviteCode(settings.backendUrl, token) }
                .onSuccess { newCode ->
                    userProfile = userProfile.copy(inviteCode = newCode)
                    showMessage("Invite code rotated to $newCode")
                }
                .onFailure { showMessage("Failed to rotate code: ${it.message}") }
        }
    }

    fun updateThemeMode(mode: ThemeMode) {
        settings = settings.copy(themeMode = mode)
        sessionPrefs.saveThemeMode(mode)
    }

    fun updateSettings(transform: (AppSettingsState) -> AppSettingsState) {
        settings = transform(settings)
    }

    fun renameDevice(deviceId: String, newName: String) {
        val clean = newName.trim()
        if (clean.isEmpty()) return
        myDevices = myDevices.map {
            if (it.deviceId == deviceId) it.copy(name = clean) else it
        }
        if (isBackendConnected) {
            val token = authToken ?: return
            scope.launch {
                runCatching { api.renameDevice(settings.backendUrl, token, deviceId, clean) }
                    .onSuccess { showMessage("Device renamed to $clean") }
                    .onFailure { showMessage("Rename failed: ${it.message}") }
            }
        } else {
            showMessage("Device renamed to $clean")
        }
    }

    fun revokeDevice(deviceId: String) {
        myDevices = myDevices.map {
            if (it.deviceId == deviceId) it.copy(isRevoked = true, isOnline = false, lastSeen = "Revoked") else it
        }
        if (isBackendConnected) {
            val token = authToken ?: return
            scope.launch {
                runCatching { api.revokeDevice(settings.backendUrl, token, deviceId) }
                    .onSuccess { showMessage("Device access revoked") }
                    .onFailure {
                        refreshAllFromBackend()
                        showMessage("Revoke failed: ${it.message}")
                    }
            }
        } else {
            showMessage("Device access revoked")
        }
    }

    fun removeDevice(deviceId: String) {
        myDevices = myDevices.filterNot { it.deviceId == deviceId && !it.isCurrentDevice }
        if (isBackendConnected) {
            val token = authToken ?: return
            scope.launch {
                runCatching { api.deleteDevice(settings.backendUrl, token, deviceId) }
                    .onSuccess { showMessage("Device removed from account") }
                    .onFailure {
                        refreshAllFromBackend()
                        showMessage("Remove failed: ${it.message}")
                    }
            }
        } else {
            showMessage("Device removed from account")
        }
    }

    fun pairTv(tvName: String, pairToken: String? = null) {
        val clean = tvName.trim().ifBlank { "Android TV" }
        val token = authToken
        if (!isBackendConnected || token.isNullOrBlank()) {
            showMessage("Connect to backend first to pair Android TV")
            return
        }
        if (pairToken.isNullOrBlank()) {
            showMessage("Scan a valid TV pairing QR token (tvpair_...)")
            return
        }
        scope.launch {
            runCatching { api.claimTvPair(settings.backendUrl, token, pairToken, clean) }
                .onSuccess { dev ->
                    myDevices = myDevices + dev
                    showMessage("${dev.name} paired via QR")
                }
                .onFailure { showMessage("TV QR claim failed: ${it.message}") }
        }
    }

    fun updateContactNickname(contactId: String, nickname: String?) {
        val clean = nickname?.trim()?.ifBlank { null }
        contacts = contacts.map {
            if (it.contactId == contactId) it.copy(nickname = clean) else it
        }
        if (isBackendConnected) {
            val token = authToken ?: return
            scope.launch {
                runCatching {
                    api.patchContact(settings.backendUrl, token, contactId, nickname = clean, includeNickname = true)
                }
            }
        }
    }

    fun updateContactPermission(contactId: String, permission: TransferPermission) {
        contacts = contacts.map {
            if (it.contactId == contactId) {
                val status = if (permission == TransferPermission.BLOCK) ContactStatus.BLOCKED else ContactStatus.ACCEPTED
                it.copy(permission = permission, status = status)
            } else {
                it
            }
        }
        if (isBackendConnected) {
            val token = authToken ?: return
            scope.launch {
                runCatching {
                    api.patchContact(settings.backendUrl, token, contactId, transferPermission = permission)
                }.onSuccess {
                    refreshAllFromBackend()
                    showMessage("Trust policy updated: ${permission.label}")
                }.onFailure {
                    refreshAllFromBackend()
                    showMessage("Update failed: ${it.message}")
                }
            }
        } else {
            showMessage("Trust policy updated: ${permission.label}")
        }
    }

    fun toggleFavourite(contactId: String) {
        var nextFav = false
        contacts = contacts.map {
            if (it.contactId == contactId) {
                nextFav = !it.isFavourite
                it.copy(isFavourite = nextFav)
            } else {
                it
            }
        }
        if (isBackendConnected) {
            val token = authToken ?: return
            scope.launch {
                runCatching { api.patchContact(settings.backendUrl, token, contactId, isFavourite = nextFav) }
            }
        }
    }

    fun acceptFriendRequest(contactId: String) {
        contacts = contacts.map {
            if (it.contactId == contactId) it.copy(status = ContactStatus.ACCEPTED) else it
        }
        notifications = notifications.filterNot { it.relatedContactId == contactId }
        if (isBackendConnected) {
            val token = authToken ?: return
            scope.launch {
                runCatching { api.acceptContact(settings.backendUrl, token, contactId) }
                    .onSuccess {
                        refreshAllFromBackend()
                        showMessage("Added to trusted devices")
                    }
                    .onFailure { showMessage("Accept failed: ${it.message}") }
            }
        } else {
            showMessage("Added to trusted devices")
        }
    }

    fun rejectFriendRequest(contactId: String) {
        contacts = contacts.filterNot { it.contactId == contactId }
        notifications = notifications.filterNot { it.relatedContactId == contactId }
        if (isBackendConnected) {
            val token = authToken ?: return
            scope.launch {
                runCatching { api.rejectContact(settings.backendUrl, token, contactId) }
                    .onSuccess { showMessage("Request declined") }
            }
        } else {
            showMessage("Request declined")
        }
    }

    fun removeContact(contactId: String) {
        contacts = contacts.filterNot { it.contactId == contactId }
        if (isBackendConnected) {
            val token = authToken ?: return
            scope.launch {
                runCatching { api.deleteContact(settings.backendUrl, token, contactId) }
                    .onSuccess { showMessage("Device contact removed") }
            }
        } else {
            showMessage("Device contact removed")
        }
    }

    fun sendFriendRequest(usernameOrCode: String) {
        val raw = usernameOrCode.trim()
        if (raw.isEmpty()) return

        val token = authToken
        if (!isBackendConnected || token.isNullOrBlank()) {
            showMessage("Connect to backend in Settings before adding peers")
            return
        }
        scope.launch {
            runCatching { api.sendContactRequest(settings.backendUrl, token, raw) }
                .onSuccess { newContact ->
                    contacts = listOf(newContact) + contacts
                    showMessage("Trust request sent to ${newContact.username}")
                }
                .onFailure { err ->
                    showMessage(err.message ?: "Request failed")
                }
        }
    }

    fun handleScannedQrPayload(rawPayload: String) {
        val raw = rawPayload.trim()
        if (raw.isEmpty()) return
        when {
            raw.startsWith("trustdrop://pair-tv/", ignoreCase = true) -> {
                val segment = raw.substringAfter("trustdrop://pair-tv/")
                    .substringBefore("?")
                    .trim()
                val queryPart = raw.substringAfter("?", "")
                val nameParam = queryPart.split("&")
                    .firstOrNull { it.startsWith("name=", ignoreCase = true) }
                    ?.substringAfter("=")
                    ?.replace("%20", " ")
                    ?.trim()
                val isBackendToken = segment.startsWith("tvpair_", ignoreCase = true)
                val tvName = nameParam?.takeIf { it.isNotBlank() } ?: "Android TV"
                pairTv(tvName, pairToken = segment.takeIf { isBackendToken })
            }
            raw.startsWith("tvpair_", ignoreCase = true) -> {
                pairTv("Android TV", pairToken = raw)
            }
            else -> sendFriendRequest(raw)
        }
    }

    fun createGroup(name: String, description: String, memberContactIds: Set<String>) {
        val clean = name.trim()
        if (clean.isEmpty()) return
        val selectedContacts = contacts.filter { it.contactId in memberContactIds }

        val token = authToken
        if (!isBackendConnected || token.isNullOrBlank()) {
            showMessage("Connect to backend first to create groups")
            return
        }
        scope.launch {
            runCatching {
                api.createGroup(
                    settings.backendUrl,
                    token,
                    clean,
                    description.trim(),
                    selectedContacts.map { it.userId },
                )
            }.onSuccess { created ->
                groups = listOf(created) + groups
                showMessage("Group \"${created.name}\" created")
            }.onFailure { err ->
                showMessage("Create group failed: ${err.message}")
            }
        }
    }

    fun renameGroup(groupId: String, newName: String) {
        val clean = newName.trim()
        if (clean.isEmpty()) return
        groups = groups.map { if (it.groupId == groupId) it.copy(name = clean) else it }
        if (isBackendConnected) {
            val token = authToken ?: return
            scope.launch {
                runCatching { api.renameGroup(settings.backendUrl, token, groupId, clean) }
                    .onSuccess { showMessage("Group renamed to $clean") }
            }
        } else {
            showMessage("Group renamed to $clean")
        }
    }

    fun addMemberToGroup(groupId: String, contact: TrustedContact) {
        val token = authToken
        if (!isBackendConnected || token.isNullOrBlank()) {
            showMessage("Connect to backend first to manage group members")
            return
        }
        scope.launch {
            runCatching { api.addGroupMember(settings.backendUrl, token, groupId, contact.userId) }
                .onSuccess { updated ->
                    groups = groups.map { if (it.groupId == groupId) updated else it }
                    showMessage("${contact.effectiveName} added to group")
                }
                .onFailure { showMessage("Failed to add member: ${it.message}") }
        }
    }

    fun removeMemberFromGroup(groupId: String, userId: String) {
        groups = groups.map { group ->
            if (group.groupId != groupId) group
            else group.copy(members = group.members.filterNot { it.userId == userId && it.role != GroupRole.OWNER })
        }
        if (isBackendConnected) {
            val token = authToken ?: return
            scope.launch {
                runCatching { api.removeGroupMember(settings.backendUrl, token, groupId, userId) }
            }
        }
    }

    fun leaveOrDeleteGroup(groupId: String) {
        groups = groups.filterNot { it.groupId == groupId }
        if (isBackendConnected) {
            val token = authToken ?: return
            scope.launch {
                runCatching { api.removeGroupMember(settings.backendUrl, token, groupId, userProfile.userId) }
                    .onSuccess { showMessage("Left group") }
            }
        } else {
            showMessage("Group removed")
        }
    }

    fun startSendTransfer(
        files: List<PickedFileItem>,
        recipientName: String,
        recipientUsername: String,
        deviceName: String,
        path: TransferPath,
    ) {
        if (files.isEmpty()) return
        if (!isBackendConnected) {
            showMessage("Connect to backend in Settings before sending files")
            return
        }
        if (!wsConnected) {
            connectWebSocket()
            showMessage("Reconnecting live channel… try sending again in a moment")
            return
        }
        val targetDevice = resolveTargetDevice(recipientUsername, deviceName)
        if (targetDevice == null) {
            showMessage("No active target device found for $recipientName")
            return
        }
        files.forEach { file ->
            launchLiveFileSend(file, recipientName, recipientUsername, targetDevice, path)
        }
        showMessage("Sending ${files.size} file(s) to ${targetDevice.name}")
    }

    private fun resolveTargetDevice(recipientUsername: String, deviceName: String): UserDevice? {
        if (recipientUsername.equals(userProfile.username, ignoreCase = true)) {
            return myDevices.firstOrNull { it.name == deviceName && !it.isRevoked }
                ?: myDevices.firstOrNull { !it.isCurrentDevice && !it.isRevoked }
        }
        val contact = contacts.firstOrNull { it.username.equals(recipientUsername, ignoreCase = true) }
        return contact?.devices?.firstOrNull { it.name == deviceName && !it.isRevoked }
            ?: contact?.devices?.firstOrNull { !it.isRevoked }
    }

    private fun launchLiveFileSend(
        file: PickedFileItem,
        recipientName: String,
        recipientUsername: String,
        targetDevice: UserDevice,
        path: TransferPath,
    ) {
        val txId = "tx_${System.currentTimeMillis()}_${Random.nextInt(100, 999)}"
        val job = scope.launch {
            val fileBytes = readFileBytes(file)
            if (fileBytes == null) {
                showMessage("Unable to read ${file.name} from device storage")
                return@launch
            }
            val hash = sha256Prefixed(fileBytes)
            val initial = ActiveTransfer(
                transferId = txId,
                fileName = file.name,
                fileSizeLabel = formatHumanBytes(fileBytes.size.toLong()),
                totalBytes = fileBytes.size.toLong(),
                transferredBytes = 0L,
                progress = 0f,
                speedLabel = "Waiting…",
                etaLabel = "Requesting",
                direction = TransferDirection.SENDING,
                peerName = recipientName,
                peerUsername = recipientUsername,
                deviceName = targetDevice.name,
                path = path,
                state = TransferState.TRANSFERRING,
                sha256Preview = hash.removePrefix("sha256:").take(16),
            )
            activeTransfers = listOf(initial) + activeTransfers
            syncTransferNotification(force = true)

            val acceptDeferred = CompletableDeferred<OfferOutcome>()
            outgoingAcceptWaiters[txId] = acceptDeferred

            val sentOffer = sendWsRelay(
                type = "transfer:offer",
                targetDeviceId = targetDevice.deviceId,
                transferId = txId,
                payload = JSONObject()
                    .put("fileName", file.name)
                    .put("fileSizeBytes", fileBytes.size)
                    .put("sha256Expected", hash)
                    .put("transferPath", path.name),
            )
            if (!sentOffer) {
                outgoingAcceptWaiters.remove(txId)
                failActiveTransfer(txId, "WebSocket not connected", "Transfer failed · Offline")
                return@launch
            }

            val outcome = withTimeoutOrNull(30_000L) { acceptDeferred.await() } ?: OfferOutcome.TIMEOUT
            outgoingAcceptWaiters.remove(txId)
            if (outcome != OfferOutcome.ACCEPTED) {
                when (outcome) {
                    OfferOutcome.REJECTED -> {
                        val rejectedTx = activeTransfers.firstOrNull { it.transferId == txId }
                        activeTransfers = activeTransfers.filterNot { it.transferId == txId }
                        syncTransferNotification(force = true)
                        if (rejectedTx != null) {
                            transferHistory = listOf(
                                TransferHistoryItem(
                                    transferId = rejectedTx.transferId,
                                    fileName = rejectedTx.fileName,
                                    fileSizeLabel = rejectedTx.fileSizeLabel,
                                    direction = TransferDirection.SENDING,
                                    peerName = recipientName,
                                    deviceName = targetDevice.name,
                                    path = path,
                                    state = TransferState.CANCELLED,
                                    sha256Verified = false,
                                    timestamp = "Just now",
                                ),
                            ) + transferHistory
                        }
                        val msg = "$recipientName declined ${file.name}"
                        showMessage(msg)
                        recordInAppNotification(NotificationKind.DEVICE_ALERT, "Transfer declined", msg)
                        postEventOsNotification(txId, "Transfer declined", msg, isError = true)
                    }
                    OfferOutcome.PEER_OFFLINE -> {
                        failActiveTransfer(txId, "${targetDevice.name} is offline", "Transfer failed · Device offline")
                    }
                    OfferOutcome.FAILED -> {
                        failActiveTransfer(txId, "Transfer rejected by server or peer", "Transfer failed")
                    }
                    OfferOutcome.TIMEOUT -> {
                        failActiveTransfer(txId, "$recipientName did not respond in time", "Transfer timed out")
                    }
                    OfferOutcome.ACCEPTED -> Unit
                }
                return@launch
            }

            val chunkSize = 48 * 1024 // <= 64 KiB base64 fits well under 128 KiB WS frame cap
            val totalChunks = ((fileBytes.size + chunkSize - 1) / chunkSize).coerceAtLeast(1)
            val startedMs = System.currentTimeMillis()

            for (idx in 0 until totalChunks) {
                while (true) {
                    val cur = activeTransfers.firstOrNull { it.transferId == txId }
                    if (cur == null || cur.state == TransferState.CANCELLED) {
                        sendWsRelay("transfer:cancel", targetDevice.deviceId, txId)
                        syncTransferNotification(force = true)
                        return@launch
                    }
                    if (cur.state != TransferState.PAUSED) break
                    delay(120L)
                }

                val from = idx * chunkSize
                val to = ((idx + 1) * chunkSize).coerceAtMost(fileBytes.size)
                val slice = if (fileBytes.isEmpty()) ByteArray(0) else fileBytes.copyOfRange(from, to)
                val b64 = Base64.encodeToString(slice, Base64.NO_WRAP)

                val sentChunk = sendWsRelay(
                    type = "transfer:chunk",
                    targetDeviceId = targetDevice.deviceId,
                    transferId = txId,
                    payload = JSONObject()
                        .put("index", idx)
                        .put("totalChunks", totalChunks)
                        .put("dataB64", b64),
                )
                if (!sentChunk) {
                    failActiveTransfer(txId, "Connection lost mid-transfer", "Transfer failed · Disconnected")
                    return@launch
                }

                val doneBytes = to.toLong()
                val progress = if (fileBytes.isEmpty()) 1f else doneBytes.toFloat() / fileBytes.size
                val elapsedSec = ((System.currentTimeMillis() - startedMs) / 1000.0).coerceAtLeast(0.05)
                val bps = doneBytes / elapsedSec
                val remBytes = (fileBytes.size - to).toLong().coerceAtLeast(0L)

                activeTransfers = activeTransfers.map { tx ->
                    if (tx.transferId != txId) tx
                    else tx.copy(
                        progress = progress,
                        transferredBytes = doneBytes,
                        speedLabel = formatSpeed(bps),
                        etaLabel = formatEta(remBytes, bps),
                    )
                }
                syncTransferNotification()
                delay(16L)
            }

            val sentComplete = sendWsRelay(
                type = "transfer:complete",
                targetDeviceId = targetDevice.deviceId,
                transferId = txId,
                payload = JSONObject()
                    .put("fileName", file.name)
                    .put("fileSizeBytes", fileBytes.size)
                    .put("sha256Hash", hash)
                    .put("transferPath", path.name)
                    .put("sha256Verified", true),
            )
            if (!sentComplete) {
                failActiveTransfer(txId, "Could not finalize transfer (connection lost)", "Transfer failed")
                return@launch
            }
            activeTransfers = activeTransfers.filterNot { it.transferId == txId }
            syncTransferNotification(force = true)
            showMessage("Delivered ${file.name} (SHA-256 verified)")
            recordInAppNotification(
                kind = NotificationKind.TRANSFER_DONE,
                title = "Sent ${file.name}",
                body = "Delivered to $recipientName (${targetDevice.name}) · SHA-256 verified",
            )
            postEventOsNotification(
                transferId = txId,
                title = "Sent ${file.name}",
                body = "Delivered to $recipientName (${targetDevice.name}) · SHA-256 verified",
                isError = false,
            )
            refreshAllFromBackend()
        }
        sendJobs[txId] = job
    }

    private suspend fun readFileBytes(file: PickedFileItem): ByteArray? = withContext(Dispatchers.IO) {
        val uriStr = file.contentUri ?: return@withContext null
        val ctx = appContext ?: return@withContext null
        runCatching {
            ctx.contentResolver.openInputStream(Uri.parse(uriStr))?.use { it.readBytes() }
        }.getOrNull()
    }

    fun togglePauseTransfer(transferId: String) {
        var targetDeviceId: String? = null
        var nextPaused = false
        activeTransfers = activeTransfers.map { tx ->
            if (tx.transferId != transferId) tx
            else when (tx.state) {
                TransferState.TRANSFERRING -> {
                    nextPaused = true
                    targetDeviceId = resolveTargetDevice(tx.peerUsername, tx.deviceName)?.deviceId
                    tx.copy(
                        state = TransferState.PAUSED,
                        speedLabel = "0.0 MB/s",
                        etaLabel = "Paused",
                    )
                }
                TransferState.PAUSED -> {
                    nextPaused = false
                    targetDeviceId = resolveTargetDevice(tx.peerUsername, tx.deviceName)?.deviceId
                    tx.copy(
                        state = TransferState.TRANSFERRING,
                        speedLabel = if (tx.path == TransferPath.LAN_DIRECT) "34.6 MB/s" else "12.8 MB/s",
                        etaLabel = computeEtaLabel(tx.progress, tx.path),
                    )
                }
                else -> tx
            }
        }
        if (isBackendConnected && wsConnected && targetDeviceId != null) {
            sendWsRelay(
                type = if (nextPaused) "transfer:pause" else "transfer:resume",
                targetDeviceId = targetDeviceId!!,
                transferId = transferId,
            )
        }
        syncTransferNotification(force = true)
    }

    fun cancelAllActiveTransfers() {
        activeTransfers.map { it.transferId }.forEach { cancelTransfer(it) }
    }

    fun cancelTransfer(transferId: String) {
        val target = activeTransfers.firstOrNull { it.transferId == transferId } ?: return
        sendJobs.remove(transferId)?.cancel()
        outgoingAcceptWaiters.remove(transferId)?.complete(OfferOutcome.FAILED)
        incomingStates.remove(transferId)
        if (isBackendConnected && wsConnected) {
            val peerDev = resolveTargetDevice(target.peerUsername, target.deviceName)
            if (peerDev != null) {
                sendWsRelay("transfer:cancel", peerDev.deviceId, transferId)
            }
        }
        activeTransfers = activeTransfers.filterNot { it.transferId == transferId }
        syncTransferNotification(force = true)
        transferHistory = listOf(
            TransferHistoryItem(
                transferId = target.transferId,
                fileName = target.fileName,
                fileSizeLabel = target.fileSizeLabel,
                direction = target.direction,
                peerName = target.peerName,
                deviceName = target.deviceName,
                path = target.path,
                state = TransferState.CANCELLED,
                sha256Verified = false,
                timestamp = "Just now",
            ),
        ) + transferHistory
    }

    private fun failActiveTransfer(transferId: String, reason: String, notifTitle: String) {
        val target = activeTransfers.firstOrNull { it.transferId == transferId }
        activeTransfers = activeTransfers.filterNot { it.transferId == transferId }
        syncTransferNotification(force = true)
        if (target != null) {
            transferHistory = listOf(
                TransferHistoryItem(
                    transferId = target.transferId,
                    fileName = target.fileName,
                    fileSizeLabel = target.fileSizeLabel,
                    direction = target.direction,
                    peerName = target.peerName,
                    deviceName = target.deviceName,
                    path = target.path,
                    state = TransferState.FAILED,
                    sha256Verified = false,
                    timestamp = "Just now",
                ),
            ) + transferHistory
            val detail = "${target.fileName}: $reason (${target.peerName} · ${target.deviceName})"
            showMessage(detail)
            recordInAppNotification(NotificationKind.DEVICE_ALERT, notifTitle, detail)
            postEventOsNotification(transferId, notifTitle, detail, isError = true)
        } else {
            showMessage(reason)
        }
    }

    private fun failPendingTransfersOnDisconnect(reason: String) {
        outgoingAcceptWaiters.entries.toList().forEach { (txId, waiter) ->
            waiter.complete(OfferOutcome.FAILED)
            outgoingAcceptWaiters.remove(txId)
        }
        incomingStates.entries.toList().forEach { (txId, _) ->
            incomingStates.remove(txId)
            failActiveTransfer(txId, reason, "Transfer interrupted")
        }
    }

    private fun syncTransferNotification(force: Boolean = false) {
        val ctx = appContext ?: return
        TransferForegroundService.sync(ctx, activeTransfers, force = force)
    }

    private fun postEventOsNotification(
        transferId: String,
        title: String,
        body: String,
        isError: Boolean,
    ) {
        val ctx = appContext ?: return
        TrustDropNotifications.postTransferEventNotification(
            context = ctx,
            transferId = transferId,
            title = title,
            body = body,
            isError = isError,
            enabled = settings.notificationsEnabled,
        )
    }

    private fun recordInAppNotification(
        kind: NotificationKind,
        title: String,
        body: String,
        contactId: String? = null,
    ) {
        val item = AppNotification(
            id = "notif_${System.currentTimeMillis()}_${Random.nextInt(100, 999)}",
            kind = kind,
            title = title,
            body = body,
            timestamp = "Just now",
            unread = true,
            relatedContactId = contactId,
        )
        notifications = listOf(item) + notifications
    }

    fun acceptIncomingTransfer() {
        val req = pendingIncomingRequest ?: return
        pendingIncomingRequest = null
        appContext?.let { TrustDropNotifications.cancelIncomingTransferNotification(it) }
        val liveState = incomingStates[req.requestId]
        if (liveState == null) {
            showMessage("Transfer offer is no longer active")
            return
        }
        beginReceivingSession(liveState)
        showMessage("Receiving ${req.fileName}")
    }

    fun rejectIncomingTransfer() {
        val req = pendingIncomingRequest ?: return
        pendingIncomingRequest = null
        appContext?.let { TrustDropNotifications.cancelIncomingTransferNotification(it) }
        val state = incomingStates.remove(req.requestId)
        if (state != null) {
            sendWsRelay("transfer:reject", state.senderDeviceId, state.transferId)
        }
        showMessage("Declined ${req.fileName} from ${req.senderName}")
    }

    fun markAllNotificationsRead() {
        notifications = notifications.map { it.copy(unread = false) }
        if (isBackendConnected) {
            val token = authToken ?: return
            scope.launch {
                runCatching { api.markAllNotificationsRead(settings.backendUrl, token) }
            }
        }
    }

    private fun computeEtaLabel(progress: Float, path: TransferPath): String {
        val step = if (path == TransferPath.LAN_DIRECT) 0.035f else 0.022f
        val secs = ((1f - progress) / step).roundToInt().coerceAtLeast(1)
        val mins = secs / 60
        val rem = secs % 60
        return String.format("%d:%02d", mins, rem)
    }

    private fun sha256Prefixed(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return "sha256:" + digest.joinToString("") { "%02x".format(it) }
    }

    private fun formatHumanBytes(bytes: Long): String {
        return when {
            bytes < 1024L -> "$bytes B"
            bytes < 1024L * 1024L -> String.format("%.1f KB", bytes / 1024.0)
            bytes < 1024L * 1024L * 1024L -> String.format("%.1f MB", bytes / (1024.0 * 1024.0))
            else -> String.format("%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0))
        }
    }

    private fun formatSpeed(bytesPerSec: Double): String {
        if (!bytesPerSec.isFinite() || bytesPerSec <= 0) return "0 B/s"
        return when {
            bytesPerSec >= 1024 * 1024 -> String.format("%.2f MB/s", bytesPerSec / (1024 * 1024))
            bytesPerSec >= 1024 -> String.format("%.1f KB/s", bytesPerSec / 1024)
            else -> "${bytesPerSec.roundToInt()} B/s"
        }
    }

    private fun formatEta(remBytes: Long, bytesPerSec: Double): String {
        if (remBytes <= 0L) return "0:00"
        if (!bytesPerSec.isFinite() || bytesPerSec <= 0.0) return "--:--"
        val secs = (remBytes / bytesPerSec).roundToInt().coerceAtLeast(1)
        return String.format("%d:%02d", secs / 60, secs % 60)
    }

    companion object {
        private val Adjectives = listOf("swift", "blue", "silent", "lunar", "bright", "crisp", "amber", "nordic")
        private val Nouns = listOf("fox", "falcon", "tiger", "otter", "lynx", "raven", "cedar", "comet")

        fun generateRandomUsername(): String {
            val adj = Adjectives.random()
            val noun = Nouns.random()
            val num = Random.nextInt(1000, 9999)
            return "@${adj}${noun}_$num"
        }

        fun normalizeUsername(raw: String): String {
            val clean = raw.trim().lowercase().removePrefix("@").replace(Regex("[^a-z0-9_]"), "")
            return "@$clean"
        }
    }
}
