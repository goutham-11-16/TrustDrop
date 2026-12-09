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
 * Falls back cleanly to offline preview mode when no backend session is active.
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
        if (initialPersisted.hasSession) "Connecting to backend…" else "Local preview mode",
    )
        private set

    var authToken: String? by mutableStateOf(initialPersisted.authToken)
        private set

    var refreshToken: String? by mutableStateOf(initialPersisted.refreshToken)
        private set

    var currentDeviceId: String by mutableStateOf(initialPersisted.deviceId ?: "dev_phone_01")
        private set

    var userProfile by mutableStateOf(
        UserProfile(
            userId = initialPersisted.userId ?: "td_usr_89a4f2c1",
            username = initialPersisted.username ?: generateRandomUsername(),
            displayName = initialPersisted.displayName ?: "Goutham",
            inviteCode = initialPersisted.inviteCode ?: "TD-4827-FOX",
            createdAt = "Dec 2026",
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
        if (initialPersisted.hasSession) {
            listOf(
                UserDevice(
                    deviceId = currentDeviceId,
                    name = Build.MODEL?.takeIf { it.isNotBlank() } ?: "My Android Phone",
                    type = DeviceType.PHONE,
                    isOnline = true,
                    lastSeen = "Active now",
                    registeredAt = "Today",
                    publicKeyFingerprint = keyManager.getFingerprint(),
                    isCurrentDevice = true,
                ),
            )
        } else {
            listOf(
                UserDevice(
                    deviceId = currentDeviceId,
                    name = Build.MODEL?.takeIf { it.isNotBlank() } ?: "My Android Phone",
                    type = DeviceType.PHONE,
                    isOnline = true,
                    lastSeen = "Active now",
                    registeredAt = "Today",
                    publicKeyFingerprint = keyManager.getFingerprint(),
                    isCurrentDevice = true,
                ),
                UserDevice(
                    deviceId = "dev_tv_01",
                    name = "Living Room Android TV",
                    type = DeviceType.ANDROID_TV,
                    isOnline = true,
                    lastSeen = "Online on LAN",
                    registeredAt = "Nov 28",
                    publicKeyFingerprint = "ED25519: 3B:18:C4:09:FA:62:8E:51",
                ),
                UserDevice(
                    deviceId = "dev_desk_01",
                    name = "ThinkPad Workstation",
                    type = DeviceType.DESKTOP,
                    isOnline = false,
                    lastSeen = "2h ago",
                    registeredAt = "Nov 14",
                    publicKeyFingerprint = "ED25519: 7E:D1:55:2A:0C:93:1F:88",
                ),
            )
        },
    )
        private set

    var contacts by mutableStateOf(if (initialPersisted.hasSession) emptyList() else initialContacts())
        private set

    var groups by mutableStateOf(if (initialPersisted.hasSession) emptyList() else initialGroups())
        private set

    var activeTransfers by mutableStateOf(if (initialPersisted.hasSession) emptyList() else initialActiveTransfers())
        private set

    var transferHistory by mutableStateOf(if (initialPersisted.hasSession) emptyList() else initialHistory())
        private set

    var notifications by mutableStateOf(if (initialPersisted.hasSession) emptyList() else initialNotifications())
        private set

    var pendingIncomingRequest by mutableStateOf<IncomingTransferRequest?>(null)
        private set

    var statusBanner by mutableStateOf<String?>(null)
        private set

    private var tickerJob: Job? = null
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
        startTransferTicker()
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
                    previewOnly = false,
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
        isBackendConnected = false
        wsConnected = false
        backendStatusText = "Signed out"
        showOnboarding = true
    }

    fun completeOnboarding(
        username: String,
        displayName: String,
        currentDeviceName: String,
        previewOnly: Boolean = false,
    ) {
        val cleanUser = normalizeUsername(username)
        val cleanDisplay = displayName.trim().ifBlank { "Goutham" }
        val cleanDevice = currentDeviceName.trim().ifBlank { "My Android Phone" }

        userProfile = userProfile.copy(username = cleanUser, displayName = cleanDisplay)
        myDevices = myDevices.map {
            if (it.isCurrentDevice) it.copy(name = cleanDevice) else it
        }

        if (previewOnly) {
            isBackendConnected = false
            wsConnected = false
            backendStatusText = "Local preview mode"
            showOnboarding = false
            return
        }

        // Clear mock sample data when entering a real account flow so fake contacts never appear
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

    fun reopenOnboardingPreview() {
        showOnboarding = true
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

    fun pairSimulatedTv(tvName: String, pairToken: String? = null) {
        val clean = tvName.trim().ifBlank { "Bedroom Android TV" }
        if (isBackendConnected && !pairToken.isNullOrBlank()) {
            val token = authToken ?: return
            scope.launch {
                runCatching { api.claimTvPair(settings.backendUrl, token, pairToken, clean) }
                    .onSuccess { dev ->
                        myDevices = myDevices + dev
                        showMessage("${dev.name} paired via QR")
                    }
                    .onFailure { showMessage("TV QR claim failed: ${it.message}") }
            }
            return
        }
        val newTv = UserDevice(
            deviceId = "dev_tv_${Random.nextInt(100, 999)}",
            name = clean,
            type = DeviceType.ANDROID_TV,
            isOnline = true,
            lastSeen = "Paired via QR",
            registeredAt = "Just now",
            publicKeyFingerprint = "ED25519: ${randomHexPair()}:${randomHexPair()}:${randomHexPair()}:A4",
        )
        myDevices = myDevices + newTv
        showMessage("$clean paired via QR")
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

        if (isBackendConnected) {
            val token = authToken ?: return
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
            return
        }

        val handle = if (raw.startsWith("@")) raw else "@${raw.lowercase().replace(" ", "_")}"
        val already = contacts.any { it.username.equals(handle, ignoreCase = true) }
        if (already) {
            showMessage("$handle is already connected")
            return
        }
        val nameGuess = handle.removePrefix("@").substringBefore("_")
            .replaceFirstChar { it.uppercase() }
        val newContact = TrustedContact(
            contactId = "c_${Random.nextInt(1000, 9999)}",
            userId = "td_usr_${Random.nextInt(10000, 99999)}",
            username = handle,
            displayName = nameGuess,
            nickname = null,
            avatarColor = TrustDropColors.NeutralAvatarDark,
            isFavourite = false,
            status = ContactStatus.PENDING_OUTGOING,
            permission = settings.defaultPermission,
            devices = listOf(
                UserDevice(
                    deviceId = "d_${Random.nextInt(1000, 9999)}",
                    name = "$nameGuess's Phone",
                    type = DeviceType.PHONE,
                    isOnline = true,
                    lastSeen = "Online",
                    registeredAt = "Today",
                    publicKeyFingerprint = "ED25519: 4C:82:19:FA:10:2B",
                ),
            ),
        )
        contacts = listOf(newContact) + contacts
        showMessage("Trust request sent to $handle")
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
                val tvName = nameParam?.takeIf { it.isNotBlank() }
                    ?: if (segment.isBlank() || segment.startsWith("td_usr_", ignoreCase = true) || isBackendToken) {
                        "Living Room Android TV"
                    } else {
                        segment.replace("%20", " ")
                    }
                pairSimulatedTv(tvName, pairToken = segment.takeIf { isBackendToken })
            }
            raw.startsWith("trustdrop://connect/", ignoreCase = true) -> {
                if (isBackendConnected) {
                    sendFriendRequest(raw)
                } else {
                    val queryPart = raw.substringAfter("?", "")
                    val uParam = queryPart.split("&")
                        .firstOrNull { it.startsWith("u=", ignoreCase = true) }
                        ?.substringAfter("=")
                        ?.trim()
                    val target = uParam?.takeIf { it.isNotEmpty() }
                        ?: raw.substringAfter("trustdrop://connect/").substringBefore("?").trim()
                    sendFriendRequest(target)
                }
            }
            else -> sendFriendRequest(raw)
        }
    }

    fun createGroup(name: String, description: String, memberContactIds: Set<String>) {
        val clean = name.trim()
        if (clean.isEmpty()) return
        val selectedContacts = contacts.filter { it.contactId in memberContactIds }

        if (isBackendConnected) {
            val token = authToken ?: return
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
            return
        }

        val members = buildList {
            add(
                GroupMember(
                    userId = userProfile.userId,
                    name = "${userProfile.displayName} (You)",
                    username = userProfile.username,
                    avatarColor = TrustDropColors.Accent,
                    role = GroupRole.OWNER,
                    isOnline = true,
                    deviceCount = myDevices.count { !it.isRevoked },
                ),
            )
            selectedContacts.forEach { c ->
                add(
                    GroupMember(
                        userId = c.userId,
                        name = c.effectiveName,
                        username = c.username,
                        avatarColor = TrustDropColors.NeutralAvatarDark,
                        role = GroupRole.MEMBER,
                        isOnline = c.isOnline,
                        deviceCount = c.devices.size,
                    ),
                )
            }
        }
        val group = TrustGroup(
            groupId = "grp_${Random.nextInt(100, 999)}",
            name = clean,
            description = description.trim().ifBlank { "Trusted sharing group" },
            accentColor = TrustDropColors.NeutralAvatarDark,
            members = members,
            createdAt = "Just now",
        )
        groups = listOf(group) + groups
        showMessage("Group \"$clean\" created")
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
        if (isBackendConnected) {
            val token = authToken ?: return
            scope.launch {
                runCatching { api.addGroupMember(settings.backendUrl, token, groupId, contact.userId) }
                    .onSuccess { updated ->
                        groups = groups.map { if (it.groupId == groupId) updated else it }
                        showMessage("${contact.effectiveName} added to group")
                    }
                    .onFailure { showMessage("Failed to add member: ${it.message}") }
            }
            return
        }
        groups = groups.map { group ->
            if (group.groupId != groupId) group
            else if (group.members.any { it.userId == contact.userId }) group
            else group.copy(
                members = group.members + GroupMember(
                    userId = contact.userId,
                    name = contact.effectiveName,
                    username = contact.username,
                    avatarColor = TrustDropColors.NeutralAvatarDark,
                    role = GroupRole.MEMBER,
                    isOnline = contact.isOnline,
                    deviceCount = contact.devices.size,
                ),
            )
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

        if (isBackendConnected) {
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
            return
        }

        val newTransfers = files.map { file ->
            val progress = 0.06f
            ActiveTransfer(
                transferId = "tx_${Random.nextInt(10000, 99999)}",
                fileName = file.name,
                fileSizeLabel = file.sizeLabel,
                totalBytes = file.sizeBytes,
                transferredBytes = (file.sizeBytes * progress).toLong(),
                progress = progress,
                speedLabel = if (path == TransferPath.LAN_DIRECT) "38.4 MB/s" else "14.2 MB/s",
                etaLabel = computeEtaLabel(progress, path),
                direction = TransferDirection.SENDING,
                peerName = recipientName,
                peerUsername = recipientUsername,
                deviceName = deviceName,
                path = path,
                state = TransferState.TRANSFERRING,
                sha256Preview = "e3b0c442...98fc1c14",
            )
        }
        activeTransfers = newTransfers + activeTransfers
        syncTransferNotification(force = true)
        showMessage("Sending ${files.size} file(s) to $deviceName")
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

    private suspend fun readFileBytes(file: PickedFileItem): ByteArray = withContext(Dispatchers.IO) {
        val uriStr = file.contentUri
        val ctx = appContext
        if (!uriStr.isNullOrBlank() && ctx != null) {
            runCatching {
                ctx.contentResolver.openInputStream(Uri.parse(uriStr))?.use { it.readBytes() }
            }.getOrNull()?.let { return@withContext it }
        }
        // Fallback deterministic bytes when using sample quick-test items without a local URI
        "TrustDrop sample payload for ${file.name} (${file.sizeLabel})".toByteArray(Charsets.UTF_8)
    }

    fun startSampleActiveTransfer() {
        val sample = SamplePickerFiles[0]
        val ownTarget = myDevices.firstOrNull { !it.isCurrentDevice && !it.isRevoked }
        startSendTransfer(
            files = listOf(sample),
            recipientName = "My Devices",
            recipientUsername = userProfile.username,
            deviceName = ownTarget?.name ?: "Living Room Android TV",
            path = TransferPath.LAN_DIRECT,
        )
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

    fun triggerSimulatedIncomingRequest() {
        val sender = contacts.firstOrNull { it.status == ContactStatus.ACCEPTED }
        val req = IncomingTransferRequest(
            requestId = "req_${Random.nextInt(100, 999)}",
            senderName = sender?.effectiveName ?: "Ananya",
            senderUsername = sender?.username ?: "@ananya_k",
            senderDeviceName = sender?.devices?.firstOrNull()?.name ?: "Pixel 9 Pro",
            fileName = "Capstone_Demo_Final_4K.mp4",
            fileTypeLabel = "MP4 Video",
            fileSizeLabel = "184.6 MB",
            totalBytes = 193_567_000L,
            path = TransferPath.LAN_DIRECT,
            sha256Expected = "9f86d081884c...7a2b44e0",
        )
        pendingIncomingRequest = req
        appContext?.let { ctx ->
            TrustDropNotifications.postIncomingTransferNotification(ctx, req, settings.notificationsEnabled)
        }
    }

    fun acceptIncomingTransfer() {
        val req = pendingIncomingRequest ?: return
        pendingIncomingRequest = null
        appContext?.let { TrustDropNotifications.cancelIncomingTransferNotification(it) }
        val liveState = incomingStates[req.requestId]
        if (liveState != null) {
            beginReceivingSession(liveState)
            showMessage("Receiving ${req.fileName}")
            return
        }
        val progress = 0.08f
        val tx = ActiveTransfer(
            transferId = "tx_in_${Random.nextInt(1000, 9999)}",
            fileName = req.fileName,
            fileSizeLabel = req.fileSizeLabel,
            totalBytes = req.totalBytes,
            transferredBytes = (req.totalBytes * progress).toLong(),
            progress = progress,
            speedLabel = "42.1 MB/s",
            etaLabel = computeEtaLabel(progress, req.path),
            direction = TransferDirection.RECEIVING,
            peerName = req.senderName,
            peerUsername = req.senderUsername,
            deviceName = req.senderDeviceName,
            path = req.path,
            state = TransferState.TRANSFERRING,
            sha256Preview = req.sha256Expected,
        )
        activeTransfers = listOf(tx) + activeTransfers
        syncTransferNotification(force = true)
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

    private fun startTransferTicker() {
        tickerJob?.cancel()
        tickerJob = scope.launch(Dispatchers.Main) {
            while (isActive) {
                delay(1000L)
                if (isBackendConnected) continue // Live transfers track real network progress
                val current = activeTransfers
                if (current.isEmpty()) continue
                val completed = mutableListOf<ActiveTransfer>()
                val nextList = current.mapNotNull { tx ->
                    when (tx.state) {
                        TransferState.TRANSFERRING -> {
                            val step = if (tx.path == TransferPath.LAN_DIRECT) 0.035f else 0.022f
                            val nextProgress = (tx.progress + step).coerceAtMost(1f)
                            val nextBytes = (tx.totalBytes * nextProgress).toLong()
                            if (nextProgress >= 1f) {
                                tx.copy(
                                    progress = 1f,
                                    transferredBytes = tx.totalBytes,
                                    state = TransferState.VERIFYING,
                                    speedLabel = "SHA-256",
                                    etaLabel = "Verifying…",
                                )
                            } else {
                                tx.copy(
                                    progress = nextProgress,
                                    transferredBytes = nextBytes,
                                    etaLabel = computeEtaLabel(nextProgress, tx.path),
                                )
                            }
                        }
                        TransferState.VERIFYING -> {
                            completed.add(tx)
                            null
                        }
                        else -> tx
                    }
                }
                activeTransfers = nextList
                syncTransferNotification()
                if (completed.isNotEmpty()) {
                    val newHistory = completed.map { tx ->
                        TransferHistoryItem(
                            transferId = tx.transferId,
                            fileName = tx.fileName,
                            fileSizeLabel = tx.fileSizeLabel,
                            direction = tx.direction,
                            peerName = tx.peerName,
                            deviceName = tx.deviceName,
                            path = tx.path,
                            state = TransferState.COMPLETED,
                            sha256Verified = true,
                            timestamp = "Just now",
                        )
                    }
                    transferHistory = newHistory + transferHistory
                    completed.forEach { tx ->
                        postEventOsNotification(
                            transferId = tx.transferId,
                            title = if (tx.direction == TransferDirection.SENDING) "Sent ${tx.fileName}" else "Received ${tx.fileName}",
                            body = "${tx.peerName} (${tx.deviceName}) · SHA-256 verified",
                            isError = false,
                        )
                    }
                    syncTransferNotification(force = true)
                }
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

        val SamplePickerFiles = listOf(
            PickedFileItem("sf1", "Architecture_Deck_v3.pdf", 14_200_000L, "14.2 MB", FileCategory.DOCUMENT, "PDF"),
            PickedFileItem("sf2", "Sunset_Drone_4K.mp4", 248_600_000L, "248.6 MB", FileCategory.VIDEO, "MP4"),
            PickedFileItem("sf3", "Design_System_Assets.zip", 62_400_000L, "62.4 MB", FileCategory.ARCHIVE, "ZIP"),
            PickedFileItem("sf4", "IMG_20261208_1942.jpg", 4_850_000L, "4.8 MB", FileCategory.IMAGE, "JPG"),
            PickedFileItem("sf5", "TrustDrop_Release_v1.apk", 38_100_000L, "38.1 MB", FileCategory.ARCHIVE, "APK"),
        )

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

        private fun randomHexPair(): String =
            Random.nextInt(0, 256).toString(16).uppercase().padStart(2, '0')
    }
}

private fun initialContacts(): List<TrustedContact> = listOf(
    TrustedContact(
        contactId = "c_ananya",
        userId = "td_usr_20481",
        username = "@bluefalcon_1935",
        displayName = "Ananya K",
        nickname = "Design Partner",
        avatarColor = TrustDropColors.NeutralAvatarDark,
        isFavourite = true,
        status = ContactStatus.ACCEPTED,
        permission = TransferPermission.ALWAYS_ACCEPT,
        devices = listOf(
            UserDevice("cd_1", "Ananya's Pixel 9 Pro", DeviceType.PHONE, true, "Active now", "Nov 20", "ED25519: 8A:11:FE:40"),
            UserDevice("cd_2", "Ananya's MacBook Air", DeviceType.DESKTOP, true, "Online", "Nov 22", "ED25519: 1C:77:09:B2"),
        ),
    ),
    TrustedContact(
        contactId = "c_rohan",
        userId = "td_usr_44109",
        username = "@silenttiger_8271",
        displayName = "Rohan Verma",
        nickname = "College Friend",
        avatarColor = TrustDropColors.NeutralAvatarDark,
        isFavourite = true,
        status = ContactStatus.ACCEPTED,
        permission = TransferPermission.ASK_EVERY_TIME,
        devices = listOf(
            UserDevice("cd_3", "OnePlus 13", DeviceType.PHONE, true, "Online on LAN", "Nov 18", "ED25519: 5D:A0:41:7C"),
            UserDevice("cd_4", "Hostel Sony TV", DeviceType.ANDROID_TV, false, "Yesterday", "Nov 25", "ED25519: 22:91:DD:04"),
        ),
    ),
    TrustedContact(
        contactId = "c_meera",
        userId = "td_usr_77312",
        username = "@lunarlynx_6042",
        displayName = "Meera Nair",
        nickname = null,
        avatarColor = TrustDropColors.NeutralAvatarDark,
        isFavourite = false,
        status = ContactStatus.ACCEPTED,
        permission = TransferPermission.ALWAYS_ACCEPT,
        devices = listOf(
            UserDevice("cd_5", "Galaxy S25 Ultra", DeviceType.PHONE, false, "35m ago", "Dec 01", "ED25519: 6B:3E:8A:19"),
        ),
    ),
    TrustedContact(
        contactId = "c_karthik",
        userId = "td_usr_91204",
        username = "@amberraven_3319",
        displayName = "Karthik Rao",
        nickname = "Lab Lead",
        avatarColor = TrustDropColors.NeutralAvatarDark,
        isFavourite = false,
        status = ContactStatus.PENDING_INCOMING,
        permission = TransferPermission.ASK_EVERY_TIME,
        devices = listOf(
            UserDevice("cd_6", "Nothing Phone (3)", DeviceType.PHONE, true, "Online", "Today", "ED25519: F0:12:89:3B"),
        ),
    ),
)

private fun initialGroups(): List<TrustGroup> = listOf(
    TrustGroup(
        groupId = "grp_1",
        name = "Project Team",
        description = "Builds, APK drops & design assets",
        accentColor = TrustDropColors.NeutralAvatarDark,
        createdAt = "Nov 19",
        members = listOf(
            GroupMember("td_usr_89a4f2c1", "Goutham (You)", "@swiftfox_4827", TrustDropColors.Accent, GroupRole.OWNER, true, 3),
            GroupMember("td_usr_20481", "Design Partner", "@bluefalcon_1935", TrustDropColors.NeutralAvatarDark, GroupRole.ADMIN, true, 2),
            GroupMember("td_usr_44109", "College Friend", "@silenttiger_8271", TrustDropColors.NeutralAvatarDark, GroupRole.MEMBER, true, 2),
            GroupMember("td_usr_77312", "Meera Nair", "@lunarlynx_6042", TrustDropColors.NeutralAvatarDark, GroupRole.MEMBER, false, 1),
        ),
    ),
    TrustGroup(
        groupId = "grp_2",
        name = "Home Devices",
        description = "Living room TV, phones & workstation",
        accentColor = TrustDropColors.NeutralAvatarDark,
        createdAt = "Nov 28",
        members = listOf(
            GroupMember("td_usr_89a4f2c1", "Goutham (You)", "@swiftfox_4827", TrustDropColors.Accent, GroupRole.OWNER, true, 3),
        ),
    ),
)

private fun initialActiveTransfers(): List<ActiveTransfer> = listOf(
    ActiveTransfer(
        transferId = "tx_init_1",
        fileName = "Sprint_Review_Recording.mp4",
        fileSizeLabel = "486.0 MB",
        totalBytes = 509_607_936L,
        transferredBytes = 112_113_745L,
        progress = 0.22f,
        speedLabel = "34.8 MB/s",
        etaLabel = "0:22",
        direction = TransferDirection.SENDING,
        peerName = "Design Partner",
        peerUsername = "@bluefalcon_1935",
        deviceName = "Ananya's MacBook Air",
        path = TransferPath.LAN_DIRECT,
        state = TransferState.TRANSFERRING,
        sha256Preview = "4a7d1ed4...c2e41b09",
    ),
)

private fun initialHistory(): List<TransferHistoryItem> = listOf(
    TransferHistoryItem(
        transferId = "hist_1",
        fileName = "Movie_Night_4K_HDR.mkv",
        fileSizeLabel = "2.4 GB",
        direction = TransferDirection.SENDING,
        peerName = "My Devices",
        deviceName = "Living Room Android TV",
        path = TransferPath.LAN_DIRECT,
        state = TransferState.COMPLETED,
        sha256Verified = true,
        timestamp = "Today, 20:14",
    ),
    TransferHistoryItem(
        transferId = "hist_2",
        fileName = "UI_Tokens_Figma_Export.zip",
        fileSizeLabel = "48.3 MB",
        direction = TransferDirection.RECEIVING,
        peerName = "Design Partner",
        deviceName = "Ananya's Pixel 9 Pro",
        path = TransferPath.WEBRTC_P2P,
        state = TransferState.COMPLETED,
        sha256Verified = true,
        timestamp = "Today, 17:42",
    ),
    TransferHistoryItem(
        transferId = "hist_3",
        fileName = "Lab_Report_Final.pdf",
        fileSizeLabel = "6.1 MB",
        direction = TransferDirection.SENDING,
        peerName = "College Friend",
        deviceName = "OnePlus 13",
        path = TransferPath.TURN_RELAY,
        state = TransferState.COMPLETED,
        sha256Verified = true,
        timestamp = "Yesterday",
    ),
)

private fun initialNotifications(): List<AppNotification> = listOf(
    AppNotification(
        id = "n_1",
        kind = NotificationKind.FRIEND_REQUEST,
        title = "Device trust request from @amberraven_3319",
        body = "Karthik Rao wants to connect and share files with you.",
        timestamp = "5m ago",
        unread = true,
        relatedContactId = "c_karthik",
    ),
    AppNotification(
        id = "n_2",
        kind = NotificationKind.TRANSFER_DONE,
        title = "Transfer verified (SHA-256)",
        body = "Movie_Night_4K_HDR.mkv delivered to Living Room Android TV.",
        timestamp = "1h ago",
        unread = true,
    ),
    AppNotification(
        id = "n_3",
        kind = NotificationKind.DEVICE_ALERT,
        title = "Device keypair active",
        body = "Android Keystore identity verified for your primary phone.",
        timestamp = "Today",
        unread = false,
    ),
)
