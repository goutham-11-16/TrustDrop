package com.trustdrop.app.state

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Base64
import android.util.Log
import android.webkit.MimeTypeMap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.FileProvider
import com.google.firebase.messaging.FirebaseMessaging
import com.trustdrop.app.crypto.DeviceKeyManager
import com.trustdrop.app.crypto.E2eeRelayCrypto
import com.trustdrop.app.crypto.PasskeyManager
import com.trustdrop.app.data.*
import com.trustdrop.app.network.ApiException
import com.trustdrop.app.network.AuthResult
import com.trustdrop.app.network.IceServerSpec
import com.trustdrop.app.network.TrustDropApiClient
import com.trustdrop.app.notifications.TransferForegroundService
import com.trustdrop.app.notifications.TransferNotificationBridge
import com.trustdrop.app.notifications.TrustDropNotifications
import com.trustdrop.app.transfer.DriveChunker
import com.trustdrop.app.transfer.DriveConstants
import com.trustdrop.app.transfer.DriveFinalizationResult
import com.trustdrop.app.transfer.DriveResumeStorage
import com.trustdrop.app.transfer.DriveSendOutcome
import com.trustdrop.app.transfer.DriveSessionDriver
import com.trustdrop.app.transfer.DriveChannel
import com.trustdrop.app.transfer.LanReceiverSession
import com.trustdrop.app.transfer.LocalSendLanClient
import com.trustdrop.app.transfer.LocalSendLanConstants
import com.trustdrop.app.transfer.LocalSendLanDiscovery
import com.trustdrop.app.transfer.LocalSendLanNetwork
import com.trustdrop.app.transfer.LocalSendLanServer
import com.trustdrop.app.transfer.LocalSendLanUploadStatus
import com.trustdrop.app.transfer.WebRtcP2PTransport
import com.trustdrop.app.ui.theme.ThemeMode
import com.trustdrop.app.ui.theme.TrustDropColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.WebSocket
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.MessageDigest
import java.net.URLEncoder
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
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
            saveRelativePath = initialPersisted.saveRelativePath,
            saveTreeUri = initialPersisted.saveTreeUri,
            saveTreeLabel = initialPersisted.saveTreeLabel,
            fcmPushEnabled = initialPersisted.fcmPushEnabled,
            alwaysReadyEnabled = initialPersisted.alwaysReadyEnabled,
            backendUrl = initialPersisted.serverUrl,
            backupBackendUrl = initialPersisted.backupServerUrl,
        ),
    )
        private set

    var currentRecoveryKey by mutableStateOf(initialPersisted.savedRecoveryKeyPreview)
        private set

    var recoveryKeyQrPayload by mutableStateOf<String?>(null)
        private set

    var hasRecoveryKeyOnServer by mutableStateOf(true)
        private set

    var passkeyCount by mutableIntStateOf(initialPersisted.passkeyRegisteredCount)
        private set

    var linkedGoogleEmail by mutableStateOf(initialPersisted.linkedGoogleEmail)
        private set

    var fcmPushActiveOnServer by mutableStateOf(false)
        private set

    var deviceLinkSession by mutableStateOf<DeviceLinkStartInfo?>(null)
        private set

    var deviceLinkStatusText by mutableStateOf<String?>(null)
        private set

    var restoreBusy by mutableStateOf(false)
        private set

    var restoreError by mutableStateOf<String?>(null)
        private set

    var onboardingRegistering by mutableStateOf(false)
        private set

    var lastDeletionReceipt by mutableStateOf<DataDeletionResult?>(null)
        private set

    var deletionCancelledPopupInfo by mutableStateOf<String?>(null)
        private set

    fun dismissDeletionCancelledPopup() {
        deletionCancelledPopupInfo = null
    }

    private var deviceLinkPollJob: Job? = null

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

    var statusBannerIsError by mutableStateOf(false)
        private set

    var isRefreshing by mutableStateOf(false)
        private set

    var isInitialLoading by mutableStateOf(initialPersisted.hasSession)
        private set

    var sharedMembersByDevice by mutableStateOf<Map<String, List<SharedDeviceMember>>>(emptyMap())
        private set

    var activeShareQrPayload by mutableStateOf<String?>(null)
        private set

    var quickDropSession by mutableStateOf<QuickDropSession?>(null)
        private set

    var quickDropBusy by mutableStateOf(false)
        private set

    var quickDropError by mutableStateOf<String?>(null)
        private set

    var pendingSharedFiles by mutableStateOf<List<PickedFileItem>>(emptyList())
        private set

    var pendingQuickSendFromShare by mutableStateOf(false)
        private set

    var tvPairSession by mutableStateOf<TvPairSessionStart?>(null)
        private set

    var tvPairBusy by mutableStateOf(false)
        private set

    var tvPairStatusMessage by mutableStateOf<String?>(null)
        private set

    var tvPairError by mutableStateOf<String?>(null)
        private set

    private var tvPairPollJob: Job? = null

    private var liveWs: WebSocket? = null
    private var wsTokenUsed: String? = null
    private var deviceOnlyHistory: Boolean = false
    private var reconnectJob: Job? = null
    private var periodicSyncJob: Job? = null
    private var reconnectAttempt: Int = 0
    private var intentionalClose: Boolean = false
    private val tokenRefreshMutex = Mutex()
    private val resumeMutex = Mutex()
    private var tokenIssuedAtMs: Long = 0L
    @Volatile
    private var lastResumeSuccessAtMs: Long = 0L
    @Volatile
    private var lastSyncCompletedAtMs: Long = 0L
    @Volatile
    private var lastWsFrameAtMs: Long = 0L
    @Volatile
    private var pongWaiter: CompletableDeferred<Boolean>? = null

    private enum class OfferOutcome {
        ACCEPTED,
        REJECTED,
        PEER_OFFLINE,
        FAILED,
        TIMEOUT,
    }

    private data class SavedFileInfo(
        val locationLabel: String,
        val contentUri: String?,
    )

    private data class AcceptSignal(
        val outcome: OfferOutcome,
        val lanIps: List<String> = emptyList(),
        val lanPort: Int = 0,
        val lanToken: String? = null,
    )

    private val outgoingAcceptWaiters = ConcurrentHashMap<String, CompletableDeferred<AcceptSignal>>()
    private val outgoingFailReasons = ConcurrentHashMap<String, String>()
    private val e2eeRelayKeys = ConcurrentHashMap<String, ByteArray>()
    private val e2eeLocalPairs = ConcurrentHashMap<String, Pair<E2eeRelayCrypto.KeyPair, String>>()
    private val outgoingWebRtc = ConcurrentHashMap<String, WebRtcP2PTransport>()
    private val outgoingWsFlow = ConcurrentHashMap<String, OutgoingWsFlowState>()
    private val incomingStates = ConcurrentHashMap<String, IncomingSessionState>()
    private val seenOfferIds: MutableSet<String> = java.util.Collections.synchronizedSet(HashSet())
    private val sendJobs = ConcurrentHashMap<String, Job>()
    private val lanUploadSemaphore = Semaphore(LocalSendLanConstants.LAN_UPLOAD_CONCURRENCY)
    private val lanServer = LocalSendLanServer(
        scope = scope,
        deviceIdProvider = { currentDeviceId },
        deviceNameProvider = {
            myDevices.firstOrNull { it.isCurrentDevice }?.name ?: "TrustDrop Device"
        },
        sessionLookup = { txId -> buildLanReceiverSession(txId) },
    )
    private val lanDiscovery = LocalSendLanDiscovery(
        appContext = appContext,
        scope = scope,
    )

    @Volatile
    private var cachedIceServers: List<IceServerSpec> = emptyList()
    @Volatile
    private var cachedIceFetchedAtMs: Long = 0L

    private class OutgoingWsFlowState(
        val totalBytes: Long,
        val chunkBytes: Int,
        val startedAtMs: Long,
    ) {
        val lock = Any()
        @Volatile var receiverAcked: Boolean = false
        var highestAckedChunk: Int = -1
        var ackedBytes: Long = 0L
        var sentBytes: Long = 0L
        var lastSentChunk: Int = -1
        var lastUiBytes: Long = 0L
        @Volatile var lastAckAtMs: Long = System.currentTimeMillis()
        @Volatile var ackWakeup: CompletableDeferred<Unit>? = null

        fun onAck(chunkIndex: Int, totalBytesAcked: Long): Long? {
            synchronized(lock) {
                receiverAcked = true
                lastAckAtMs = System.currentTimeMillis()
                if (chunkIndex > highestAckedChunk) {
                    highestAckedChunk = chunkIndex
                }
                val fromIdx = if (highestAckedChunk >= 0) {
                    ((highestAckedChunk + 1).toLong() * chunkBytes.toLong()).coerceAtMost(totalBytes)
                } else 0L
                val candidate = if (totalBytesAcked > 0L) maxOf(totalBytesAcked, fromIdx) else fromIdx
                ackedBytes = maxOf(ackedBytes, candidate).coerceAtMost(totalBytes)
                ackWakeup?.complete(Unit)
                if (ackedBytes > lastUiBytes) {
                    lastUiBytes = ackedBytes
                    return ackedBytes
                }
                return null
            }
        }

        fun onSent(chunkIndex: Int, newDoneBytes: Long): Long? {
            synchronized(lock) {
                sentBytes = newDoneBytes.coerceAtMost(totalBytes)
                lastSentChunk = maxOf(lastSentChunk, chunkIndex)
                if (!receiverAcked && sentBytes > lastUiBytes) {
                    lastUiBytes = sentBytes
                    return sentBytes
                }
                return null
            }
        }

        fun windowFull(nextChunkIndex: Int, nextChunkOffset: Long): Boolean {
            synchronized(lock) {
                if (!receiverAcked) return false
                val inFlightBytes = (sentBytes - ackedBytes).coerceAtLeast(0L)
                val inFlightChunks = ((lastSentChunk - highestAckedChunk).coerceAtLeast(0))
                return inFlightBytes >= DriveConstants.FLOW_CONTROL_MAX_IN_FLIGHT_BYTES ||
                    inFlightChunks >= DriveConstants.FLOW_CONTROL_MAX_IN_FLIGHT_CHUNKS ||
                    (nextChunkIndex >= 0 && nextChunkOffset < 0L)
            }
        }
    }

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
        val tempFile: File? = null,
        val driveStorage: DriveResumeStorage? = null,
        val receivedChunkIndices: MutableSet<Int> = java.util.Collections.synchronizedSet(HashSet()),
        val receivedChunkSizes: MutableMap<Int, Int> = java.util.Collections.synchronizedMap(HashMap()),
        val chunkWriteLock: Any = Any(),
        val wsWriteMutex: Mutex = Mutex(),
        var receivedBytes: Long = 0L,
        var totalChunks: Int = 0,
        var lastWsContiguousChunk: Int = -1,
        var lastWsAckedChunk: Int = -1,
        var lastWsAckedBytes: Long = 0L,
        @Volatile var lanToken: String = "",
        @Volatile var webRtcTransport: WebRtcP2PTransport? = null,
        @Volatile var effectivePath: TransferPath = path,
        val lanConnected: AtomicBoolean = AtomicBoolean(false),
        val finalized: AtomicBoolean = AtomicBoolean(false),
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
            restoreDashboardSnapshot()
            ensureLanTransportStarted()
            scope.launch {
                resumeAuthenticatedSession()
            }
        }
    }

    private fun restoreDashboardSnapshot() {
        val raw = sessionPrefs.loadDashboardSnapshotJson() ?: return
        runCatching {
            val root = JSONObject(raw)
            val cachedDevices = api.parseDevices(root.optJSONArray("devices"))
            val contactsArr = root.optJSONArray("contacts") ?: JSONArray()
            val cachedContacts = List(contactsArr.length()) { idx -> api.parseContact(contactsArr.getJSONObject(idx)) }
            val groupsArr = root.optJSONArray("groups") ?: JSONArray()
            val cachedGroups = List(groupsArr.length()) { idx -> api.parseGroup(groupsArr.getJSONObject(idx)) }
            val cachedHistory = mergeHistoryWithLocalUris(
                api.parseHistoryList(root.optJSONArray("history") ?: JSONArray()),
            )
            val cachedNotifs = api.parseNotificationsList(root.optJSONArray("notifications") ?: JSONArray())

            if (cachedDevices.isNotEmpty()) myDevices = cachedDevices
            contacts = cachedContacts
            groups = cachedGroups
            transferHistory = cachedHistory
            notifications = cachedNotifs
            if (cachedDevices.isNotEmpty() || cachedContacts.isNotEmpty() || cachedHistory.isNotEmpty()) {
                isInitialLoading = false
            }
        }
    }

    private fun persistDashboardSnapshot() {
        runCatching {
            val devicesArr = JSONArray().apply {
                myDevices.take(20).forEach { d ->
                    put(
                        JSONObject()
                            .put("deviceId", d.deviceId)
                            .put("name", d.name)
                            .put("type", d.type.name)
                            .put("isOnline", d.isOnline)
                            .put("lastSeen", d.lastSeen)
                            .put("registeredAt", d.registeredAt)
                            .put("publicKeyFingerprint", d.publicKeyFingerprint)
                            .put("isCurrentDevice", d.isCurrentDevice)
                            .put("isRevoked", d.isRevoked)
                            .put("isOwner", d.isOwner)
                            .put("isShared", d.isShared),
                    )
                }
            }
            val contactsArr = JSONArray().apply {
                contacts.take(100).forEach { c ->
                    put(
                        JSONObject()
                            .put("contactId", c.contactId)
                            .put("userId", c.userId)
                            .put("username", c.username)
                            .put("displayName", c.displayName)
                            .put("nickname", c.nickname ?: JSONObject.NULL)
                            .put("isFavourite", c.isFavourite)
                            .put("status", c.status.name)
                            .put("permission", c.permission.name)
                            .put(
                                "devices",
                                JSONArray().apply {
                                    c.devices.forEach { d ->
                                        put(
                                            JSONObject()
                                                .put("deviceId", d.deviceId)
                                                .put("name", d.name)
                                                .put("type", d.type.name)
                                                .put("isOnline", d.isOnline)
                                                .put("lastSeen", d.lastSeen)
                                                .put("registeredAt", d.registeredAt)
                                                .put("publicKeyFingerprint", d.publicKeyFingerprint)
                                                .put("isCurrentDevice", false)
                                                .put("isRevoked", d.isRevoked),
                                        )
                                    }
                                },
                            ),
                    )
                }
            }
            val groupsArr = JSONArray().apply {
                groups.take(50).forEach { g ->
                    put(
                        JSONObject()
                            .put("groupId", g.groupId)
                            .put("name", g.name)
                            .put("description", g.description)
                            .put("createdAt", g.createdAt)
                            .put(
                                "members",
                                JSONArray().apply {
                                    g.members.forEach { m ->
                                        put(
                                            JSONObject()
                                                .put("userId", m.userId)
                                                .put("name", m.name)
                                                .put("username", m.username)
                                                .put("role", m.role.name)
                                                .put("isOnline", m.isOnline)
                                                .put("deviceCount", m.deviceCount),
                                        )
                                    }
                                },
                            ),
                    )
                }
            }
            val historyArr = JSONArray().apply {
                transferHistory.take(50).forEach { h ->
                    put(
                        JSONObject()
                            .put("transferId", h.transferId)
                            .put("fileName", h.fileName)
                            .put("fileSizeLabel", h.fileSizeLabel)
                            .put("direction", h.direction.name)
                            .put("peerName", h.peerName)
                            .put("deviceName", h.deviceName)
                            .put("path", h.path.name)
                            .put("status", h.state.name)
                            .put("sha256Verified", h.sha256Verified)
                            .put("timestamp", h.timestamp)
                            .put("localUri", h.localUri ?: JSONObject.NULL),
                    )
                }
            }
            val notifsArr = JSONArray().apply {
                notifications.take(30).forEach { n ->
                    put(
                        JSONObject()
                            .put("id", n.id)
                            .put("kind", n.kind.name)
                            .put("title", n.title)
                            .put("body", n.body)
                            .put("timestamp", n.timestamp)
                            .put("unread", n.unread)
                            .put("relatedContactId", n.relatedContactId ?: JSONObject.NULL),
                    )
                }
            }
            val payload = JSONObject()
                .put("devices", devicesArr)
                .put("contacts", contactsArr)
                .put("groups", groupsArr)
                .put("history", historyArr)
                .put("notifications", notifsArr)
                .toString()
            sessionPrefs.saveDashboardSnapshotJson(payload)
        }
    }

    fun dismissStatusBanner() {
        statusBanner = null
        statusBannerIsError = false
    }

    fun showMessage(msg: String) {
        statusBannerIsError = false
        statusBanner = msg
    }

    fun showError(msg: String?) {
        statusBannerIsError = true
        statusBanner = friendlyErrorText(msg)
    }

    private fun friendlyErrorText(raw: String?): String {
        val trimmed = raw?.trim().orEmpty()
        return when {
            trimmed.isEmpty() || trimmed.equals("something went wrong", ignoreCase = true) ->
                "Action could not be completed — tap Refresh and try again"
            else -> trimmed
        }
    }

    private fun friendlyThrowable(t: Throwable, fallback: String = "Connection failed — check internet and tap Refresh"): String {
        return when (t) {
            is UnknownHostException -> "No internet connection or server address not found"
            is SocketTimeoutException -> "Server timed out — tap Refresh to retry"
            is ConnectException -> "Cannot reach TrustDrop server right now"
            is ApiException -> friendlyErrorText(t.message)
            else -> {
                val msg = t.message?.trim().orEmpty()
                if (msg.isBlank() || msg.equals("something went wrong", ignoreCase = true)) fallback else msg
            }
        }
    }

    private fun isRealtimeServerUrl(url: String): Boolean {
        val clean = url.trim()
        return clean.isNotEmpty() && !clean.contains(".vercel.app", ignoreCase = true)
    }

    private suspend fun restoreRealtimePrimaryIfStuckOnVercel(): Boolean {
        val current = settings.backendUrl.trim().trimEnd('/')
        val backup = settings.backupBackendUrl.trim().trimEnd('/')
        if (isRealtimeServerUrl(current) || !isRealtimeServerUrl(backup)) return false
        val ok = runCatching { api.checkHealth(backup) }.getOrDefault(false)
        if (!ok) return false
        settings = settings.copy(backendUrl = backup, backupBackendUrl = current)
        sessionPrefs.saveServerUrl(backup)
        sessionPrefs.saveBackupServerUrl(current)
        return true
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

    private suspend fun tryPromoteBackupServer(allowHttpOnlyServer: Boolean = false): Boolean {
        val backup = settings.backupBackendUrl.trim().trimEnd('/')
        val current = settings.backendUrl.trim().trimEnd('/')
        if (backup.isBlank() || backup == current) return false
        if (!allowHttpOnlyServer && !isRealtimeServerUrl(backup)) return false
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
            restoreRealtimePrimaryIfStuckOnVercel()
            val url = settings.backendUrl
            val ok = runCatching { api.checkHealth(url) }.getOrDefault(false)
            if (ok) {
                backendStatusText = if (isBackendConnected) "Connected ($url)" else "Reachable ($url)"
                showMessage("Backend reachable at $url")
            } else if (tryPromoteBackupServer(allowHttpOnlyServer = true)) {
                val active = settings.backendUrl
                backendStatusText = if (isBackendConnected) "Connected ($active)" else "Reachable ($active)"
            } else {
                backendStatusText = "Unreachable ($url)"
                showError("Could not reach backend at $url")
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
        periodicSyncJob?.cancel()
        periodicSyncJob = null
        appContext?.let { TrustDropAppHolder.syncAlwaysReadyService(it, enabled = false, hasSession = false) }
        if (!currentToken.isNullOrBlank()) {
            scope.launch { runCatching { api.clearPushToken(url, currentToken) } }
        }
        stopLanTransport()
        closeWebSocket()
        sessionPrefs.clearAuth()
        authToken = null
        refreshToken = null
        tokenIssuedAtMs = 0L
        currentDeviceId = ""
        currentRecoveryKey = null
        recoveryKeyQrPayload = null
        fcmPushActiveOnServer = false
        passkeyCount = 0
        linkedGoogleEmail = null
        scope.launch { PasskeyManager.signOutGoogle(appContext) }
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
        keepOnboardingForPasskey: Boolean = true,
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
        if (!keepOnboardingForPasskey) {
            showOnboarding = false
        }
        scope.launch {
            registerWithBackend(cleanUser, cleanDisplay, cleanDevice, keepOnboardingOpen = keepOnboardingForPasskey)
        }
    }

    fun finishOnboardingPasskeyStep() {
        showOnboarding = false
    }

    private suspend fun registerWithBackend(
        username: String,
        displayName: String,
        deviceName: String,
        keepOnboardingOpen: Boolean = false,
    ) {
        onboardingRegistering = true
        restoreRealtimePrimaryIfStuckOnVercel()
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
        onboardingRegistering = false
        result.onSuccess { auth ->
            applyAuthenticatedSession(auth, url = url, keepOnboardingOpen = keepOnboardingOpen)
            showMessage("Registered as ${auth.user.username} — you can save a Passkey now or skip")
        }.onFailure { err ->
            if (tryPromoteBackupServer(allowHttpOnlyServer = true)) {
                registerWithBackend(username, displayName, deviceName, keepOnboardingOpen = keepOnboardingOpen)
                return
            }
            isBackendConnected = false
            backendStatusText = "Offline (${friendlyThrowable(err)})"
            showError("Backend unavailable: ${friendlyThrowable(err)}")
        }
    }

    private fun applyAuthenticatedSession(
        auth: AuthResult,
        url: String = settings.backendUrl,
        keepOnboardingOpen: Boolean = false,
    ) {
        authToken = auth.token
        refreshToken = auth.refreshToken
        tokenIssuedAtMs = System.currentTimeMillis()
        userProfile = auth.user
        currentDeviceId = auth.device.deviceId
        myDevices = listOf(auth.device)
        isBackendConnected = true
        isInitialLoading = false
        if (!keepOnboardingOpen) {
            showOnboarding = false
        }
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
        if (!auth.recoveryKey.isNullOrBlank()) {
            currentRecoveryKey = auth.recoveryKey
            recoveryKeyQrPayload =
                "trustdrop://recover?username=${URLEncoder.encode(auth.user.username, "UTF-8")}&key=${URLEncoder.encode(auth.recoveryKey, "UTF-8")}"
            hasRecoveryKeyOnServer = true
            sessionPrefs.saveRecoveryKeyPreview(auth.recoveryKey)
        }
        if (!auth.googleEmail.isNullOrBlank()) {
            linkedGoogleEmail = auth.googleEmail
            sessionPrefs.saveLinkedGoogleEmail(auth.googleEmail)
        }
        if (auth.deletionCancelledOnLogin) {
            val scheduledDate = auth.previousDeletionScheduledFor?.take(10)?.ifBlank { null }
            deletionCancelledPopupInfo = if (scheduledDate != null) {
                "Welcome back! Your account was scheduled for permanent deletion on $scheduledDate. Because you logged in within the 30-day grace period, your deletion request has been terminated and all your data remains intact."
            } else {
                "Welcome back! Because you logged in within the 30-day grace period, your account deletion request has been terminated and all your data remains intact."
            }
        }
        activeTransfers = emptyList()
        transferHistory = emptyList()
        notifications = emptyList()
        contacts = emptyList()
        groups = emptyList()
        scope.launch { refreshAllFromBackend() }
        ensureLanTransportStarted()
        connectWebSocket()
        startPeriodicSyncIfNeeded()
        syncFcmTokenAsync()
        fetchRecoveryStatusAsync()
        appContext?.let {
            TrustDropAppHolder.syncAlwaysReadyService(it, settings.alwaysReadyEnabled, hasSession = true)
        }
    }

    private fun extractJwtUserId(jwt: String?): String? {
        if (jwt.isNullOrBlank()) return null
        return runCatching {
            val parts = jwt.split('.')
            if (parts.size < 2) return@runCatching null
            val payloadJson = String(Base64.decode(parts[1], Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP))
            JSONObject(payloadJson).optString("sub").takeIf { it.isNotBlank() && it != "null" }
        }.getOrNull()
    }

    private fun isJwtExpiringSoon(jwt: String?, bufferMs: Long = 60_000L): Boolean {
        if (jwt.isNullOrBlank()) return true
        return runCatching {
            val parts = jwt.split('.')
            if (parts.size < 2) return@runCatching true
            val payloadJson = String(Base64.decode(parts[1], Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP))
            val expSec = JSONObject(payloadJson).optLong("exp", 0L)
            if (expSec <= 0L) return@runCatching true
            (expSec * 1000L) <= (System.currentTimeMillis() + bufferMs)
        }.getOrDefault(true)
    }

    private fun applyFetchedUserAndRecovery(
        user: UserProfile? = null,
        devices: List<UserDevice>? = null,
        recovery: RecoveryStatusInfo? = null,
        skipDevices: Boolean = false,
    ): Boolean {
        var changed = false
        val url = settings.backendUrl
        if (user != null && user != userProfile) {
            userProfile = user
            sessionPrefs.saveSession(
                serverUrl = url,
                authToken = authToken,
                refreshToken = refreshToken,
                userId = user.userId,
                deviceId = currentDeviceId,
                username = user.username,
                displayName = user.displayName,
                inviteCode = user.inviteCode,
            )
            changed = true
        }
        if (devices != null && !skipDevices && myDevices != devices) {
            myDevices = devices
            changed = true
        }
        if (recovery != null) {
            if (hasRecoveryKeyOnServer != recovery.hasRecoveryKey) {
                hasRecoveryKeyOnServer = recovery.hasRecoveryKey
                changed = true
            }
            if (passkeyCount != recovery.passkeyCount) {
                passkeyCount = recovery.passkeyCount
                sessionPrefs.savePasskeyCount(recovery.passkeyCount)
                changed = true
            }
            if (!recovery.googleEmail.isNullOrBlank() || linkedGoogleEmail != null) {
                if (linkedGoogleEmail != recovery.googleEmail) {
                    linkedGoogleEmail = recovery.googleEmail
                    sessionPrefs.saveLinkedGoogleEmail(recovery.googleEmail)
                    changed = true
                }
            }
        }
        return changed
    }

    private suspend fun reloadAfterRemoteAccountMigration() {
        val url = settings.backendUrl
        val prevUserId = userProfile.userId
        val meRes = runCatching { executeAuthed { tok -> api.getMe(url, tok) } }.getOrNull()
        val recRes = runCatching { executeAuthed { tok -> api.getRecoveryStatus(url, tok) } }.getOrNull()
        if (meRes != null || recRes != null) {
            applyFetchedUserAndRecovery(
                user = meRes?.first,
                devices = meRes?.second,
                recovery = recRes,
                skipDevices = false,
            )
            if (meRes != null && meRes.first.userId != prevUserId) {
                showMessage("Synced account into ${meRes.first.username}")
            }
            reconnectJob?.cancel()
            reconnectJob = null
            refreshAllFromBackend(skipDevices = true, skipProfile = true)
            connectWebSocketAsync(forceReconnect = true)
            persistDashboardSnapshot()
        }
    }

    private suspend fun ensureFreshToken(
        forceRefresh: Boolean = false,
        rejectedToken: String? = null,
    ): String? {
        var accountMigrated = false
        val resolved = tokenRefreshMutex.withLock {
            val current = authToken
            val url = settings.backendUrl
            if (rejectedToken != null && current != rejectedToken && !isJwtExpiringSoon(current, bufferMs = 30_000L)) {
                return@withLock current
            }
            val jwtValid = !isJwtExpiringSoon(current, bufferMs = if (forceRefresh) 90_000L else 60_000L)
            val justRefreshed = rejectedToken == null && tokenIssuedAtMs > 0L && (System.currentTimeMillis() - tokenIssuedAtMs) < 15_000L
            if (jwtValid && (!forceRefresh || justRefreshed)) {
                return@withLock current
            }

            val savedRt = refreshToken
            if (!savedRt.isNullOrBlank()) {
                val refreshed = runCatching { api.refreshTokens(url, savedRt) }.getOrNull()
                if (refreshed != null) {
                    val nextUserId = extractJwtUserId(refreshed.token) ?: userProfile.userId
                    if (nextUserId != userProfile.userId) {
                        accountMigrated = true
                        userProfile = userProfile.copy(userId = nextUserId)
                    }
                    authToken = refreshed.token
                    refreshToken = refreshed.refreshToken
                    tokenIssuedAtMs = System.currentTimeMillis()
                    sessionPrefs.saveSession(
                        serverUrl = url,
                        authToken = refreshed.token,
                        refreshToken = refreshed.refreshToken,
                        userId = nextUserId,
                        deviceId = currentDeviceId,
                        username = userProfile.username,
                        displayName = userProfile.displayName,
                        inviteCode = userProfile.inviteCode,
                    )
                    return@withLock refreshed.token
                }
            }

            if (currentDeviceId.isNotBlank()) {
                val reAuth = runCatching {
                    api.challengeAndVerify(url, currentDeviceId, keyManager::signChallengeNonce)
                }.getOrNull()
                if (reAuth != null) {
                    if (reAuth.user.userId != userProfile.userId) {
                        accountMigrated = true
                    }
                    authToken = reAuth.token
                    refreshToken = reAuth.refreshToken
                    tokenIssuedAtMs = System.currentTimeMillis()
                    userProfile = reAuth.user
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
                    return@withLock reAuth.token
                }
            }

            current
        }
        if (accountMigrated && !resolved.isNullOrBlank()) {
            scope.launch { reloadAfterRemoteAccountMigration() }
        }
        return resolved
    }

    private suspend fun <T> executeAuthed(block: suspend (String) -> T): T {
        val url = settings.backendUrl
        val token = ensureFreshToken(forceRefresh = false)
            ?: throw ApiException(401, "Not signed in — please reconnect")
        return try {
            block(token)
        } catch (err: ApiException) {
            if (err.statusCode == 401) {
                val renewed = ensureFreshToken(forceRefresh = true, rejectedToken = token)
                    ?: throw err
                block(renewed)
            } else {
                throw err
            }
        }
    }

    private suspend fun resumeAuthenticatedSession() {
        resumeMutex.withLock {
            if (isBackendConnected && (System.currentTimeMillis() - lastResumeSuccessAtMs) < 3_000L) {
                isInitialLoading = false
                return
            }
            restoreRealtimePrimaryIfStuckOnVercel()
            var url = settings.backendUrl
            backendStatusText = "Syncing…"
            try {
                val activeToken = if (!isJwtExpiringSoon(authToken, bufferMs = 60_000L)) {
                    authToken
                } else {
                    ensureFreshToken(forceRefresh = false)
                }

                if (!activeToken.isNullOrBlank()) {
                    // Fast parallel boot: run /auth/me, WebSocket, and REST lists concurrently instead of waterfalling
                    coroutineScope {
                        val meDef = async { runCatching { api.getMe(url, activeToken) } }
                        val wsJob = launch { connectWebSocketAsync() }
                        val refreshJob = launch { refreshAllFromBackendReturningError(skipDevices = true, skipProfile = true) }

                        val meRes = meDef.await()
                        meRes.onSuccess { (user, devs) ->
                            applyFetchedUserAndRecovery(user = user, devices = devs, skipDevices = false)
                            if (tokenIssuedAtMs == 0L) tokenIssuedAtMs = System.currentTimeMillis()
                            isBackendConnected = true
                            lastResumeSuccessAtMs = System.currentTimeMillis()
                            backendStatusText = if (wsConnected) "Live connected" else "Connected"
                            isInitialLoading = false
                            startPeriodicSyncIfNeeded()
                            syncFcmTokenAsync()
                            fetchRecoveryStatusAsync()
                            appContext?.let {
                                TrustDropAppHolder.syncAlwaysReadyService(it, settings.alwaysReadyEnabled, hasSession = true)
                            }
                        }.onFailure { firstErr ->
                            val retryToken = if (firstErr is ApiException && firstErr.statusCode == 401) {
                                ensureFreshToken(forceRefresh = true, rejectedToken = activeToken)
                            } else {
                                if ((firstErr !is ApiException || firstErr.statusCode >= 500) &&
                                    tryPromoteBackupServer(allowHttpOnlyServer = true)
                                ) {
                                    url = settings.backendUrl
                                }
                                authToken ?: ensureFreshToken(forceRefresh = true)
                            }
                            if (!retryToken.isNullOrBlank()) {
                                val secondTry = runCatching { api.getMe(url, retryToken) }
                                secondTry.onSuccess { (user, devs) ->
                                    applyFetchedUserAndRecovery(user = user, devices = devs, skipDevices = false)
                                    isBackendConnected = true
                                    lastResumeSuccessAtMs = System.currentTimeMillis()
                                    backendStatusText = "Connected"
                                    isInitialLoading = false
                                    connectWebSocketAsync(forceReconnect = true)
                                    refreshAllFromBackendReturningError(skipDevices = true, skipProfile = false)
                                    syncFcmTokenAsync()
                                    startPeriodicSyncIfNeeded()
                                    appContext?.let {
                                        TrustDropAppHolder.syncAlwaysReadyService(it, settings.alwaysReadyEnabled, hasSession = true)
                                    }
                                }.onFailure { err2 ->
                                    isBackendConnected = false
                                    wsConnected = false
                                    backendStatusText = "Offline"
                                    showError("Could not connect to server: ${friendlyThrowable(err2)}")
                                }
                            } else {
                                isBackendConnected = false
                                wsConnected = false
                                backendStatusText = "Offline"
                                showError("Session expired — please sign in again")
                            }
                        }
                        refreshJob.join()
                        wsJob.join()
                    }
                    persistDashboardSnapshot()
                } else {
                    isBackendConnected = false
                    wsConnected = false
                    backendStatusText = "Offline"
                    showError("Session expired — please sign in again")
                }
            } finally {
                isInitialLoading = false
            }
        }
    }

    private fun startPeriodicSyncIfNeeded() {
        ensureLanTransportStarted()
        if (periodicSyncJob?.isActive == true) return
        periodicSyncJob = scope.launch {
            while (isActive) {
                delay(15_000L)
                if (isBackendConnected && !showOnboarding) {
                    restoreRealtimePrimaryIfStuckOnVercel()
                    val wsAlive = wsConnected && liveWs != null
                    if (wsAlive) {
                        val ageMs = System.currentTimeMillis() - lastWsFrameAtMs
                        if (ageMs >= 20_000L) {
                            runCatching { liveWs?.send("""{"type":"ping"}""") }
                        }
                    } else {
                        connectWebSocketAsync()
                    }
                    refreshAllFromBackend()
                }
            }
        }
    }

    fun onAppResumed() {
        if (showOnboarding) return
        if (authToken.isNullOrBlank() && refreshToken.isNullOrBlank()) return
        ensureLanTransportStarted()
        lanDiscovery.announceBurst()
        scope.launch {
            restoreRealtimePrimaryIfStuckOnVercel()
            if (!isBackendConnected) {
                resumeAuthenticatedSession()
                return@launch
            }
            coroutineScope {
                launch { ensureLiveWsReady() }
                launch { refreshAllFromBackend() }
            }
        }
    }

    fun manualRefresh() {
        if (isRefreshing) return
        isRefreshing = true
        scope.launch {
            try {
                restoreRealtimePrimaryIfStuckOnVercel()
                if (showOnboarding) {
                    showMessage("Create an account first to sync with TrustDrop")
                    return@launch
                }
                if (!isBackendConnected || (authToken.isNullOrBlank() && refreshToken.isNullOrBlank())) {
                    resumeAuthenticatedSession()
                    return@launch
                }
                ensureFreshToken(forceRefresh = false)
                val hadError = coroutineScope {
                    val wsCheck = async { ensureLiveWsReady() }
                    val err = refreshAllFromBackendReturningError()
                    wsCheck.await()
                    err
                }
                if (hadError == null) {
                    showMessage("Synced latest devices & transfers")
                } else {
                    showError(hadError)
                }
            } finally {
                isRefreshing = false
                isInitialLoading = false
            }
        }
    }

    fun setDeviceScopedHistory(enabled: Boolean) {
        if (deviceOnlyHistory != enabled) {
            deviceOnlyHistory = enabled
            if (isBackendConnected) {
                scope.launch { refreshAllFromBackend() }
            }
        }
    }

    suspend fun refreshAllFromBackend(skipDevices: Boolean = false, skipProfile: Boolean = false) {
        refreshAllFromBackendReturningError(skipDevices = skipDevices, skipProfile = skipProfile)
    }

    private suspend fun refreshAllFromBackendReturningError(
        skipDevices: Boolean = false,
        skipProfile: Boolean = false,
    ): String? {
        if (authToken.isNullOrBlank() && refreshToken.isNullOrBlank()) return null
        val url = settings.backendUrl
        val prevUserId = userProfile.userId
        return coroutineScope {
            val meDef = if (skipProfile) null else async { runCatching { executeAuthed { tok -> api.getMe(url, tok) } } }
            val recoveryDef = if (skipProfile) null else async { runCatching { executeAuthed { tok -> api.getRecoveryStatus(url, tok) } } }
            val devicesDef = if (!skipProfile || skipDevices) null else async { runCatching { executeAuthed { tok -> api.getDevices(url, tok) } } }
            val contactsDef = async { runCatching { executeAuthed { tok -> api.getContacts(url, tok) } } }
            val groupsDef = async { runCatching { executeAuthed { tok -> api.getGroups(url, tok) } } }
            val historyDef = async { runCatching { executeAuthed { tok -> api.getHistory(url, tok, scopeDeviceOnly = deviceOnlyHistory) } } }
            val notifsDef = async { runCatching { executeAuthed { tok -> api.getNotifications(url, tok) } } }

            var firstError: String? = null
            var changed = false
            val mePair = meDef?.await()
                ?.onFailure { firstError = firstError ?: friendlyThrowable(it) }
                ?.getOrNull()
            val recoveryInfo = recoveryDef?.await()
                ?.getOrNull()
            if (applyFetchedUserAndRecovery(
                    user = mePair?.first,
                    devices = mePair?.second,
                    recovery = recoveryInfo,
                    skipDevices = skipDevices,
                )
            ) {
                changed = true
            }
            if (mePair != null && mePair.first.userId != prevUserId) {
                connectWebSocket(forceReconnect = true)
            }
            devicesDef?.await()
                ?.onSuccess { nextDevs ->
                    if (myDevices != nextDevs) {
                        myDevices = nextDevs
                        changed = true
                    }
                }
                ?.onFailure { firstError = firstError ?: friendlyThrowable(it) }
            contactsDef.await()
                .onSuccess { nextContacts ->
                    if (contacts != nextContacts) {
                        contacts = nextContacts
                        changed = true
                    }
                }
                .onFailure { firstError = firstError ?: friendlyThrowable(it) }
            groupsDef.await()
                .onSuccess { nextGroups ->
                    if (groups != nextGroups) {
                        groups = nextGroups
                        changed = true
                    }
                }
                .onFailure { firstError = firstError ?: friendlyThrowable(it) }
            historyDef.await()
                .onSuccess { remoteHistory ->
                    val merged = mergeHistoryWithLocalUris(remoteHistory)
                    if (transferHistory != merged) {
                        transferHistory = merged
                        changed = true
                    }
                }
                .onFailure { firstError = firstError ?: friendlyThrowable(it) }
            notifsDef.await()
                .onSuccess { nextNotifs ->
                    if (notifications != nextNotifs) {
                        notifications = nextNotifs
                        changed = true
                    }
                }
                .onFailure { firstError = firstError ?: friendlyThrowable(it) }
            lastSyncCompletedAtMs = System.currentTimeMillis()
            if (changed) {
                persistDashboardSnapshot()
            }
            firstError
        }
    }

    private suspend fun ensureLiveWsReady(): Boolean {
        restoreRealtimePrimaryIfStuckOnVercel()
        if (!isRealtimeServerUrl(settings.backendUrl)) {
            wsConnected = false
            return false
        }
        val freshToken = ensureFreshToken(forceRefresh = false)
        val socket = liveWs
        if (wsConnected && socket != null && (wsTokenUsed == null || !isJwtExpiringSoon(wsTokenUsed))) {
            val ageMs = System.currentTimeMillis() - lastWsFrameAtMs
            if (ageMs < 15_000L) return true
            val waiter = CompletableDeferred<Boolean>()
            pongWaiter = waiter
            val sent = runCatching { socket.send("""{"type":"ping"}""") }.getOrDefault(false)
            val alive = sent && (withTimeoutOrNull(3_000L) { waiter.await() } == true)
            if (pongWaiter === waiter) pongWaiter = null
            if (alive) return true
            wsConnected = false
        } else if (freshToken != null && wsTokenUsed != freshToken) {
            wsConnected = false
        } else if (!wsConnected && socket != null && wsTokenUsed == freshToken) {
            val inflightDeadline = System.currentTimeMillis() + 4_500L
            while (!wsConnected && liveWs === socket && System.currentTimeMillis() < inflightDeadline) {
                delay(100L)
            }
            if (wsConnected && liveWs != null) return true
        }
        connectWebSocketAsync(forceReconnect = true)
        val deadline = System.currentTimeMillis() + 7_000L
        while (!wsConnected && System.currentTimeMillis() < deadline) {
            delay(100L)
        }
        return wsConnected && liveWs != null
    }

    private fun mergeHistoryWithLocalUris(remote: List<TransferHistoryItem>): List<TransferHistoryItem> {
        val persistedUris = sessionPrefs.getHistoryUriMap()
        val existingById = transferHistory.associateBy { it.transferId }
        val mergedRemote = remote.map { item ->
            val cachedUri = existingById[item.transferId]?.localUri ?: persistedUris[item.transferId]
            if (cachedUri != null) item.copy(localUri = cachedUri) else item
        }
        val remoteIds = mergedRemote.map { it.transferId }.toSet()
        val pendingLocalJustNow = transferHistory.filter {
            it.transferId !in remoteIds && it.timestamp == "Just now"
        }
        return pendingLocalJustNow + mergedRemote
    }

    private fun connectWebSocket(forceReconnect: Boolean = false) {
        scope.launch { connectWebSocketAsync(forceReconnect = forceReconnect) }
    }

    private suspend fun connectWebSocketAsync(forceReconnect: Boolean = false) {
        restoreRealtimePrimaryIfStuckOnVercel()
        val url = settings.backendUrl
        if (!isRealtimeServerUrl(url)) {
            wsConnected = false
            return
        }
        if (!forceReconnect && wsConnected && liveWs != null) {
            return
        }
        val token = ensureFreshToken(forceRefresh = false) ?: return
        reconnectJob?.cancel()
        intentionalClose = false
        val previousSocket = liveWs
        wsTokenUsed = token
        val socketRef = arrayOfNulls<WebSocket>(1)
        val nextSocket = api.openWebSocket(
            serverUrl = url,
            token = token,
            onOpen = {
                scope.launch(Dispatchers.Main) {
                    if (socketRef[0] != null && socketRef[0] !== liveWs) return@launch
                    reconnectAttempt = 0
                    wsConnected = true
                    backendStatusText = "Live connected"
                }
            },
            onFrame = { frame ->
                scope.launch(Dispatchers.Main) {
                    if (socketRef[0] != null && socketRef[0] !== liveWs) return@launch
                    handleIncomingWsFrame(frame)
                }
            },
            onClosed = { code, reason ->
                scope.launch(Dispatchers.Main) {
                    if (socketRef[0] != null && socketRef[0] !== liveWs) return@launch
                    liveWs = null
                    wsConnected = false
                    failPendingTransfersOnDisconnect("Connection closed: $reason")
                    if (code == 4001) {
                        isBackendConnected = false
                        showError("Session disconnected: $reason")
                    } else if (code == 4002 && !intentionalClose && isBackendConnected) {
                        scheduleWsReconnect(forceTokenRefresh = true)
                    } else if (!intentionalClose && isBackendConnected) {
                        scheduleWsReconnect()
                    }
                }
            },
            onFailure = { err ->
                Log.w("TrustDropWS", "WebSocket failure: ${err.message}")
                val isAuthRejected = (err as? ApiException)?.statusCode == 401
                scope.launch(Dispatchers.Main) {
                    if (socketRef[0] != null && socketRef[0] !== liveWs) return@launch
                    liveWs = null
                    wsConnected = false
                    failPendingTransfersOnDisconnect(friendlyThrowable(err, "Network connection lost"))
                    if (!intentionalClose && isBackendConnected) {
                        scheduleWsReconnect(forceTokenRefresh = isAuthRejected)
                    }
                }
            },
        )
        socketRef[0] = nextSocket
        liveWs = nextSocket
        runCatching { previousSocket?.close(1000, "Replacing socket") }
    }

    private fun scheduleWsReconnect(forceTokenRefresh: Boolean = false) {
        if (reconnectJob?.isActive == true || !isBackendConnected || (authToken.isNullOrBlank() && refreshToken.isNullOrBlank())) return
        val delaysMs = longArrayOf(1000L, 2000L, 4000L, 8000L, 15000L, 30000L, 60000L)
        val waitMs = if (forceTokenRefresh) 300L else delaysMs[reconnectAttempt.coerceAtMost(delaysMs.lastIndex)]
        reconnectAttempt += 1
        backendStatusText = if (forceTokenRefresh) "Syncing Google session…" else "Reconnecting… (${waitMs / 1000}s)"
        reconnectJob = scope.launch {
            delay(waitMs)
            if (isBackendConnected && !intentionalClose && !wsConnected) {
                ensureFreshToken(
                    forceRefresh = forceTokenRefresh || (System.currentTimeMillis() - tokenIssuedAtMs) > 10 * 60_000L,
                    rejectedToken = if (forceTokenRefresh) authToken else null,
                )
                connectWebSocketAsync(forceReconnect = true)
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
        lastWsFrameAtMs = System.currentTimeMillis()
        when (frame.optString("type")) {
            "pong" -> {
                pongWaiter?.complete(true)
            }
            "session:ready" -> {
                wsConnected = true
                if (System.currentTimeMillis() - lastSyncCompletedAtMs > 3_500L) {
                    scope.launch { refreshAllFromBackend() }
                }
            }
            "presence:update" -> {
                val uId = frame.optString("userId")
                val dId = frame.optString("deviceId")
                val online = frame.optBoolean("isOnline", false)
                var knownDevice = false
                if (uId == userProfile.userId) {
                    myDevices = myDevices.map { d ->
                        if (d.deviceId == dId) {
                            knownDevice = true
                            d.copy(isOnline = online, lastSeen = if (online) "Online" else "Offline")
                        } else d
                    }
                }
                contacts = contacts.map { c ->
                    if (c.userId != uId) c
                    else {
                        val updatedDevs = c.devices.map { d ->
                            if (d.deviceId == dId) {
                                knownDevice = true
                                d.copy(isOnline = online, lastSeen = if (online) "Online" else "Offline")
                            } else d
                        }
                        if (updatedDevs.any { it.deviceId == dId }) {
                            c.copy(devices = updatedDevs)
                        } else {
                            c
                        }
                    }
                }
                groups = groups.map { g ->
                    if (g.members.none { it.userId == uId }) g
                    else g.copy(
                        members = g.members.map { m ->
                            if (m.userId == uId) m.copy(isOnline = online) else m
                        },
                    )
                }
                if (!knownDevice && dId.isNotBlank()) {
                    scope.launch { refreshAllFromBackend() }
                }
            }
            "contact:request", "contact:accepted", "contact:rejected", "contact:removed", "profile:updated", "device:updated" -> {
                if (frame.optString("type") == "profile:updated") {
                    val linkedEmail = frame.optString("googleEmail").takeIf { it.isNotBlank() && it != "null" }
                    if (linkedEmail != null) {
                        linkedGoogleEmail = linkedEmail
                        sessionPrefs.saveLinkedGoogleEmail(linkedEmail)
                    }
                }
                scope.launch { refreshAllFromBackend() }
                if (frame.optString("type") == "contact:request") {
                    val u = frame.optJSONObject("fromUser")?.optString("username").orEmpty()
                    showMessage("New trust request from $u")
                } else if (frame.optString("type") == "contact:accepted") {
                    val u = frame.optString("username")
                    showMessage("$u accepted your trust request")
                }
            }
            "session:migrated" -> {
                val targetHandle = frame.optString("username").takeIf { it.isNotBlank() }
                val googleMail = frame.optString("googleEmail").takeIf { it.isNotBlank() && it != "null" }
                if (googleMail != null) {
                    linkedGoogleEmail = googleMail
                    sessionPrefs.saveLinkedGoogleEmail(googleMail)
                }
                showMessage(
                    if (targetHandle != null) "Synced device into $targetHandle via Google" else "Account synced with Google",
                )
                scope.launch {
                    val tok = ensureFreshToken(forceRefresh = true, rejectedToken = authToken)
                    if (!tok.isNullOrBlank()) {
                        reloadAfterRemoteAccountMigration()
                    }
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
                val quickToken = payload.optString("quickToken")
                val path = runCatching { TransferPath.valueOf(payload.optString("transferPath")) }
                    .getOrDefault(TransferPath.TURN_RELAY)
                val autoHint = frame.optBoolean("autoAcceptHint", false)

                registerIncomingOffer(
                    transferId = transferId,
                    fromUserId = fromUserId,
                    fromUsername = fromUsername,
                    fromDisplay = fromDisplay,
                    fromDeviceId = fromDeviceId,
                    fromDeviceName = fromDeviceName,
                    fileName = fileName,
                    sizeBytes = sizeBytes,
                    shaExpected = shaExpected,
                    quickToken = quickToken,
                    path = path,
                    autoHint = autoHint,
                )
            }
            "transfer:push-waking" -> {
                val txId = frame.optString("transferId")
                activeTransfers = activeTransfers.map { tx ->
                    if (tx.transferId != txId) tx
                    else tx.copy(etaLabel = "Waking peer via Push…", speedLabel = "FCM Wake")
                }
            }
            "transfer:accept" -> {
                val txId = frame.optString("transferId")
                val payload = frame.optJSONObject("payload")
                val ipsArr = payload?.optJSONArray("lanIps")
                val lanIps = buildList {
                    if (ipsArr != null) {
                        for (i in 0 until ipsArr.length()) {
                            val ip = ipsArr.optString(i).trim()
                            if (ip.isNotBlank()) add(ip)
                        }
                    }
                }
                val lanPort = payload?.optInt("lanPort", 0) ?: 0
                val lanToken = payload?.optString("lanToken")?.takeIf { it.isNotBlank() }
                outgoingAcceptWaiters[txId]?.complete(
                    AcceptSignal(
                        outcome = OfferOutcome.ACCEPTED,
                        lanIps = lanIps,
                        lanPort = lanPort,
                        lanToken = lanToken,
                    ),
                )
            }
            "transfer:reject" -> {
                val txId = frame.optString("transferId")
                outgoingAcceptWaiters[txId]?.complete(AcceptSignal(OfferOutcome.REJECTED))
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
                        waiter.complete(AcceptSignal(OfferOutcome.PEER_OFFLINE))
                    } else {
                        sendJobs.remove(txId)?.cancel()
                        lanServer.unregisterTransferToken(txId)
                        incomingStates.remove(txId)?.let { closeQuietly(it.webRtcTransport) }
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
            "transfer:key-exchange" -> {
                val txId = frame.optString("transferId")
                val fromDevId = frame.optString("fromDeviceId")
                val payload = frame.optJSONObject("payload") ?: return
                val remotePub = payload.optString("ecdhPubB64")
                val saltB64 = payload.optString("saltB64")
                if (txId.isBlank() || remotePub.isBlank() || saltB64.isBlank()) return
                var pair = e2eeLocalPairs[txId]
                if (pair == null) {
                    val kp = E2eeRelayCrypto.generateEphemeral()
                    pair = kp to saltB64
                    e2eeLocalPairs[txId] = pair
                    if (fromDevId.isNotBlank()) {
                        sendWsRelay(
                            type = "transfer:key-exchange",
                            targetDeviceId = fromDevId,
                            transferId = txId,
                            payload = JSONObject()
                                .put("ecdhPubB64", kp.publicKeyRawB64)
                                .put("saltB64", saltB64),
                        )
                    }
                }
                runCatching {
                    E2eeRelayCrypto.deriveAesKey(pair.first.privateKey, remotePub, saltB64)
                }.onSuccess { aesKey ->
                    e2eeRelayKeys[txId] = aesKey
                }
            }
            "transfer:chunk" -> {
                val txId = frame.optString("transferId")
                val state = incomingStates[txId] ?: return
                val payload = frame.optJSONObject("payload") ?: return
                val index = payload.optInt("index", -1)
                val totalChunks = payload.optInt("totalChunks", 1)
                val cipherB64 = payload.optString("cipherB64")
                val ivB64 = payload.optString("ivB64")
                val dataB64 = payload.optString("dataB64")
                if (index < 0) return

                val bytes = if (cipherB64.isNotEmpty() && ivB64.isNotEmpty()) {
                    val aesKey = e2eeRelayKeys[txId] ?: return
                    val authTagB64 = payload.optString("authTagB64").takeIf { it.isNotBlank() }
                    runCatching { E2eeRelayCrypto.decryptChunk(aesKey, cipherB64, ivB64, authTagB64) }.getOrNull() ?: return
                } else if (dataB64.isEmpty()) {
                    ByteArray(0)
                } else {
                    runCatching { Base64.decode(dataB64, Base64.DEFAULT) }.getOrNull() ?: return
                }
                state.totalChunks = totalChunks
                val chunkOffset = payload.optLong("offset", index.toLong() * 32L * 1024L)
                val isNewChunk = state.receivedChunkIndices.add(index)
                if (isNewChunk) {
                    state.receivedChunkSizes[index] = bytes.size
                    state.receivedBytes += bytes.size
                }
                val totalReceivedSnapshot = state.receivedBytes
                val chunkCountSnapshot = state.receivedChunkIndices.size
                val progress = if (state.totalBytes > 0) {
                    (totalReceivedSnapshot.toFloat() / state.totalBytes).coerceIn(0f, 1f)
                } else {
                    (chunkCountSnapshot.toFloat() / totalChunks.coerceAtLeast(1)).coerceIn(0f, 1f)
                }
                val elapsedSec = ((System.currentTimeMillis() - state.startedAtMs) / 1000.0).coerceAtLeast(0.05)
                val bps = totalReceivedSnapshot / elapsedSec
                val remBytes = (state.totalBytes - totalReceivedSnapshot).coerceAtLeast(0L)

                activeTransfers = activeTransfers.map { tx ->
                    if (tx.transferId != txId) tx
                    else tx.copy(
                        progress = progress,
                        transferredBytes = totalReceivedSnapshot.coerceAtMost(state.totalBytes),
                        speedLabel = formatSpeed(bps),
                        etaLabel = formatEta(remBytes, bps),
                    )
                }
                syncTransferNotification()

                scope.launch(Dispatchers.IO) {
                    state.wsWriteMutex.withLock {
                        if (isNewChunk) {
                            val storage = state.driveStorage
                            val partFile = state.tempFile
                            if (storage != null && (bytes.isNotEmpty() || state.totalBytes == 0L)) {
                                runCatching { storage.writeWholeWsChunk(index, chunkOffset, bytes) }
                                    .onFailure { err -> Log.e("TrustDropTx", "Failed writing chunk $index for $txId", err) }
                            } else if (partFile != null && bytes.isNotEmpty()) {
                                synchronized(state.chunkWriteLock) {
                                    runCatching {
                                        RandomAccessFile(partFile, "rw").use { raf ->
                                            raf.seek(chunkOffset)
                                            raf.write(bytes)
                                        }
                                    }.onFailure { err ->
                                        Log.e("TrustDropTx", "Failed writing chunk $index for $txId", err)
                                    }
                                }
                            }
                        }

                        var nextContig = state.lastWsContiguousChunk
                        while (nextContig + 1 < totalChunks && state.receivedChunkIndices.contains(nextContig + 1)) {
                            nextContig += 1
                            state.lastWsContiguousChunk = nextContig
                            val nextSize = state.receivedChunkSizes[nextContig] ?: 0
                            state.lastWsAckedBytes = (state.lastWsAckedBytes + nextSize.toLong()).coerceAtMost(state.totalBytes)
                        }
                        if (nextContig > state.lastWsAckedChunk) {
                            val chunksDelta = nextContig - state.lastWsAckedChunk
                            val storageContigBytes = state.driveStorage?.contiguousCompletedOffset()?.takeIf { it > 0L }
                            val ackedTotalBytes = storageContigBytes ?: state.lastWsAckedBytes
                            val isFinalChunk = totalChunks > 0 && nextContig >= totalChunks - 1
                            val approxBytesDelta = chunksDelta.toLong() * (bytes.size.coerceAtLeast(1).toLong())
                            if (chunksDelta >= DriveConstants.FLOW_CONTROL_ACK_EVERY_CHUNKS ||
                                approxBytesDelta >= DriveConstants.FLOW_CONTROL_ACK_EVERY_BYTES ||
                                isFinalChunk
                            ) {
                                state.driveStorage?.flushForAck()
                                state.lastWsAckedChunk = nextContig
                                sendWsRelay(
                                    type = "transfer:chunk-ack",
                                    targetDeviceId = state.senderDeviceId,
                                    transferId = txId,
                                    payload = JSONObject()
                                        .put("index", nextContig)
                                        .put("chunkIndex", nextContig)
                                        .put("totalBytesAcked", ackedTotalBytes),
                                )
                            }
                        }
                    }
                }
            }
            "transfer:chunk-ack", "transfer:ack" -> {
                val txId = frame.optString("transferId")
                val payload = frame.optJSONObject("payload") ?: return
                val chunkIdx = maxOf(payload.optInt("chunkIndex", -1), payload.optInt("index", -1))
                val totalAckedBytes = payload.optLong("totalBytesAcked", -1L)
                val wsFlow = outgoingWsFlow[txId]
                val displayBytes = if (wsFlow != null) {
                    wsFlow.onAck(chunkIdx, totalAckedBytes)
                } else if (totalAckedBytes > 0L) {
                    totalAckedBytes
                } else null
                if (displayBytes != null && displayBytes >= 0L) {
                    val now = System.currentTimeMillis()
                    activeTransfers = activeTransfers.map { tx ->
                        if (tx.transferId != txId) tx
                        else {
                            val bounded = displayBytes.coerceAtMost(tx.totalBytes)
                            val prog = if (tx.totalBytes > 0L) (bounded.toFloat() / tx.totalBytes.toFloat()).coerceIn(0f, 1f) else 1f
                            val elapsedSec = if (wsFlow != null) ((now - wsFlow.startedAtMs) / 1000.0).coerceAtLeast(0.05) else 0.05
                            val bps = if (wsFlow != null) bounded / elapsedSec else 0.0
                            val remBytes = (tx.totalBytes - bounded).coerceAtLeast(0L)
                            if (wsFlow != null) {
                                tx.copy(
                                    progress = prog,
                                    transferredBytes = bounded,
                                    speedLabel = formatSpeed(bps),
                                    etaLabel = formatEta(remBytes, bps),
                                )
                            } else {
                                tx.copy(progress = prog, transferredBytes = bounded)
                            }
                        }
                    }
                    syncTransferNotification()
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
            "rtc:sdp-offer" -> {
                val txId = frame.optString("transferId")
                val state = incomingStates[txId] ?: return
                val payload = frame.optJSONObject("payload") ?: return
                val sdp = payload.optString("sdp")
                val ctx = appContext ?: return
                if (sdp.isBlank()) return
                val rtc = state.webRtcTransport ?: runCatching {
                    WebRtcP2PTransport(
                        appContext = ctx,
                        transferId = txId,
                        targetDeviceId = state.senderDeviceId,
                        iceServerSpecs = cachedIceServers,
                        sendSignaling = { sigType, destId, transferIdArg, sigPayload ->
                            sendWsRelay(sigType, destId, transferIdArg, sigPayload)
                        },
                    )
                }.getOrNull()?.also { state.webRtcTransport = it } ?: return

                scope.launch {
                    val ice = fetchIceServersCached()
                    if (cachedIceServers.isEmpty() && ice.isNotEmpty()) {
                        cachedIceServers = ice
                    }
                    val answered = rtc.handleRemoteOfferAndSendAnswer(sdp)
                    if (answered && rtc.awaitChannelOpen(18_000L)) {
                        if (state.lanConnected.compareAndSet(false, true)) {
                            lanServer.unregisterTransferToken(state.transferId)
                            state.effectivePath = TransferPath.WEBRTC_P2P
                            runDriveSessionOnChannel(state, rtc)
                        } else {
                            closeQuietly(rtc)
                        }
                    }
                }
            }
            "rtc:sdp-answer" -> {
                val txId = frame.optString("transferId")
                val sdp = frame.optJSONObject("payload")?.optString("sdp").orEmpty()
                if (txId.isNotBlank() && sdp.isNotBlank()) {
                    scope.launch { outgoingWebRtc[txId]?.handleRemoteAnswer(sdp) }
                }
            }
            "rtc:ice-candidate" -> {
                val txId = frame.optString("transferId")
                val payload = frame.optJSONObject("payload") ?: return
                val candidate = payload.optString("candidate")
                val sdpMid = payload.optString("sdpMid")
                val sdpMLineIndex = payload.optInt("sdpMLineIndex", 0)
                if (txId.isNotBlank() && candidate.isNotBlank()) {
                    val transport = outgoingWebRtc[txId] ?: incomingStates[txId]?.webRtcTransport
                    transport?.addRemoteIceCandidate(candidate, sdpMid, sdpMLineIndex)
                }
            }
            "transfer:cancel" -> {
                val txId = frame.optString("transferId")
                lanServer.unregisterTransferToken(txId)
                val removed = incomingStates.remove(txId)
                closeQuietly(removed?.webRtcTransport)
                removed?.driveStorage?.clearAllArtifacts()
                closeQuietly(outgoingWebRtc.remove(txId))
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
                val state = incomingStates[txId]
                if (state != null && !state.lanConnected.get()) {
                    incomingStates.remove(txId)
                    lanServer.unregisterTransferToken(txId)
                    scope.launch { finalizeReceivedFile(state) }
                }
            }
            "error" -> {
                val txId = frame.optString("transferId").ifBlank {
                    if (outgoingAcceptWaiters.size == 1) outgoingAcceptWaiters.keys.firstOrNull().orEmpty() else ""
                }
                val code = frame.optString("code")
                val msg = frame.optString("message").ifBlank { code.ifBlank { "Transfer error" } }
                if (txId.isNotBlank()) {
                    val waiter = outgoingAcceptWaiters[txId]
                    if (waiter != null) {
                        outgoingFailReasons[txId] = friendlyErrorText(msg)
                        waiter.complete(AcceptSignal(OfferOutcome.FAILED))
                        return
                    } else if (activeTransfers.any { it.transferId == txId }) {
                        val existing = incomingStates[txId]
                        if (existing == null || !existing.lanConnected.get()) {
                            sendJobs.remove(txId)?.cancel()
                            lanServer.unregisterTransferToken(txId)
                            incomingStates.remove(txId)?.let { closeQuietly(it.webRtcTransport) }
                            failActiveTransfer(txId, msg, "Transfer failed")
                            return
                        }
                    }
                }
                showError(msg)
            }
        }
    }

    private fun closeQuietly(resource: Closeable?) {
        runCatching { resource?.close() }
    }

    private fun ensureLanTransportStarted() {
        val port = runCatching { lanServer.ensureStarted() }.getOrDefault(0)
        if (port > 0 && currentDeviceId.isNotBlank()) {
            lanDiscovery.start(
                deviceIdProvider = { currentDeviceId },
                userIdProvider = { userProfile.userId },
                deviceNameProvider = {
                    myDevices.firstOrNull { it.isCurrentDevice }?.name ?: "TrustDrop Device"
                },
                httpPortProvider = { lanServer.localPort },
            )
        }
    }

    private fun stopLanTransport() {
        runCatching { lanDiscovery.close() }
        runCatching { lanServer.close() }
    }

    private fun buildLanReceiverSession(txId: String): LanReceiverSession? {
        val state = incomingStates[txId] ?: return null
        val storage = state.driveStorage ?: return null
        val token = state.lanToken.ifBlank { return null }
        return LanReceiverSession(
            transferId = state.transferId,
            expectedToken = token,
            expectedHash = state.expectedHash,
            totalBytes = state.totalBytes,
            storage = storage,
            autoVerifySha256 = settings.autoVerifySha256,
            onConnected = { offset ->
                state.lanConnected.set(true)
                closeQuietly(state.webRtcTransport)
                state.effectivePath = TransferPath.LAN_DIRECT
                withContext(Dispatchers.Main) {
                    activeTransfers = activeTransfers.map { tx ->
                        if (tx.transferId != state.transferId) tx
                        else tx.copy(
                            path = TransferPath.LAN_DIRECT,
                            transferredBytes = offset.coerceAtMost(state.totalBytes),
                            progress = if (state.totalBytes > 0L) (offset.toFloat() / state.totalBytes).coerceIn(0f, 1f) else 0f,
                            speedLabel = "LAN HTTP",
                            etaLabel = if (offset > 0L) "Resuming…" else "Streaming",
                        )
                    }
                    syncTransferNotification(force = true)
                }
            },
            onProgress = { doneBytes, totalBytes ->
                state.receivedBytes = doneBytes
                val elapsedSec = ((System.currentTimeMillis() - state.startedAtMs) / 1000.0).coerceAtLeast(0.05)
                val bps = doneBytes / elapsedSec
                val progress = if (totalBytes > 0L) (doneBytes.toFloat() / totalBytes).coerceIn(0f, 1f) else 1f
                val remBytes = (totalBytes - doneBytes).coerceAtLeast(0L)
                activeTransfers = activeTransfers.map { tx ->
                    if (tx.transferId != state.transferId) tx
                    else tx.copy(
                        progress = progress,
                        transferredBytes = doneBytes.coerceAtMost(totalBytes),
                        speedLabel = formatSpeed(bps),
                        etaLabel = formatEta(remBytes, bps),
                    )
                }
                syncTransferNotification()
            },
            isCancelled = {
                val cur = activeTransfers.firstOrNull { it.transferId == state.transferId }
                cur == null || cur.state == TransferState.CANCELLED || !incomingStates.containsKey(state.transferId)
            },
            isPaused = {
                activeTransfers.firstOrNull { it.transferId == state.transferId }?.state == TransferState.PAUSED
            },
            onFinalizeAndVerify = {
                incomingStates.remove(state.transferId)
                withContext(Dispatchers.Main) {
                    finalizeReceivedFileAndReport(state)
                }
            },
            onCancelledBySender = {
                incomingStates.remove(state.transferId)
                state.driveStorage?.clearAllArtifacts()
                withContext(Dispatchers.Main) {
                    activeTransfers = activeTransfers.filterNot { it.transferId == state.transferId }
                    syncTransferNotification(force = true)
                }
            },
        )
    }

    private suspend fun runDriveSessionOnChannel(
        state: IncomingSessionState,
        channel: DriveChannel,
    ) {
        val storage = state.driveStorage ?: run {
            closeQuietly(channel)
            return
        }
        val pathLabel = if (channel.path == TransferPath.LAN_DIRECT) "LAN Direct" else "P2P Direct"
        try {
            val outcome = DriveSessionDriver.runReceiver(
                channel = channel,
                txId = state.transferId,
                storage = storage,
                isCancelled = {
                    val cur = activeTransfers.firstOrNull { it.transferId == state.transferId }
                    cur == null || cur.state == TransferState.CANCELLED
                },
                onConnected = { resumedBytes ->
                    withContext(Dispatchers.Main) {
                        activeTransfers = activeTransfers.map { tx ->
                            if (tx.transferId != state.transferId) tx
                            else tx.copy(
                                path = channel.path,
                                transferredBytes = resumedBytes.coerceAtMost(state.totalBytes),
                                progress = if (state.totalBytes > 0L) (resumedBytes.toFloat() / state.totalBytes).coerceIn(0f, 1f) else 0f,
                                speedLabel = pathLabel,
                                etaLabel = if (resumedBytes > 0L) "Resuming…" else "Streaming",
                            )
                        }
                        syncTransferNotification(force = true)
                    }
                },
                onRemotePaused = { paused ->
                    withContext(Dispatchers.Main) {
                        activeTransfers = activeTransfers.map { tx ->
                            if (tx.transferId != state.transferId) tx
                            else tx.copy(
                                state = if (paused) TransferState.PAUSED else TransferState.TRANSFERRING,
                                speedLabel = if (paused) "0.0 MB/s" else pathLabel,
                                etaLabel = if (paused) "Paused" else "Resuming…",
                            )
                        }
                        syncTransferNotification(force = true)
                    }
                },
                onProgress = { doneBytes, totalBytes ->
                    state.receivedBytes = doneBytes
                    val now = System.currentTimeMillis()
                    val elapsedSec = ((now - state.startedAtMs) / 1000.0).coerceAtLeast(0.05)
                    val bps = doneBytes / elapsedSec
                    val progress = if (totalBytes > 0L) (doneBytes.toFloat() / totalBytes).coerceIn(0f, 1f) else 1f
                    val remBytes = (totalBytes - doneBytes).coerceAtLeast(0L)
                    withContext(Dispatchers.Main) {
                        activeTransfers = activeTransfers.map { tx ->
                            if (tx.transferId != state.transferId) tx
                            else tx.copy(
                                progress = progress,
                                transferredBytes = doneBytes.coerceAtMost(totalBytes),
                                speedLabel = formatSpeed(bps),
                                etaLabel = formatEta(remBytes, bps),
                            )
                        }
                        syncTransferNotification()
                    }
                },
                onFinalizeAndVerify = {
                    incomingStates.remove(state.transferId)
                    withContext(Dispatchers.Main) {
                        finalizeReceivedFileAndReport(state)
                    }
                },
            )
            when (outcome) {
                is DriveSendOutcome.Completed -> Unit
                DriveSendOutcome.Cancelled -> {
                    incomingStates.remove(state.transferId)
                    storage.clearAllArtifacts()
                }
                is DriveSendOutcome.Failed -> {
                    storage.flushAndClose()
                    if (!state.finalized.get() && incomingStates.remove(state.transferId) != null) {
                        withContext(Dispatchers.Main) {
                            failActiveTransfer(state.transferId, "${outcome.reason} (partial saved for resume)", "Transfer interrupted")
                        }
                    }
                }
            }
        } finally {
            closeQuietly(channel)
            if (state.webRtcTransport === channel) {
                state.webRtcTransport = null
            }
        }
    }

    private fun beginReceivingSession(state: IncomingSessionState) {
        appContext?.let { TrustDropNotifications.cancelIncomingTransferNotification(it) }
        val resumedBytes = state.driveStorage?.initialCompletedBytes() ?: 0L
        val initialProg = if (state.totalBytes > 0L) (resumedBytes.toFloat() / state.totalBytes).coerceIn(0f, 1f) else 0f
        val tx = ActiveTransfer(
            transferId = state.transferId,
            fileName = state.fileName,
            fileSizeLabel = formatHumanBytes(state.totalBytes),
            totalBytes = state.totalBytes,
            transferredBytes = resumedBytes,
            progress = initialProg,
            speedLabel = "Connecting…",
            etaLabel = if (resumedBytes > 0L) "Resuming…" else "Starting",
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

        val lanToken = UUID.randomUUID().toString().replace("-", "")
        state.lanToken = lanToken
        scope.launch {
            fetchIceServersCached()
            val lanPort = withContext(Dispatchers.IO) {
                runCatching { lanServer.ensureStarted() }.getOrDefault(0)
            }
            val lanIps = if (lanPort > 0) LocalSendLanNetwork.collectLocalLanIpv4s() else emptyList()
            if (lanPort > 0 && lanIps.isNotEmpty()) {
                lanServer.registerTransferToken(state.transferId, lanToken)
                lanDiscovery.announceBurst()
            }
            val acceptPayload = JSONObject().apply {
                if (lanPort > 0 && lanIps.isNotEmpty()) {
                    put("lanIps", JSONArray(lanIps))
                    put("lanPort", lanPort)
                    put("lanToken", lanToken)
                }
                put("p2pEngine", LocalSendLanConstants.PROTO_VERSION)
            }
            sendWsRelay(
                type = "transfer:accept",
                targetDeviceId = state.senderDeviceId,
                transferId = state.transferId,
                payload = acceptPayload,
            )
        }
    }

    private suspend fun finalizeReceivedFile(state: IncomingSessionState) {
        finalizeReceivedFileAndReport(state)
    }

    private suspend fun finalizeReceivedFileAndReport(state: IncomingSessionState): DriveFinalizationResult {
        if (!state.finalized.compareAndSet(false, true)) {
            return DriveFinalizationResult(sha256Verified = true, savedToLabel = "Downloads/TrustDrop/${state.fileName}")
        }
        state.wsWriteMutex.withLock {
            state.driveStorage?.flushAndClose()
        }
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
        if (state.totalChunks > 0 && state.receivedChunkIndices.size < state.totalChunks && !state.lanConnected.get()) {
            val waitDeadline = System.currentTimeMillis() + 2_500L
            while (state.receivedChunkIndices.size < state.totalChunks && System.currentTimeMillis() < waitDeadline) {
                delay(40L)
            }
        }
        val partFile = state.tempFile
        val lockObj = state.driveStorage?.writeLock ?: state.chunkWriteLock
        val actualHash = withContext(Dispatchers.IO) {
            synchronized(lockObj) {
                if (partFile == null || !partFile.exists()) {
                    return@synchronized sha256Prefixed(ByteArray(0))
                }
                val digest = MessageDigest.getInstance("SHA-256")
                val buf = ByteArray(64 * 1024)
                FileInputStream(partFile).use { fis ->
                    while (true) {
                        val n = fis.read(buf)
                        if (n <= 0) break
                        digest.update(buf, 0, n)
                    }
                }
                "sha256:" + digest.digest().joinToString("") { "%02x".format(it) }
            }
        }
        val expectedNorm = state.expectedHash.trim().lowercase()
        val verified = if (settings.autoVerifySha256 && expectedNorm.isNotBlank() && expectedNorm != "sha256:pending") {
            actualHash == expectedNorm
        } else {
            true
        }
        delay(120L)

        val savedSize = withContext(Dispatchers.IO) {
            partFile?.length() ?: state.receivedBytes
        }
        val savedInfo = saveReceivedPartFile(state.fileName, partFile, lockObj)
        withContext(Dispatchers.IO) {
            state.driveStorage?.clearAllArtifacts()
            runCatching { partFile?.delete() }
        }
        if (!savedInfo?.contentUri.isNullOrBlank()) {
            sessionPrefs.saveHistoryUri(state.transferId, savedInfo!!.contentUri!!)
        }
        activeTransfers = activeTransfers.filterNot { it.transferId == state.transferId }
        syncTransferNotification(force = true)
        val item = TransferHistoryItem(
            transferId = state.transferId,
            fileName = state.fileName,
            fileSizeLabel = formatHumanBytes(savedSize),
            direction = TransferDirection.RECEIVING,
            peerName = state.senderName,
            deviceName = state.senderDeviceName,
            path = state.effectivePath,
            state = if (verified) TransferState.COMPLETED else TransferState.FAILED,
            sha256Verified = verified,
            timestamp = "Just now",
            localUri = savedInfo?.contentUri,
        )
        transferHistory = listOf(item) + transferHistory
        val summaryMsg = if (verified) {
            "Received ${state.fileName} (${savedInfo?.locationLabel ?: "verified SHA-256"})"
        } else {
            "Checksum mismatch on ${state.fileName}"
        }
        if (verified) showMessage(summaryMsg) else showError(summaryMsg)
        recordInAppNotification(
            kind = if (verified) NotificationKind.TRANSFER_DONE else NotificationKind.DEVICE_ALERT,
            title = if (verified) "File received · ${state.fileName}" else "Verification failed · ${state.fileName}",
            body = if (verified) {
                "From ${state.senderName} (${state.senderDeviceName}) · Saved ${savedInfo?.locationLabel ?: "securely"}"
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
        scope.launch {
            delay(450L)
            refreshAllFromBackend()
        }
        return DriveFinalizationResult(
            sha256Verified = verified,
            savedToLabel = savedInfo?.locationLabel ?: "Downloads/TrustDrop/${state.fileName}",
        )
    }

    private fun inferMimeType(fileName: String): String {
        val ext = fileName.substringAfterLast('.', "").lowercase()
        if (ext.isBlank()) return "application/octet-stream"
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
    }

    private suspend fun saveReceivedPartFile(
        fileName: String,
        partFile: File?,
        writeLock: Any,
    ): SavedFileInfo? = withContext(Dispatchers.IO) {
        val ctx = appContext ?: return@withContext null
        val mime = inferMimeType(fileName)
        val treeUriStr = settings.saveTreeUri
        val relPath = sanitizeRelativeSavePath(settings.saveRelativePath)
        runCatching {
            synchronized(writeLock) {
                if (!treeUriStr.isNullOrBlank()) {
                    val savedCustom = runCatching {
                        val treeUri = Uri.parse(treeUriStr)
                        val docId = DocumentsContract.getTreeDocumentId(treeUri)
                        val parentDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                        val createdUri = DocumentsContract.createDocument(ctx.contentResolver, parentDocUri, mime, fileName)
                        if (createdUri != null) {
                            ctx.contentResolver.openOutputStream(createdUri)?.use { out ->
                                if (partFile != null && partFile.exists()) {
                                    FileInputStream(partFile).use { input -> input.copyTo(out) }
                                }
                            }
                            val folderLabel = settings.saveTreeLabel.ifBlank { "Custom Folder" }
                            SavedFileInfo("$folderLabel/$fileName", createdUri.toString())
                        } else {
                            null
                        }
                    }.getOrNull()
                    if (savedCustom != null) return@runCatching savedCustom
                }

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val isDocuments = relPath.startsWith(Environment.DIRECTORY_DOCUMENTS, ignoreCase = true)
                    val collection = if (isDocuments) {
                        MediaStore.Files.getContentUri("external")
                    } else {
                        MediaStore.Downloads.EXTERNAL_CONTENT_URI
                    }
                    val values = ContentValues().apply {
                        put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                        put(MediaStore.MediaColumns.MIME_TYPE, mime)
                        put(MediaStore.MediaColumns.RELATIVE_PATH, relPath)
                    }
                    val uri = ctx.contentResolver.insert(collection, values)
                    if (uri != null) {
                        ctx.contentResolver.openOutputStream(uri)?.use { out ->
                            if (partFile != null && partFile.exists()) {
                                FileInputStream(partFile).use { input -> input.copyTo(out) }
                            }
                        }
                        return@runCatching SavedFileInfo("$relPath/$fileName", uri.toString())
                    }
                }
                val dir = File(ctx.filesDir, relPath.replace('/', '_')).apply { mkdirs() }
                val outFile = File(dir, fileName)
                if (partFile != null && partFile.exists()) {
                    FileInputStream(partFile).use { input ->
                        outFile.outputStream().use { out -> input.copyTo(out) }
                    }
                } else {
                    outFile.writeBytes(ByteArray(0))
                }
                val providerUri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", outFile)
                return@runCatching SavedFileInfo("$relPath/$fileName", providerUri.toString())
            }
        }.getOrNull()
    }

    fun openHistoryFile(item: TransferHistoryItem) {
        val ctx = appContext
        if (ctx == null) {
            showError("Unable to open file in this environment")
            return
        }
        scope.launch {
            val resolvedUri = withContext(Dispatchers.IO) { resolveHistoryUri(ctx, item) }
            if (resolvedUri == null) {
                showError("Saved file copy not found on this device (${item.fileName})")
                return@launch
            }
            val mime = ctx.contentResolver.getType(resolvedUri)?.takeIf { it.isNotBlank() }
                ?: inferMimeType(item.fileName)
            val viewIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(resolvedUri, mime)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val opened = runCatching {
                ctx.startActivity(viewIntent)
                true
            }.getOrElse {
                val genericIntent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(resolvedUri, "*/*")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                runCatching {
                    ctx.startActivity(
                        Intent.createChooser(genericIntent, "Open ${item.fileName}")
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    )
                    true
                }.getOrDefault(false)
            }
            if (!opened) {
                showError("No installed app can open ${item.fileName}")
            }
        }
    }

    private fun resolveHistoryUri(ctx: Context, item: TransferHistoryItem): Uri? {
        val persistedMap = sessionPrefs.getHistoryUriMap()
        val candidateStr = item.localUri ?: persistedMap[item.transferId]
        if (!candidateStr.isNullOrBlank()) {
            val uri = Uri.parse(candidateStr)
            val readable = runCatching {
                ctx.contentResolver.openInputStream(uri)?.use { true } ?: false
            }.getOrDefault(false)
            if (readable) return uri
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val activeRel = sanitizeRelativeSavePath(settings.saveRelativePath)
            val urisToQuery = listOf(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                MediaStore.Files.getContentUri("external"),
            )
            urisToQuery.forEach { collection ->
                runCatching {
                    ctx.contentResolver.query(
                        collection,
                        arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.RELATIVE_PATH),
                        "${MediaStore.MediaColumns.DISPLAY_NAME} = ?",
                        arrayOf(item.fileName),
                        "${MediaStore.MediaColumns.DATE_MODIFIED} DESC",
                    )?.use { cursor ->
                        val idCol = cursor.getColumnIndex(MediaStore.MediaColumns._ID)
                        val pathCol = cursor.getColumnIndex(MediaStore.MediaColumns.RELATIVE_PATH)
                        var fallbackId: Long? = null
                        while (cursor.moveToNext()) {
                            if (idCol < 0) continue
                            val id = cursor.getLong(idCol)
                            val relPath = if (pathCol >= 0) cursor.getString(pathCol).orEmpty() else ""
                            if (relPath.contains("TrustDrop", ignoreCase = true) ||
                                relPath.trimEnd('/').equals(activeRel, ignoreCase = true)
                            ) {
                                return ContentUris.withAppendedId(collection, id)
                            }
                            if (fallbackId == null) fallbackId = id
                        }
                        if (fallbackId != null) {
                            return ContentUris.withAppendedId(collection, fallbackId)
                        }
                    }
                }
            }
        }
        val receivedFile = File(File(ctx.filesDir, "received"), item.fileName)
        if (receivedFile.exists()) {
            return runCatching {
                FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", receivedFile)
            }.getOrNull()
        }
        return null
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
            scope.launch {
                runCatching { executeAuthed { tok -> api.updateProfile(settings.backendUrl, tok, username = clean) } }
                    .onSuccess { updated ->
                        userProfile = updated
                        sessionPrefs.saveSession(
                            serverUrl = settings.backendUrl,
                            authToken = authToken,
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
                        showError("Username update failed: ${friendlyThrowable(err)}")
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
            scope.launch {
                runCatching { executeAuthed { tok -> api.updateProfile(settings.backendUrl, tok, displayName = trimmed) } }
                    .onSuccess { updated ->
                        userProfile = updated
                        sessionPrefs.saveSession(
                            serverUrl = settings.backendUrl,
                            authToken = authToken,
                            refreshToken = refreshToken,
                            userId = updated.userId,
                            deviceId = currentDeviceId,
                            username = updated.username,
                            displayName = updated.displayName,
                            inviteCode = updated.inviteCode,
                        )
                    }
            }
        }
    }

    fun rotateInviteCode() {
        if (!isBackendConnected) return
        scope.launch {
            runCatching { executeAuthed { tok -> api.rotateInviteCode(settings.backendUrl, tok) } }
                .onSuccess { newCode ->
                    userProfile = userProfile.copy(inviteCode = newCode)
                    showMessage("Invite code rotated to $newCode")
                }
                .onFailure { showError("Failed to rotate code: ${friendlyThrowable(it)}") }
        }
    }

    fun updateThemeMode(mode: ThemeMode) {
        settings = settings.copy(themeMode = mode)
        sessionPrefs.saveThemeMode(mode)
    }

    fun updateSettings(transform: (AppSettingsState) -> AppSettingsState) {
        settings = transform(settings)
    }

    fun sanitizeRelativeSavePath(raw: String): String {
        val downloadDir = Environment.DIRECTORY_DOWNLOADS ?: "Download"
        val documentsDir = Environment.DIRECTORY_DOCUMENTS ?: "Documents"
        val normalized = raw.trim()
            .replace('\\', '/')
            .trim('/')
            .split('/')
            .map { seg -> seg.replace(Regex("[^a-zA-Z0-9._ -]"), "").trim() }
            .filter { it.isNotBlank() && it != "." && it != ".." }
        if (normalized.isEmpty()) return "$downloadDir/TrustDrop"
        val first = normalized.first()
        return if (first.equals("Download", ignoreCase = true) || first.equals("Downloads", ignoreCase = true)) {
            val rest = normalized.drop(1)
            if (rest.isEmpty()) downloadDir
            else "$downloadDir/${rest.joinToString("/")}"
        } else if (first.equals("Documents", ignoreCase = true) || first.equals("Document", ignoreCase = true)) {
            val rest = normalized.drop(1)
            if (rest.isEmpty()) documentsDir
            else "$documentsDir/${rest.joinToString("/")}"
        } else {
            "$downloadDir/${normalized.joinToString("/")}"
        }
    }

    fun updateSaveRelativePath(relativePath: String) {
        val clean = sanitizeRelativeSavePath(relativePath)
        settings = settings.copy(
            saveRelativePath = clean,
            saveTreeUri = null,
            saveTreeLabel = "",
        )
        sessionPrefs.saveDownloadLocation(clean, null, "")
        showMessage("Save folder set to /storage/emulated/0/$clean")
    }

    fun updateSaveTreeUri(uri: Uri, displayLabel: String) {
        val ctx = appContext
        if (ctx != null) {
            runCatching {
                val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                ctx.contentResolver.takePersistableUriPermission(uri, flags)
            }
        }
        val cleanLabel = displayLabel.trim().ifBlank { "Custom Folder" }
        settings = settings.copy(
            saveTreeUri = uri.toString(),
            saveTreeLabel = cleanLabel,
        )
        sessionPrefs.saveDownloadLocation(settings.saveRelativePath, uri.toString(), cleanLabel)
        showMessage("Save folder set to $cleanLabel")
    }

    fun currentSaveLocationDisplay(): String {
        return if (!settings.saveTreeUri.isNullOrBlank()) {
            settings.saveTreeLabel.ifBlank { "Custom Folder" }
        } else {
            "/storage/emulated/0/${sanitizeRelativeSavePath(settings.saveRelativePath)}"
        }
    }

    fun renameDevice(deviceId: String, newName: String) {
        val clean = newName.trim()
        if (clean.isEmpty()) return
        myDevices = myDevices.map {
            if (it.deviceId == deviceId) it.copy(name = clean) else it
        }
        if (isBackendConnected) {
            scope.launch {
                runCatching { executeAuthed { tok -> api.renameDevice(settings.backendUrl, tok, deviceId, clean) } }
                    .onSuccess { showMessage("Device renamed to $clean") }
                    .onFailure { showError("Rename failed: ${friendlyThrowable(it)}") }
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
            scope.launch {
                runCatching { executeAuthed { tok -> api.revokeDevice(settings.backendUrl, tok, deviceId) } }
                    .onSuccess { showMessage("Device access revoked") }
                    .onFailure {
                        refreshAllFromBackend()
                        showError("Revoke failed: ${friendlyThrowable(it)}")
                    }
            }
        } else {
            showMessage("Device access revoked")
        }
    }

    fun removeDevice(deviceId: String) {
        val target = myDevices.firstOrNull { it.deviceId == deviceId }
        val wasShared = target?.isShared == true
        myDevices = myDevices.filterNot { it.deviceId == deviceId && !it.isCurrentDevice }
        if (isBackendConnected) {
            scope.launch {
                runCatching { executeAuthed { tok -> api.deleteDevice(settings.backendUrl, tok, deviceId) } }
                    .onSuccess {
                        showMessage(if (wasShared) "Left shared TV access" else "Device removed from account")
                    }
                    .onFailure {
                        refreshAllFromBackend()
                        showError("Remove failed: ${friendlyThrowable(it)}")
                    }
            }
        } else {
            showMessage(if (wasShared) "Left shared TV access" else "Device removed from account")
        }
    }

    fun cancelTvPairing() {
        tvPairPollJob?.cancel()
        tvPairPollJob = null
    }

    fun startTvPairingSession(
        tvName: String = (Build.MODEL?.takeIf { it.isNotBlank() } ?: "Android TV"),
        shared: Boolean = true,
    ) {
        tvPairPollJob?.cancel()
        tvPairPollJob = scope.launch {
            restoreRealtimePrimaryIfStuckOnVercel()
            tvPairBusy = true
            tvPairError = null
            tvPairStatusMessage = "Generating Android TV pairing QR…"
            val cleanName = tvName.trim().ifBlank { "Android TV" }
            val pubKey = keyManager.getOrCreatePublicKeyBase64()
            val started = runCatching {
                api.createTvPairSession(settings.backendUrl, cleanName, pubKey, shared = shared)
            }
            if (started.isFailure) {
                if (tryPromoteBackupServer(allowHttpOnlyServer = true)) {
                    val retry = runCatching {
                        api.createTvPairSession(settings.backendUrl, cleanName, pubKey, shared = shared)
                    }
                    if (retry.isSuccess) {
                        handleStartedTvSession(retry.getOrThrow())
                        return@launch
                    }
                }
                tvPairBusy = false
                val msg = friendlyThrowable(started.exceptionOrNull()!!, "Unable to contact server for TV pairing")
                tvPairError = msg
                tvPairStatusMessage = msg
                return@launch
            }
            handleStartedTvSession(started.getOrThrow())
        }
    }

    private suspend fun handleStartedTvSession(session: TvPairSessionStart) {
        tvPairSession = session
        tvPairBusy = false
        tvPairError = null
        tvPairStatusMessage = "Waiting for your phone to scan this QR…"

        while (scope.isActive && showOnboarding) {
            delay(1_500L)
            val pollResult = runCatching {
                api.pollTvPairSession(settings.backendUrl, session.pairToken)
            }
            val err = pollResult.exceptionOrNull()
            if (err != null) {
                if (err is ApiException && (err.statusCode == 404 || err.statusCode == 410)) {
                    tvPairError = "QR session expired — select Generate New QR"
                    tvPairStatusMessage = tvPairError
                    break
                }
                continue
            }
            val poll = pollResult.getOrNull() ?: continue
            if (poll.status == "PAIRED" && !poll.token.isNullOrBlank() && !poll.deviceId.isNullOrBlank()) {
                authToken = poll.token
                refreshToken = poll.refreshToken
                tokenIssuedAtMs = System.currentTimeMillis()
                currentDeviceId = poll.deviceId
                val pairedTvName = poll.tvName?.takeIf { it.isNotBlank() } ?: session.tvName
                val placeholderTv = UserDevice(
                    deviceId = poll.deviceId,
                    name = pairedTvName,
                    type = DeviceType.ANDROID_TV,
                    isOnline = true,
                    lastSeen = "Online",
                    registeredAt = "Today",
                    publicKeyFingerprint = keyManager.getFingerprint(),
                    isCurrentDevice = true,
                )
                myDevices = listOf(placeholderTv)
                sessionPrefs.saveSession(
                    serverUrl = settings.backendUrl,
                    authToken = poll.token,
                    refreshToken = poll.refreshToken,
                    userId = poll.userId.orEmpty(),
                    deviceId = poll.deviceId,
                    username = userProfile.username,
                    displayName = pairedTvName,
                    inviteCode = userProfile.inviteCode,
                )
                tvPairSession = null
                tvPairStatusMessage = "Paired as $pairedTvName!"
                showOnboarding = false
                showMessage("Android TV paired ($pairedTvName)")
                resumeAuthenticatedSession()
                break
            }
        }
    }

    fun pairTv(tvName: String, pairToken: String? = null) {
        val clean = tvName.trim().ifBlank { "Android TV" }
        if (authToken.isNullOrBlank() && refreshToken.isNullOrBlank()) {
            showError("Sign in first to pair Android TV")
            return
        }
        if (pairToken.isNullOrBlank()) {
            showError("Scan a valid TV pairing QR token (tvpair_...)")
            return
        }
        showMessage("Pairing $clean…")
        scope.launch {
            if (!isBackendConnected) {
                resumeAuthenticatedSession()
            }
            runCatching { executeAuthed { tok -> api.claimTvPair(settings.backendUrl, tok, pairToken, clean) } }
                .onSuccess { dev ->
                    myDevices = myDevices.filterNot { it.deviceId == dev.deviceId } + dev
                    showMessage(if (dev.isShared) "${dev.name} added (Shared TV)" else "${dev.name} paired via QR")
                }
                .onFailure { showError("TV QR claim failed: ${friendlyThrowable(it)}") }
        }
    }

    fun loadSharedDeviceMembers(deviceId: String) {
        if (!isBackendConnected) return
        scope.launch {
            runCatching { executeAuthed { tok -> api.getDeviceSharedMembers(settings.backendUrl, tok, deviceId) } }
                .onSuccess { list ->
                    sharedMembersByDevice = sharedMembersByDevice + (deviceId to list)
                }
        }
    }

    fun createShareTvQr(deviceId: String) {
        if (!isBackendConnected) {
            showError("Connect first to generate a Share TV QR")
            return
        }
        activeShareQrPayload = null
        scope.launch {
            runCatching { executeAuthed { tok -> api.createDeviceShareSession(settings.backendUrl, tok, deviceId) } }
                .onSuccess { qr -> activeShareQrPayload = qr }
                .onFailure { showError("Could not generate Share QR: ${friendlyThrowable(it)}") }
        }
    }

    fun shareDeviceWithUser(deviceId: String, usernameOrCode: String) {
        val raw = usernameOrCode.trim()
        if (raw.isEmpty() || !isBackendConnected) return
        scope.launch {
            runCatching { executeAuthed { tok -> api.shareDeviceWithUser(settings.backendUrl, tok, deviceId, raw) } }
                .onSuccess { added ->
                    val existing = sharedMembersByDevice[deviceId].orEmpty()
                    sharedMembersByDevice = sharedMembersByDevice + (
                        deviceId to (existing.filterNot { it.userId == added.userId } + added)
                    )
                    showMessage("Shared TV with ${added.username}")
                }
                .onFailure { showError(friendlyThrowable(it, "Could not share TV with $raw")) }
        }
    }

    fun revokeSharedMember(deviceId: String, targetUserId: String) {
        if (!isBackendConnected) return
        scope.launch {
            runCatching { executeAuthed { tok -> api.removeDeviceSharedMember(settings.backendUrl, tok, deviceId, targetUserId) } }
                .onSuccess {
                    val existing = sharedMembersByDevice[deviceId].orEmpty()
                    sharedMembersByDevice = sharedMembersByDevice + (deviceId to existing.filterNot { it.userId == targetUserId })
                    showMessage("Removed shared TV access")
                }
                .onFailure { showError("Remove failed: ${friendlyThrowable(it)}") }
        }
    }

    fun updateContactNickname(contactId: String, nickname: String?) {
        val clean = nickname?.trim()?.ifBlank { null }
        contacts = contacts.map {
            if (it.contactId == contactId) it.copy(nickname = clean) else it
        }
        if (isBackendConnected) {
            scope.launch {
                runCatching {
                    executeAuthed { tok ->
                        api.patchContact(settings.backendUrl, tok, contactId, nickname = clean, includeNickname = true)
                    }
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
            scope.launch {
                runCatching {
                    executeAuthed { tok ->
                        api.patchContact(settings.backendUrl, tok, contactId, transferPermission = permission)
                    }
                }.onSuccess {
                    refreshAllFromBackend()
                    showMessage("Trust policy updated: ${permission.label}")
                }.onFailure {
                    refreshAllFromBackend()
                    showError("Update failed: ${friendlyThrowable(it)}")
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
            scope.launch {
                runCatching { executeAuthed { tok -> api.patchContact(settings.backendUrl, tok, contactId, isFavourite = nextFav) } }
            }
        }
    }

    fun acceptFriendRequest(contactId: String) {
        contacts = contacts.map {
            if (it.contactId == contactId) it.copy(status = ContactStatus.ACCEPTED) else it
        }
        notifications = notifications.filterNot { it.relatedContactId == contactId }
        if (isBackendConnected) {
            scope.launch {
                runCatching { executeAuthed { tok -> api.acceptContact(settings.backendUrl, tok, contactId) } }
                    .onSuccess {
                        refreshAllFromBackend()
                        showMessage("Added to trusted devices")
                    }
                    .onFailure { showError("Accept failed: ${friendlyThrowable(it)}") }
            }
        } else {
            showMessage("Added to trusted devices")
        }
    }

    fun rejectFriendRequest(contactId: String) {
        contacts = contacts.filterNot { it.contactId == contactId }
        notifications = notifications.filterNot { it.relatedContactId == contactId }
        if (isBackendConnected) {
            scope.launch {
                runCatching { executeAuthed { tok -> api.rejectContact(settings.backendUrl, tok, contactId) } }
                    .onSuccess { showMessage("Request declined") }
            }
        } else {
            showMessage("Request declined")
        }
    }

    fun removeContact(contactId: String) {
        contacts = contacts.filterNot { it.contactId == contactId }
        if (isBackendConnected) {
            scope.launch {
                runCatching { executeAuthed { tok -> api.deleteContact(settings.backendUrl, tok, contactId) } }
                    .onSuccess { showMessage("Device contact removed") }
            }
        } else {
            showMessage("Device contact removed")
        }
    }

    fun sendFriendRequest(usernameOrCode: String) {
        val raw = usernameOrCode.trim()
        if (raw.isEmpty()) return

        if (!isBackendConnected || (authToken.isNullOrBlank() && refreshToken.isNullOrBlank())) {
            showError("Connect to backend in Settings before adding peers")
            return
        }
        scope.launch {
            runCatching { executeAuthed { tok -> api.sendContactRequest(settings.backendUrl, tok, raw) } }
                .onSuccess { newContact ->
                    contacts = listOf(newContact) + contacts
                    showMessage("Trust request sent to ${newContact.username}")
                }
                .onFailure { err ->
                    showError(friendlyThrowable(err, "Trust request failed"))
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
                val rawNameParam = queryPart.split("&")
                    .firstOrNull { it.startsWith("name=", ignoreCase = true) }
                    ?.substringAfter("=")
                val nameParam = rawNameParam?.let { runCatching { Uri.decode(it) }.getOrDefault(it) }?.trim()
                val isBackendToken = segment.startsWith("tvpair_", ignoreCase = true)
                val tvName = nameParam?.takeIf { it.isNotBlank() } ?: "Android TV"
                pairTv(tvName, pairToken = segment.takeIf { isBackendToken })
            }
            raw.startsWith("tvpair_", ignoreCase = true) -> {
                pairTv("Android TV", pairToken = raw)
            }
            raw.startsWith("trustdrop://link/", ignoreCase = true) || raw.startsWith("tdlink_", ignoreCase = true) -> {
                approveOtherDevice(raw)
            }
            else -> sendFriendRequest(raw)
        }
    }

    fun createGroup(name: String, description: String, memberContactIds: Set<String>) {
        val clean = name.trim()
        if (clean.isEmpty()) return
        val selectedContacts = contacts.filter { it.contactId in memberContactIds }

        if (!isBackendConnected || (authToken.isNullOrBlank() && refreshToken.isNullOrBlank())) {
            showError("Connect to backend first to create groups")
            return
        }
        scope.launch {
            runCatching {
                executeAuthed { tok ->
                    api.createGroup(
                        settings.backendUrl,
                        tok,
                        clean,
                        description.trim(),
                        selectedContacts.map { it.userId },
                    )
                }
            }.onSuccess { created ->
                groups = listOf(created) + groups
                showMessage("Group \"${created.name}\" created")
            }.onFailure { err ->
                showError("Create group failed: ${friendlyThrowable(err)}")
            }
        }
    }

    fun renameGroup(groupId: String, newName: String) {
        val clean = newName.trim()
        if (clean.isEmpty()) return
        groups = groups.map { if (it.groupId == groupId) it.copy(name = clean) else it }
        if (isBackendConnected) {
            scope.launch {
                runCatching { executeAuthed { tok -> api.renameGroup(settings.backendUrl, tok, groupId, clean) } }
                    .onSuccess { showMessage("Group renamed to $clean") }
            }
        } else {
            showMessage("Group renamed to $clean")
        }
    }

    fun addMemberToGroup(groupId: String, contact: TrustedContact) {
        if (!isBackendConnected || (authToken.isNullOrBlank() && refreshToken.isNullOrBlank())) {
            showError("Connect to backend first to manage group members")
            return
        }
        scope.launch {
            runCatching { executeAuthed { tok -> api.addGroupMember(settings.backendUrl, tok, groupId, contact.userId) } }
                .onSuccess { updated ->
                    groups = groups.map { if (it.groupId == groupId) updated else it }
                    showMessage("${contact.effectiveName} added to group")
                }
                .onFailure { showError("Failed to add member: ${friendlyThrowable(it)}") }
        }
    }

    fun removeMemberFromGroup(groupId: String, userId: String) {
        groups = groups.map { group ->
            if (group.groupId != groupId) group
            else group.copy(members = group.members.filterNot { it.userId == userId && it.role != GroupRole.OWNER })
        }
        if (isBackendConnected) {
            scope.launch {
                runCatching { executeAuthed { tok -> api.removeGroupMember(settings.backendUrl, tok, groupId, userId) } }
            }
        }
    }

    fun leaveOrDeleteGroup(groupId: String) {
        groups = groups.filterNot { it.groupId == groupId }
        if (isBackendConnected) {
            scope.launch {
                runCatching { executeAuthed { tok -> api.removeGroupMember(settings.backendUrl, tok, groupId, userProfile.userId) } }
                    .onSuccess { showMessage("Left group") }
            }
        } else {
            showMessage("Group removed")
        }
    }

    fun resolveAutoTransferPath(): TransferPath {
        return if (settings.preferLanDirect) TransferPath.LAN_DIRECT else TransferPath.WEBRTC_P2P
    }

    fun pickFilesFromUris(uris: List<Uri>, copyToCache: Boolean = false): List<PickedFileItem> {
        val ctx = appContext ?: return emptyList()
        return uris.mapIndexedNotNull { idx, uri ->
            val persisted = if (!copyToCache) {
                runCatching {
                    ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    true
                }.getOrDefault(false)
            } else {
                false
            }
            var name = "Selected_File_${idx + 1}"
            var size = 0L
            runCatching {
                ctx.contentResolver.query(uri, null, null, null, null)?.use { c ->
                    val nameIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIdx = c.getColumnIndex(OpenableColumns.SIZE)
                    if (c.moveToFirst()) {
                        if (nameIdx >= 0) name = c.getString(nameIdx)?.takeIf { it.isNotBlank() } ?: name
                        if (sizeIdx >= 0 && !c.isNull(sizeIdx)) size = c.getLong(sizeIdx)
                    }
                }
            }
            val safeName = name.replace(Regex("[^a-zA-Z0-9._ -]"), "_").ifBlank { "Shared_File_${idx + 1}" }
            var finalUriStr = uri.toString()
            if (copyToCache || !persisted) {
                val cached = runCatching {
                    val shareDir = File(ctx.cacheDir, "shared_outgoing").apply { mkdirs() }
                    val outFile = File(shareDir, "${System.currentTimeMillis()}_${idx}_$safeName")
                    ctx.contentResolver.openInputStream(uri)?.use { input ->
                        outFile.outputStream().use { out -> input.copyTo(out) }
                    } ?: return@runCatching null
                    size = outFile.length()
                    FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", outFile).toString()
                }.getOrNull()
                if (cached != null) {
                    finalUriStr = cached
                } else if (copyToCache) {
                    return@mapIndexedNotNull null
                }
            }
            val ext = safeName.substringAfterLast('.', "FILE").uppercase()
            val category = when (ext) {
                "JPG", "JPEG", "PNG", "WEBP", "HEIC", "GIF" -> FileCategory.IMAGE
                "MP4", "MKV", "MOV", "WEBM" -> FileCategory.VIDEO
                "PDF", "DOC", "DOCX", "TXT", "XLSX", "PPTX", "CSV" -> FileCategory.DOCUMENT
                else -> FileCategory.ARCHIVE
            }
            PickedFileItem(
                id = "picked_${System.currentTimeMillis()}_${Random.nextInt(1000, 9999)}_$idx",
                name = safeName,
                sizeBytes = size.coerceAtLeast(0L),
                sizeLabel = formatHumanBytes(size.coerceAtLeast(0L)),
                category = category,
                mimeLabel = ext,
                contentUri = finalUriStr,
            )
        }
    }

    fun stageSharedUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        scope.launch {
            val staged = withContext(Dispatchers.IO) { pickFilesFromUris(uris, copyToCache = true) }
            if (staged.isNotEmpty()) {
                pendingSharedFiles = staged
                pendingQuickSendFromShare = true
                if (!showOnboarding) {
                    TransferNotificationBridge.onOpenQuickTransferSendRequested?.invoke()
                }
            } else {
                showError("Could not read shared files from source app")
            }
        }
    }

    fun clearPendingSharedFiles() {
        pendingSharedFiles = emptyList()
        pendingQuickSendFromShare = false
    }

    fun consumeQuickSendNavigationFlag(): Boolean {
        val current = pendingQuickSendFromShare
        pendingQuickSendFromShare = false
        return current
    }

    fun generateQuickDropSession(force: Boolean = false) {
        if (authToken.isNullOrBlank() && refreshToken.isNullOrBlank()) {
            quickDropError = "Sign in or finish setup first"
            return
        }
        val existing = quickDropSession
        if (!force && existing != null) {
            return
        }
        scope.launch {
            quickDropBusy = true
            quickDropError = null
            // Ensure WebSocket stays warm in parallel without blocking Quick QR rendering
            launch { ensureLiveWsReady() }
            runCatching {
                executeAuthed { tok -> api.createQuickDropSession(settings.backendUrl, tok) }
            }.onSuccess { session ->
                quickDropSession = session
                quickDropBusy = false
            }.onFailure { err ->
                quickDropBusy = false
                quickDropError = friendlyThrowable(err)
            }
        }
    }

    fun parseQuickTokenFromPayload(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        if (trimmed.startsWith("tdq_")) return trimmed.substringBefore('?').substringBefore('&')
        if (trimmed.startsWith("trustdrop://quick-drop/")) {
            val after = trimmed.removePrefix("trustdrop://quick-drop/").substringBefore('?').trim('/')
            return after.takeIf { it.length >= 6 }
        }
        if (trimmed.contains("quick-send=") || trimmed.contains("quick=")) {
            val uri = runCatching { Uri.parse(trimmed) }.getOrNull()
            val q = uri?.getQueryParameter("quick-send") ?: uri?.getQueryParameter("quick")
            if (!q.isNullOrBlank()) return q.trim()
        }
        if (Regex("^\\d{2}-[a-zA-Z]+-[a-zA-Z]+-[a-zA-Z]+$").matches(trimmed)) {
            return trimmed.lowercase()
        }
        return null
    }

    fun startQuickSendTransfer(
        files: List<PickedFileItem>,
        rawQrPayload: String,
        onStarted: () -> Unit,
        onFailure: (String) -> Unit,
    ) {
        if (files.isEmpty()) {
            onFailure("Pick at least one file before scanning")
            return
        }
        val quickToken = parseQuickTokenFromPayload(rawQrPayload)
        if (quickToken == null) {
            onFailure("Not a Quick Transfer QR code — ask receiver to open Quick Transfer → Receive")
            return
        }
        scope.launch {
            quickDropBusy = true
            quickDropError = null
            if (!isBackendConnected) resumeAuthenticatedSession()
            if (!ensureLiveWsReady()) {
                quickDropBusy = false
                val msg = "Live transfer channel unavailable — tap Retry"
                quickDropError = msg
                onFailure(msg)
                return@launch
            }
            val peerResult = runCatching {
                executeAuthed { tok -> api.resolveQuickDropSession(settings.backendUrl, tok, quickToken) }
            }
            peerResult.onFailure { err ->
                quickDropBusy = false
                val msg = friendlyThrowable(err)
                quickDropError = msg
                onFailure(msg)
            }.onSuccess { peer ->
                quickDropBusy = false
                val targetDevice = UserDevice(
                    deviceId = peer.deviceId,
                    name = peer.deviceName,
                    type = DeviceType.PHONE,
                    isOnline = peer.isOnline,
                    lastSeen = if (peer.isOnline) "Online" else "Offline",
                    registeredAt = "Quick Drop",
                    publicKeyFingerprint = "QUICKDROP",
                )
                val autoPath = resolveAutoTransferPath()
                pendingSharedFiles = emptyList()
                pendingQuickSendFromShare = false
                showMessage("Quick sending ${files.size} file(s) to ${peer.displayName}")
                onStarted()
                if (files.size > 1) {
                    coroutineScope {
                        files.map { file ->
                            launch {
                                lanUploadSemaphore.withPermit {
                                    launchLiveFileSend(
                                        file = file,
                                        recipientName = peer.displayName,
                                        recipientUsername = peer.username.ifBlank { peer.displayName },
                                        targetDevice = targetDevice,
                                        path = autoPath,
                                        quickToken = peer.quickToken,
                                    ).join()
                                }
                            }
                        }.forEach { it.join() }
                    }
                } else {
                    for (file in files) {
                        launchLiveFileSend(
                            file = file,
                            recipientName = peer.displayName,
                            recipientUsername = peer.username.ifBlank { peer.displayName },
                            targetDevice = targetDevice,
                            path = autoPath,
                            quickToken = peer.quickToken,
                        ).join()
                    }
                }
            }
        }
    }

    private fun canParallelAutoSend(recipientUsername: String, targetDevice: UserDevice): Boolean {
        if (myDevices.any { it.deviceId == targetDevice.deviceId }) {
            return settings.autoAcceptOwnDevices
        }
        val contact = contacts.firstOrNull { it.username.equals(recipientUsername, ignoreCase = true) }
        return contact?.permission == TransferPermission.ALWAYS_ACCEPT
    }

    fun startSendTransfer(
        files: List<PickedFileItem>,
        recipientName: String,
        recipientUsername: String,
        deviceName: String,
        path: TransferPath = resolveAutoTransferPath(),
    ) {
        if (files.isEmpty()) return
        if (!isBackendConnected && authToken.isNullOrBlank() && refreshToken.isNullOrBlank()) {
            showError("Connect to backend in Settings before sending files")
            return
        }
        scope.launch {
            if (!isBackendConnected) {
                resumeAuthenticatedSession()
            } else {
                ensureFreshToken(forceRefresh = false)
            }
            if (!ensureLiveWsReady()) {
                showError("Live transfer channel unavailable — pull down or tap Refresh")
                return@launch
            }
            if (contacts.isEmpty() || resolveTargetDevice(recipientUsername, deviceName) == null) {
                refreshAllFromBackend()
            }
            val groupTargets = resolveGroupTargetDevices(recipientName, recipientUsername, deviceName)
            if (groupTargets != null) {
                if (groupTargets.isEmpty()) {
                    showError("No online trusted devices in $recipientName right now")
                    return@launch
                }
                showMessage("Sending ${files.size} file(s) to ${groupTargets.size} device(s)")
                groupTargets.forEach { (peerName, peerUsername, dev) ->
                    scope.launch {
                        if (files.size > 1 && canParallelAutoSend(peerUsername, dev)) {
                            coroutineScope {
                                files.map { file ->
                                    launch {
                                        lanUploadSemaphore.withPermit {
                                            launchLiveFileSend(file, peerName, peerUsername, dev, path).join()
                                        }
                                    }
                                }.forEach { it.join() }
                            }
                        } else {
                            for (file in files) {
                                launchLiveFileSend(file, peerName, peerUsername, dev, path).join()
                            }
                        }
                    }
                }
                return@launch
            }
            val targetDevice = resolveTargetDevice(recipientUsername, deviceName)
            if (targetDevice == null) {
                showError("No active target device found for $recipientName — tap Refresh")
                return@launch
            }
            showMessage("Sending ${files.size} file(s) to ${targetDevice.name}")
            if (files.size > 1 && canParallelAutoSend(recipientUsername, targetDevice)) {
                coroutineScope {
                    files.map { file ->
                        launch {
                            lanUploadSemaphore.withPermit {
                                launchLiveFileSend(file, recipientName, recipientUsername, targetDevice, path).join()
                            }
                        }
                    }.forEach { it.join() }
                }
            } else {
                for (file in files) {
                    launchLiveFileSend(file, recipientName, recipientUsername, targetDevice, path).join()
                }
            }
        }
    }

    private fun resolveGroupTargetDevices(
        recipientName: String,
        recipientUsername: String,
        deviceName: String,
    ): List<Triple<String, String, UserDevice>>? {
        if (!recipientUsername.endsWith(" members") && deviceName != "All permitted online devices") {
            return null
        }
        val group = groups.firstOrNull { it.name.equals(recipientName, ignoreCase = true) } ?: return emptyList()
        val result = mutableListOf<Triple<String, String, UserDevice>>()
        group.members.filter { it.userId != userProfile.userId }.forEach { member ->
            val contact = contacts.firstOrNull { it.userId == member.userId } ?: return@forEach
            val onlineDev = contact.devices.firstOrNull { it.isOnline && !it.isRevoked }
                ?: contact.devices.firstOrNull { !it.isRevoked }
            if (onlineDev != null) {
                result.add(Triple(contact.effectiveName, contact.username, onlineDev))
            }
        }
        return result
    }

    private fun resolveTargetDevice(recipientUsername: String, deviceName: String): UserDevice? {
        if (recipientUsername.equals(userProfile.username, ignoreCase = true)) {
            return myDevices.firstOrNull { it.name == deviceName && !it.isRevoked }
                ?: myDevices.firstOrNull { !it.isCurrentDevice && !it.isRevoked && it.isOnline }
                ?: myDevices.firstOrNull { !it.isCurrentDevice && !it.isRevoked }
        }
        val contact = contacts.firstOrNull { it.username.equals(recipientUsername, ignoreCase = true) }
        return contact?.devices?.firstOrNull { it.name == deviceName && !it.isRevoked }
            ?: contact?.devices?.firstOrNull { it.isOnline && !it.isRevoked }
            ?: contact?.devices?.firstOrNull { !it.isRevoked }
    }

    private enum class LanAttemptStatus {
        DELIVERED,
        CANCELLED,
        HANDSHAKE_FAILED,
        STREAM_FAILED,
    }

    private data class LanAttemptResult(
        val status: LanAttemptStatus,
        val errorMessage: String? = null,
    )

    private suspend fun fetchIceServersCached(): List<IceServerSpec> {
        val now = System.currentTimeMillis()
        if (cachedIceServers.isNotEmpty() && (now - cachedIceFetchedAtMs) < 10 * 60_000L) {
            return cachedIceServers
        }
        val url = settings.backendUrl
        if (url.isBlank() || (authToken.isNullOrBlank() && refreshToken.isNullOrBlank())) {
            return cachedIceServers
        }
        val fetched = runCatching { executeAuthed { tok -> api.getIceServers(url, tok) } }.getOrNull()
        if (!fetched.isNullOrEmpty()) {
            cachedIceServers = fetched
            cachedIceFetchedAtMs = System.currentTimeMillis()
        }
        return cachedIceServers
    }

    private suspend fun trySendViaDriveChannel(
        channel: DriveChannel,
        ctx: Context,
        txId: String,
        uriStr: String,
        fileName: String,
        fileSizeBytes: Long,
        sha256Expected: String,
        targetDeviceId: String,
        startedMs: Long,
    ): LanAttemptResult {
        val pathLabel = if (channel.path == TransferPath.LAN_DIRECT) "LAN Direct" else "P2P Direct"
        withContext(Dispatchers.Main) {
            activeTransfers = activeTransfers.map { tx ->
                if (tx.transferId != txId) tx
                else tx.copy(
                    path = channel.path,
                    speedLabel = pathLabel,
                    etaLabel = "Streaming",
                )
            }
            syncTransferNotification(force = true)
        }
        return try {
            val outcome = DriveSessionDriver.runSender(
                channel = channel,
                ctx = ctx,
                txId = txId,
                fileUriStr = uriStr,
                fileName = fileName,
                fileSize = fileSizeBytes,
                sha256Expected = sha256Expected,
                isPaused = {
                    activeTransfers.firstOrNull { it.transferId == txId }?.state == TransferState.PAUSED
                },
                isCancelled = {
                    val cur = activeTransfers.firstOrNull { it.transferId == txId }
                    cur == null || cur.state == TransferState.CANCELLED
                },
                onRemotePaused = { paused ->
                    scope.launch(Dispatchers.Main) {
                        activeTransfers = activeTransfers.map { tx ->
                            if (tx.transferId != txId) tx
                            else tx.copy(
                                state = if (paused) TransferState.PAUSED else TransferState.TRANSFERRING,
                                speedLabel = if (paused) "0.0 MB/s" else pathLabel,
                                etaLabel = if (paused) "Paused" else "Resuming…",
                            )
                        }
                        syncTransferNotification(force = true)
                    }
                },
                onProgress = { doneBytes, totalBytes ->
                    val progress = if (totalBytes > 0L) (doneBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else 1f
                    val elapsedSec = ((System.currentTimeMillis() - startedMs) / 1000.0).coerceAtLeast(0.05)
                    val bps = doneBytes / elapsedSec
                    val remBytes = (totalBytes - doneBytes).coerceAtLeast(0L)
                    withContext(Dispatchers.Main) {
                        activeTransfers = activeTransfers.map { tx ->
                            if (tx.transferId != txId) tx
                            else tx.copy(
                                progress = progress,
                                transferredBytes = doneBytes.coerceAtMost(totalBytes),
                                speedLabel = formatSpeed(bps),
                                etaLabel = formatEta(remBytes, bps),
                            )
                        }
                        syncTransferNotification()
                    }
                },
            )
            when (outcome) {
                is DriveSendOutcome.Completed -> LanAttemptResult(LanAttemptStatus.DELIVERED)
                DriveSendOutcome.Cancelled -> {
                    sendWsRelay("transfer:cancel", targetDeviceId, txId)
                    LanAttemptResult(LanAttemptStatus.CANCELLED)
                }
                is DriveSendOutcome.Failed -> LanAttemptResult(LanAttemptStatus.STREAM_FAILED, outcome.reason)
            }
        } catch (err: Throwable) {
            if (err is CancellationException) throw err
            LanAttemptResult(LanAttemptStatus.STREAM_FAILED, friendlyThrowable(err, "P2P stream interrupted"))
        } finally {
            closeQuietly(channel)
        }
    }

    private suspend fun trySendViaLanDirect(
        ctx: Context,
        txId: String,
        uriStr: String,
        fileName: String,
        fileSizeBytes: Long,
        sha256Expected: String,
        targetDeviceId: String,
        acceptSignal: AcceptSignal,
        startedMs: Long,
    ): LanAttemptResult {
        val lanToken = acceptSignal.lanToken
        val discovered = lanDiscovery.getFreshPeer(targetDeviceId)
        val ips = (acceptSignal.lanIps + discovered?.ips.orEmpty())
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinct()
        val port = acceptSignal.lanPort.takeIf { it > 0 } ?: (discovered?.port ?: 0)
        if (ips.isEmpty() || port <= 0 || lanToken.isNullOrBlank()) {
            return LanAttemptResult(LanAttemptStatus.HANDSHAKE_FAILED)
        }

        val uri = Uri.parse(uriStr)
        val result = LocalSendLanClient.uploadFile(
            ips = ips,
            port = port,
            txId = txId,
            token = lanToken,
            fileSizeBytes = fileSizeBytes,
            openInputStream = { ctx.contentResolver.openInputStream(uri) },
            isPaused = {
                activeTransfers.firstOrNull { it.transferId == txId }?.state == TransferState.PAUSED
            },
            isCancelled = {
                val cur = activeTransfers.firstOrNull { it.transferId == txId }
                cur == null || cur.state == TransferState.CANCELLED
            },
            onConnected = { offset ->
                withContext(Dispatchers.Main) {
                    activeTransfers = activeTransfers.map { tx ->
                        if (tx.transferId != txId) tx
                        else tx.copy(
                            path = TransferPath.LAN_DIRECT,
                            transferredBytes = offset.coerceAtMost(fileSizeBytes),
                            progress = if (fileSizeBytes > 0L) (offset.toFloat() / fileSizeBytes).coerceIn(0f, 1f) else 0f,
                            speedLabel = "LAN HTTP",
                            etaLabel = if (offset > 0L) "Resuming…" else "Streaming",
                        )
                    }
                    syncTransferNotification(force = true)
                }
            },
            onProgress = { doneBytes, totalBytes ->
                val progress = if (totalBytes > 0L) (doneBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else 1f
                val elapsedSec = ((System.currentTimeMillis() - startedMs) / 1000.0).coerceAtLeast(0.05)
                val bps = doneBytes / elapsedSec
                val remBytes = (totalBytes - doneBytes).coerceAtLeast(0L)
                activeTransfers = activeTransfers.map { tx ->
                    if (tx.transferId != txId) tx
                    else tx.copy(
                        progress = progress,
                        transferredBytes = doneBytes.coerceAtMost(totalBytes),
                        speedLabel = formatSpeed(bps),
                        etaLabel = formatEta(remBytes, bps),
                    )
                }
                syncTransferNotification()
            },
        )
        return when (result.status) {
            LocalSendLanUploadStatus.DELIVERED -> LanAttemptResult(LanAttemptStatus.DELIVERED)
            LocalSendLanUploadStatus.HANDSHAKE_FAILED -> LanAttemptResult(LanAttemptStatus.HANDSHAKE_FAILED, result.errorMessage)
            LocalSendLanUploadStatus.STREAM_FAILED -> LanAttemptResult(LanAttemptStatus.STREAM_FAILED, result.errorMessage)
            LocalSendLanUploadStatus.CANCELLED -> {
                sendWsRelay("transfer:cancel", targetDeviceId, txId)
                LanAttemptResult(LanAttemptStatus.CANCELLED)
            }
        }
    }

    private suspend fun trySendViaWebRtcP2P(
        ctx: Context,
        txId: String,
        uriStr: String,
        fileName: String,
        fileSizeBytes: Long,
        sha256Expected: String,
        targetDeviceId: String,
        startedMs: Long,
    ): LanAttemptResult {
        withContext(Dispatchers.Main) {
            activeTransfers = activeTransfers.map { tx ->
                if (tx.transferId != txId) tx
                else tx.copy(
                    path = TransferPath.WEBRTC_P2P,
                    speedLabel = "Connecting P2P",
                    etaLabel = "Punching NAT",
                )
            }
            syncTransferNotification()
        }
        val iceServers = fetchIceServersCached()
        val rtc = runCatching {
            WebRtcP2PTransport(
                appContext = ctx,
                transferId = txId,
                targetDeviceId = targetDeviceId,
                iceServerSpecs = iceServers,
                sendSignaling = { sigType, destId, transferIdArg, sigPayload ->
                    sendWsRelay(sigType, destId, transferIdArg, sigPayload)
                },
            )
        }.getOrNull() ?: return LanAttemptResult(LanAttemptStatus.HANDSHAKE_FAILED)

        outgoingWebRtc[txId] = rtc
        return try {
            val opened = rtc.startAsOffererAndAwaitOpen(15_000L)
            if (!opened) {
                LanAttemptResult(LanAttemptStatus.HANDSHAKE_FAILED)
            } else {
                trySendViaDriveChannel(
                    channel = rtc,
                    ctx = ctx,
                    txId = txId,
                    uriStr = uriStr,
                    fileName = fileName,
                    fileSizeBytes = fileSizeBytes,
                    sha256Expected = sha256Expected,
                    targetDeviceId = targetDeviceId,
                    startedMs = startedMs,
                )
            }
        } finally {
            outgoingWebRtc.remove(txId)
            closeQuietly(rtc)
        }
    }

    private fun launchLiveFileSend(
        file: PickedFileItem,
        recipientName: String,
        recipientUsername: String,
        targetDevice: UserDevice,
        path: TransferPath,
        quickToken: String? = null,
    ): Job {
        val txId = "tx_${System.currentTimeMillis()}_${Random.nextInt(100, 999)}"
        lateinit var job: Job
        job = scope.launch {
            try {
                val fileMeta = computeFileSha256AndSize(file)
                if (fileMeta == null) {
                    showError("Unable to read ${file.name} from device storage")
                    return@launch
                }
                val (hash, fileSizeBytes) = fileMeta
                val initial = ActiveTransfer(
                    transferId = txId,
                    fileName = file.name,
                    fileSizeLabel = formatHumanBytes(fileSizeBytes),
                    totalBytes = fileSizeBytes,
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

                val acceptDeferred = CompletableDeferred<AcceptSignal>()
                outgoingAcceptWaiters[txId] = acceptDeferred

                val offerPayload = JSONObject()
                    .put("fileName", file.name)
                    .put("fileSizeBytes", fileSizeBytes)
                    .put("sha256Expected", hash)
                    .put("transferPath", path.name)
                if (!quickToken.isNullOrBlank()) {
                    offerPayload.put("quickToken", quickToken)
                }
                val sentOffer = sendWsRelay(
                    type = "transfer:offer",
                    targetDeviceId = targetDevice.deviceId,
                    transferId = txId,
                    payload = offerPayload,
                )
                if (!sentOffer) {
                    outgoingAcceptWaiters.remove(txId)
                    failActiveTransfer(txId, "WebSocket not connected", "Transfer failed · Offline")
                    return@launch
                }
                val e2eeKp = E2eeRelayCrypto.generateEphemeral()
                val e2eeSalt = E2eeRelayCrypto.randomSaltB64()
                e2eeLocalPairs[txId] = e2eeKp to e2eeSalt
                sendWsRelay(
                    type = "transfer:key-exchange",
                    targetDeviceId = targetDevice.deviceId,
                    transferId = txId,
                    payload = JSONObject()
                        .put("ecdhPubB64", e2eeKp.publicKeyRawB64)
                        .put("saltB64", e2eeSalt),
                )

                val acceptSignal = withTimeoutOrNull(120_000L) { acceptDeferred.await() }
                    ?: AcceptSignal(OfferOutcome.TIMEOUT)
                outgoingAcceptWaiters.remove(txId)
                if (acceptSignal.outcome != OfferOutcome.ACCEPTED) {
                    when (acceptSignal.outcome) {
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
                            val failReason = outgoingFailReasons.remove(txId)
                                ?: "Transfer could not be delivered — tap Refresh and check peer status"
                            failActiveTransfer(txId, failReason, "Transfer failed")
                        }
                        OfferOutcome.TIMEOUT -> {
                            failActiveTransfer(txId, "$recipientName did not respond in time", "Transfer timed out")
                        }
                        OfferOutcome.ACCEPTED -> Unit
                    }
                    return@launch
                }

                val startedMs = System.currentTimeMillis()
                val ctx = appContext
                val uriStr = file.contentUri
                if (ctx == null || uriStr.isNullOrBlank()) {
                    failActiveTransfer(txId, "Unable to open ${file.name}", "Transfer failed")
                    return@launch
                }

                var effectivePath = path
                var attempt = trySendViaLanDirect(
                    ctx = ctx,
                    txId = txId,
                    uriStr = uriStr,
                    fileName = file.name,
                    fileSizeBytes = fileSizeBytes,
                    sha256Expected = hash,
                    targetDeviceId = targetDevice.deviceId,
                    acceptSignal = acceptSignal,
                    startedMs = startedMs,
                )
                if (attempt.status == LanAttemptStatus.DELIVERED) {
                    effectivePath = TransferPath.LAN_DIRECT
                } else if (attempt.status != LanAttemptStatus.CANCELLED) {
                    attempt = trySendViaWebRtcP2P(
                        ctx = ctx,
                        txId = txId,
                        uriStr = uriStr,
                        fileName = file.name,
                        fileSizeBytes = fileSizeBytes,
                        sha256Expected = hash,
                        targetDeviceId = targetDevice.deviceId,
                        startedMs = startedMs,
                    )
                    if (attempt.status == LanAttemptStatus.DELIVERED) {
                        effectivePath = TransferPath.WEBRTC_P2P
                    }
                }

                val streamError: String? = when (attempt.status) {
                    LanAttemptStatus.DELIVERED -> null
                    LanAttemptStatus.CANCELLED -> "CANCELLED"
                    LanAttemptStatus.HANDSHAKE_FAILED, LanAttemptStatus.STREAM_FAILED -> {
                        effectivePath = TransferPath.TURN_RELAY
                        withContext(Dispatchers.Main) {
                            activeTransfers = activeTransfers.map { tx ->
                                if (tx.transferId != txId) tx
                                else tx.copy(
                                    path = TransferPath.TURN_RELAY,
                                    speedLabel = "Relay",
                                    etaLabel = "Streaming",
                                )
                            }
                        }
                        val chunkSize = 32 * 1024 // <= 44 KiB base64 JSON frame for proxy stability
                        val totalChunks = ((fileSizeBytes + chunkSize - 1) / chunkSize).toInt().coerceAtLeast(1)
                        val wsFlow = OutgoingWsFlowState(
                            totalBytes = fileSizeBytes,
                            chunkBytes = chunkSize,
                            startedAtMs = startedMs,
                        )
                        outgoingWsFlow[txId] = wsFlow
                        try {
                        withContext(Dispatchers.IO) {
                            runCatching {
                                ctx.contentResolver.openInputStream(Uri.parse(uriStr))?.use { input ->
                                    val buffer = ByteArray(chunkSize)
                                    var doneBytes = 0L
                                    var idx = 0
                                    var lastUiUpdateMs = 0L
                                    if (fileSizeBytes == 0L) {
                                        sendWsRelay(
                                            type = "transfer:chunk",
                                            targetDeviceId = targetDevice.deviceId,
                                            transferId = txId,
                                            payload = JSONObject()
                                                .put("index", 0)
                                                .put("totalChunks", 1)
                                                .put("dataB64", ""),
                                        )
                                    } else {
                                        while (idx < totalChunks) {
                                            while (true) {
                                                val cur = activeTransfers.firstOrNull { it.transferId == txId }
                                                if (cur == null || cur.state == TransferState.CANCELLED) {
                                                    sendWsRelay("transfer:cancel", targetDevice.deviceId, txId)
                                                    return@use "CANCELLED"
                                                }
                                                if (cur.state == TransferState.PAUSED) {
                                                    wsFlow.lastAckAtMs = System.currentTimeMillis()
                                                    delay(120L)
                                                    continue
                                                }
                                                if (!wsFlow.windowFull(idx, doneBytes)) break
                                                if (System.currentTimeMillis() - wsFlow.lastAckAtMs >= DriveConstants.PEER_SILENCE_TIMEOUT_MS) {
                                                    return@use "Receiver stopped acknowledging relayed chunks"
                                                }
                                                val waiter = CompletableDeferred<Unit>()
                                                wsFlow.ackWakeup = waiter
                                                if (!wsFlow.windowFull(idx, doneBytes)) break
                                                withTimeoutOrNull(120L) { waiter.await() }
                                                if (wsFlow.ackWakeup === waiter) wsFlow.ackWakeup = null
                                            }
                                            var offset = 0
                                            while (offset < chunkSize) {
                                                val read = input.read(buffer, offset, chunkSize - offset)
                                                if (read <= 0) break
                                                offset += read
                                            }
                                            if (offset <= 0) break
                                            var backpressureWaits = 0
                                            while ((liveWs?.queueSize() ?: 0L) > 256L * 1024L && backpressureWaits < 240) {
                                                delay(25L)
                                                backpressureWaits += 1
                                            }
                                            val slice = if (offset == chunkSize) buffer else buffer.copyOf(offset)
                                            val aesKey = e2eeRelayKeys[txId]
                                            val chunkPayload = JSONObject()
                                                .put("index", idx)
                                                .put("offset", doneBytes)
                                                .put("totalChunks", totalChunks)
                                            if (aesKey != null) {
                                                val enc = E2eeRelayCrypto.encryptChunk(aesKey, slice)
                                                chunkPayload
                                                    .put("cipherB64", enc.cipherB64)
                                                    .put("ivB64", enc.ivB64)
                                                    .put("e2eeAlg", enc.e2eeAlg)
                                            } else {
                                                chunkPayload.put("dataB64", Base64.encodeToString(slice, Base64.NO_WRAP))
                                            }

                                            val sentChunk = sendWsRelay(
                                                type = "transfer:chunk",
                                                targetDeviceId = targetDevice.deviceId,
                                                transferId = txId,
                                                payload = chunkPayload,
                                            )
                                            if (!sentChunk) return@use "Connection lost mid-transfer"

                                            doneBytes += offset.toLong()
                                            val displayBytes = wsFlow.onSent(idx, doneBytes)
                                            val now = System.currentTimeMillis()
                                            if (displayBytes != null && (now - lastUiUpdateMs >= 80L || displayBytes >= fileSizeBytes)) {
                                                lastUiUpdateMs = now
                                                val progress = (displayBytes.toFloat() / fileSizeBytes.toFloat()).coerceIn(0f, 1f)
                                                val elapsedSec = ((now - startedMs) / 1000.0).coerceAtLeast(0.05)
                                                val bps = displayBytes / elapsedSec
                                                val remBytes = (fileSizeBytes - displayBytes).coerceAtLeast(0L)

                                                withContext(Dispatchers.Main) {
                                                    activeTransfers = activeTransfers.map { tx ->
                                                        if (tx.transferId != txId) tx
                                                        else tx.copy(
                                                            progress = progress,
                                                            transferredBytes = displayBytes,
                                                            speedLabel = formatSpeed(bps),
                                                            etaLabel = formatEta(remBytes, bps),
                                                        )
                                                    }
                                                }
                                                syncTransferNotification()
                                            }
                                            idx += 1
                                            if (!wsFlow.receiverAcked) delay(15L)
                                        }
                                        // If receiver uses ACKs, wait for final contiguous chunk ACK so Sender A & Receiver B finish in lockstep
                                        if (wsFlow.receiverAcked) {
                                            var lastObservedAck = wsFlow.highestAckedChunk
                                            var finalAckDeadline = System.currentTimeMillis() + DriveConstants.PEER_SILENCE_TIMEOUT_MS
                                            while (wsFlow.highestAckedChunk < totalChunks - 1 &&
                                                System.currentTimeMillis() < finalAckDeadline
                                            ) {
                                                if (wsFlow.highestAckedChunk > lastObservedAck) {
                                                    lastObservedAck = wsFlow.highestAckedChunk
                                                    finalAckDeadline = System.currentTimeMillis() + DriveConstants.PEER_SILENCE_TIMEOUT_MS
                                                }
                                                val cur = activeTransfers.firstOrNull { it.transferId == txId }
                                                if (cur == null || cur.state == TransferState.CANCELLED) {
                                                    sendWsRelay("transfer:cancel", targetDevice.deviceId, txId)
                                                    return@use "CANCELLED"
                                                }
                                                val waiter = CompletableDeferred<Unit>()
                                                wsFlow.ackWakeup = waiter
                                                if (wsFlow.highestAckedChunk >= totalChunks - 1) break
                                                withTimeoutOrNull(120L) { waiter.await() }
                                                if (wsFlow.ackWakeup === waiter) wsFlow.ackWakeup = null
                                            }
                                        }
                                    }
                                    null
                                } ?: "Unable to read ${file.name} from device storage"
                            }.getOrElse { friendlyThrowable(it, "Failed reading ${file.name}") }
                        }
                        } finally {
                            outgoingWsFlow.remove(txId)
                        }
                    }
                }

                if (streamError == "CANCELLED") {
                    syncTransferNotification(force = true)
                    return@launch
                }
                if (streamError != null) {
                    failActiveTransfer(txId, streamError, "Transfer failed · Interrupted")
                    return@launch
                }

                if (!wsConnected) {
                    ensureLiveWsReady()
                }
                val sentComplete = sendWsRelay(
                    type = "transfer:complete",
                    targetDeviceId = targetDevice.deviceId,
                    transferId = txId,
                    payload = JSONObject()
                        .put("fileName", file.name)
                        .put("fileSizeBytes", fileSizeBytes)
                        .put("sha256Hash", hash)
                        .put("transferPath", effectivePath.name)
                        .put("sha256Verified", true),
                )
                if (!sentComplete && effectivePath == TransferPath.TURN_RELAY) {
                    failActiveTransfer(txId, "Could not finalize transfer (connection lost)", "Transfer failed")
                    return@launch
                }
                if (!file.contentUri.isNullOrBlank()) {
                    sessionPrefs.saveHistoryUri(txId, file.contentUri)
                }
                activeTransfers = activeTransfers.filterNot { it.transferId == txId }
                syncTransferNotification(force = true)
                val sentHistoryItem = TransferHistoryItem(
                    transferId = txId,
                    fileName = file.name,
                    fileSizeLabel = formatHumanBytes(fileSizeBytes),
                    direction = TransferDirection.SENDING,
                    peerName = recipientName,
                    deviceName = targetDevice.name,
                    path = effectivePath,
                    state = TransferState.COMPLETED,
                    sha256Verified = true,
                    timestamp = "Just now",
                    localUri = file.contentUri,
                )
                transferHistory = listOf(sentHistoryItem) + transferHistory.filterNot { it.transferId == txId }
                val viaTag = when (effectivePath) {
                    TransferPath.LAN_DIRECT -> "LAN Direct"
                    TransferPath.WEBRTC_P2P -> "P2P Direct"
                    TransferPath.TURN_RELAY -> "Cloud Relay"
                }
                showMessage("Delivered ${file.name} via $viaTag (SHA-256 verified)")
                recordInAppNotification(
                    kind = NotificationKind.TRANSFER_DONE,
                    title = "Sent ${file.name}",
                    body = "Delivered to $recipientName (${targetDevice.name}) via $viaTag · SHA-256 verified",
                )
                postEventOsNotification(
                    transferId = txId,
                    title = "Sent ${file.name}",
                    body = "Delivered to $recipientName (${targetDevice.name}) · SHA-256 verified",
                    isError = false,
                )
                delay(450L)
                refreshAllFromBackend()
            } finally {
                outgoingWebRtc.remove(txId)?.let { closeQuietly(it) }
                sendJobs.remove(txId)
            }
        }
        sendJobs[txId] = job
        return job
    }

    private suspend fun computeFileSha256AndSize(file: PickedFileItem): Pair<String, Long>? = withContext(Dispatchers.IO) {
        val uriStr = file.contentUri ?: return@withContext null
        val ctx = appContext ?: return@withContext null
        runCatching {
            val digest = MessageDigest.getInstance("SHA-256")
            var total = 0L
            val buf = ByteArray(64 * 1024)
            ctx.contentResolver.openInputStream(Uri.parse(uriStr))?.use { input ->
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    digest.update(buf, 0, n)
                    total += n
                }
            } ?: return@runCatching null
            val hex = digest.digest().joinToString("") { "%02x".format(it) }
            "sha256:$hex" to total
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
        outgoingAcceptWaiters.remove(transferId)?.complete(AcceptSignal(OfferOutcome.FAILED))
        closeQuietly(outgoingWebRtc.remove(transferId))
        val removed = incomingStates.remove(transferId)
        lanServer.unregisterTransferToken(transferId)
        closeQuietly(removed?.webRtcTransport)
        removed?.driveStorage?.clearAllArtifacts()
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
            showError(detail)
            recordInAppNotification(NotificationKind.DEVICE_ALERT, notifTitle, detail)
            postEventOsNotification(transferId, notifTitle, detail, isError = true)
        } else {
            showError(reason)
        }
    }

    private fun failPendingTransfersOnDisconnect(reason: String) {
        outgoingAcceptWaiters.entries.toList().forEach { (txId, waiter) ->
            outgoingFailReasons[txId] = reason
            waiter.complete(AcceptSignal(OfferOutcome.FAILED))
            outgoingAcceptWaiters.remove(txId)
        }
        incomingStates.entries.toList().forEach { (txId, state) ->
            val isWaitingUserDecision = pendingIncomingRequest?.requestId == txId &&
                activeTransfers.none { it.transferId == txId }
            if (!state.lanConnected.get() && !isWaitingUserDecision) {
                lanServer.unregisterTransferToken(txId)
                closeQuietly(state.webRtcTransport)
                state.driveStorage?.flushAndClose()
                incomingStates.remove(txId)
                failActiveTransfer(txId, reason, "Transfer interrupted")
            }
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
        acceptIncomingTransferAsync()
    }

    fun acceptIncomingTransferAsync(onFinished: (() -> Unit)? = null) {
        val req = pendingIncomingRequest ?: run {
            onFinished?.invoke()
            return
        }
        pendingIncomingRequest = null
        appContext?.let { TrustDropNotifications.cancelIncomingTransferNotification(it) }
        val liveState = incomingStates[req.requestId]
        if (liveState == null) {
            showMessage("Transfer offer is no longer active")
            onFinished?.invoke()
            return
        }
        scope.launch {
            try {
                if (!wsConnected) {
                    withTimeoutOrNull(5_000L) {
                        if (!isBackendConnected) resumeAuthenticatedSession()
                        ensureLiveWsReady()
                    }
                }
                beginReceivingSession(liveState)
                showMessage("Receiving ${req.fileName}")
            } finally {
                onFinished?.invoke()
            }
        }
    }

    fun rejectIncomingTransfer() {
        rejectIncomingTransferAsync()
    }

    fun rejectIncomingTransferAsync(onFinished: (() -> Unit)? = null) {
        val req = pendingIncomingRequest ?: run {
            onFinished?.invoke()
            return
        }
        pendingIncomingRequest = null
        appContext?.let { TrustDropNotifications.cancelIncomingTransferNotification(it) }
        val state = incomingStates.remove(req.requestId)
        if (state != null) {
            lanServer.unregisterTransferToken(state.transferId)
            closeQuietly(state.webRtcTransport)
            state.driveStorage?.clearAllArtifacts()
            scope.launch {
                if (!wsConnected && (!authToken.isNullOrBlank() || !refreshToken.isNullOrBlank())) {
                    withTimeoutOrNull(2_000L) { ensureLiveWsReady() }
                }
                if (wsConnected) {
                    sendWsRelay("transfer:reject", state.senderDeviceId, state.transferId)
                }
            }
        }
        showMessage("Declined ${req.fileName} from ${req.senderName}")
        onFinished?.invoke()
    }

    private fun registerIncomingOffer(
        transferId: String,
        fromUserId: String,
        fromUsername: String,
        fromDisplay: String,
        fromDeviceId: String,
        fromDeviceName: String,
        fileName: String,
        sizeBytes: Long,
        shaExpected: String,
        quickToken: String,
        path: TransferPath,
        autoHint: Boolean,
    ) {
        if (transferId.isBlank() || !seenOfferIds.add(transferId) || incomingStates.containsKey(transferId)) return
        if (seenOfferIds.size > 300) seenOfferIds.clear().also { seenOfferIds.add(transferId) }

        val driveStorage = appContext?.let { ctx ->
            val dir = File(ctx.cacheDir, "rx_parts").apply { mkdirs() }
            DriveResumeStorage(
                rxPartsDir = dir,
                senderDeviceId = fromDeviceId,
                fileName = fileName,
                totalBytes = sizeBytes,
                expectedHash = shaExpected,
            )
        }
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
            tempFile = driveStorage?.partFile,
            driveStorage = driveStorage,
            receivedBytes = driveStorage?.initialCompletedBytes() ?: 0L,
        )
        incomingStates[transferId] = state

        val isQuickDrop = quickToken.isNotBlank()
        val shouldAutoAccept = isQuickDrop || (autoHint && (fromUserId != userProfile.userId || settings.autoAcceptOwnDevices))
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

    fun handleFcmIncomingOffer(data: Map<String, String>) {
        if (showOnboarding) return
        val transferId = data["transferId"].orEmpty()
        if (transferId.isBlank()) return
        ensureHeadlessReady()
        scope.launch(Dispatchers.Main.immediate) {
            val fileSize = data["fileSizeBytes"]?.toLongOrNull() ?: 0L
            val path = runCatching { TransferPath.valueOf(data["transferPath"].orEmpty()) }
                .getOrDefault(TransferPath.LAN_DIRECT)
            registerIncomingOffer(
                transferId = transferId,
                fromUserId = data["fromUserId"].orEmpty(),
                fromUsername = data["fromUsername"].orEmpty(),
                fromDisplay = data["fromDisplayName"].orEmpty().ifBlank { data["fromUsername"].orEmpty() },
                fromDeviceId = data["fromDeviceId"].orEmpty(),
                fromDeviceName = data["fromDeviceName"].orEmpty().ifBlank { "Peer Device" },
                fileName = data["fileName"].orEmpty().ifBlank { "incoming_file.bin" },
                sizeBytes = fileSize,
                shaExpected = data["sha256Expected"].orEmpty(),
                quickToken = data["quickToken"].orEmpty(),
                path = path,
                autoHint = data["autoAcceptHint"] == "true",
            )
        }
    }

    fun ensureHeadlessReady() {
        if (showOnboarding) return
        if (authToken.isNullOrBlank() && refreshToken.isNullOrBlank()) return
        ensureLanTransportStarted()
        scope.launch {
            if (!isBackendConnected) {
                resumeAuthenticatedSession()
            } else {
                ensureLiveWsReady()
            }
        }
    }

    fun setFcmPushEnabled(enabled: Boolean) {
        settings = settings.copy(fcmPushEnabled = enabled)
        sessionPrefs.saveFcmPushEnabled(enabled)
        if (enabled) {
            syncFcmTokenAsync()
            showMessage("FCM High-Priority Push enabled")
        } else {
            fcmPushActiveOnServer = false
            showMessage("FCM Push paused")
        }
    }

    fun setAlwaysReadyBackground(enabled: Boolean) {
        settings = settings.copy(alwaysReadyEnabled = enabled)
        sessionPrefs.saveAlwaysReadyEnabled(enabled)
        val hasCreds = !showOnboarding && (!authToken.isNullOrBlank() || !refreshToken.isNullOrBlank())
        appContext?.let { TrustDropAppHolder.syncAlwaysReadyService(it, enabled, hasCreds) }
        showMessage(
            if (enabled) "Always Ready enabled — TrustDrop listens quietly in the background"
            else "Always Ready background service paused",
        )
    }

    fun syncFcmTokenAsync(overrideToken: String? = null) {
        val ctx = appContext ?: return
        if (!settings.fcmPushEnabled && overrideToken.isNullOrBlank()) return
        if (showOnboarding || (authToken.isNullOrBlank() && refreshToken.isNullOrBlank())) return
        val cached = overrideToken?.takeIf { it.isNotBlank() } ?: sessionPrefs.load().fcmToken
        if (!cached.isNullOrBlank()) {
            scope.launch {
                runCatching {
                    val configured = executeAuthed { tok -> api.registerPushToken(settings.backendUrl, tok, cached) }
                    fcmPushActiveOnServer = configured
                }
            }
            return
        }
        if (!TrustDropAppHolder.hasConfiguredFirebaseApp(ctx)) return
        runCatching {
            FirebaseMessaging.getInstance().token.addOnSuccessListener { fcmTok ->
                if (!fcmTok.isNullOrBlank()) {
                    sessionPrefs.saveFcmToken(fcmTok)
                    scope.launch {
                        runCatching {
                            val configured = executeAuthed { tok -> api.registerPushToken(settings.backendUrl, tok, fcmTok) }
                            fcmPushActiveOnServer = configured
                        }
                    }
                }
            }
        }
    }

    fun fetchRecoveryStatusAsync() {
        if (showOnboarding || (authToken.isNullOrBlank() && refreshToken.isNullOrBlank())) return
        scope.launch {
            runCatching { executeAuthed { tok -> api.getRecoveryStatus(settings.backendUrl, tok) } }
                .onSuccess { status ->
                    hasRecoveryKeyOnServer = status.hasRecoveryKey
                    passkeyCount = status.passkeyCount
                    sessionPrefs.savePasskeyCount(status.passkeyCount)
                    if (!status.googleEmail.isNullOrBlank() || linkedGoogleEmail != null) {
                        linkedGoogleEmail = status.googleEmail
                        sessionPrefs.saveLinkedGoogleEmail(status.googleEmail)
                    }
                }
        }
    }

    fun rotateRecoveryKey() {
        if (!isBackendConnected) {
            showError("Connect to TrustDrop before generating a Recovery Key")
            return
        }
        scope.launch {
            restoreBusy = true
            runCatching { executeAuthed { tok -> api.rotateRecoveryKey(settings.backendUrl, tok) } }
                .onSuccess { (key, qr) ->
                    currentRecoveryKey = key
                    recoveryKeyQrPayload = qr
                    hasRecoveryKeyOnServer = true
                    sessionPrefs.saveRecoveryKeyPreview(key)
                    showMessage("New Recovery Key generated — save or print QR securely")
                }
                .onFailure { err ->
                    showError("Failed rotating recovery key: ${friendlyThrowable(err)}")
                }
            restoreBusy = false
        }
    }

    fun clearRestoreError() {
        restoreError = null
    }

    fun recoverAccountWithKey(
        usernameOrHandle: String,
        recoveryKey: String,
        deviceName: String,
        isTv: Boolean = false,
        onSuccess: () -> Unit = {},
    ) {
        val cleanHandle = usernameOrHandle.trim()
        val cleanKey = recoveryKey.trim()
        val cleanDev = deviceName.trim().ifBlank { if (isTv) "Android TV" else "My Android Phone" }
        if (cleanHandle.isBlank() || cleanKey.length < 16) {
            restoreError = "Enter your @username and full Recovery Key (TD-REC-...)"
            return
        }
        scope.launch {
            restoreBusy = true
            restoreError = null
            val url = settings.backendUrl
            val res = runCatching {
                api.recoverWithKey(
                    serverUrl = url,
                    usernameOrHandle = cleanHandle,
                    recoveryKey = cleanKey,
                    deviceName = cleanDev,
                    deviceType = if (isTv) DeviceType.ANDROID_TV else DeviceType.PHONE,
                    publicKeyBase64 = keyManager.getOrCreatePublicKeyBase64(),
                )
            }
            res.onSuccess { auth ->
                applyAuthenticatedSession(auth, url = url)
                showMessage("Welcome back, ${auth.user.username}!")
                onSuccess()
            }.onFailure { err ->
                restoreError = friendlyThrowable(err, "Recovery failed")
            }
            restoreBusy = false
        }
    }

    fun startApproveFromOtherDevice(
        deviceName: String,
        isTv: Boolean = false,
        onRestored: () -> Unit = {},
    ) {
        val cleanDev = deviceName.trim().ifBlank { if (isTv) "Android TV" else "My Android Phone" }
        deviceLinkPollJob?.cancel()
        scope.launch {
            restoreBusy = true
            restoreError = null
            deviceLinkStatusText = "Creating link code…"
            val res = runCatching {
                api.startDeviceLink(
                    serverUrl = settings.backendUrl,
                    deviceName = cleanDev,
                    deviceType = if (isTv) DeviceType.ANDROID_TV else DeviceType.PHONE,
                    publicKeyBase64 = keyManager.getOrCreatePublicKeyBase64(),
                )
            }
            res.onSuccess { info ->
                deviceLinkSession = info
                deviceLinkStatusText = "Waiting for approval from your signed-in device…"
                deviceLinkPollJob = scope.launch {
                    repeat(150) {
                        delay(2_000L)
                        val poll = runCatching {
                            api.pollDeviceLink(settings.backendUrl, info.linkId, info.linkToken)
                        }.getOrNull() ?: return@repeat
                        if (poll.status == "APPROVED" && !poll.token.isNullOrBlank() && poll.user != null && poll.device != null) {
                            applyAuthenticatedSession(
                                AuthResult(
                                    token = poll.token,
                                    refreshToken = poll.refreshToken,
                                    user = poll.user,
                                    device = poll.device,
                                    deletionCancelledOnLogin = poll.deletionCancelledOnLogin,
                                    previousDeletionScheduledFor = poll.previousDeletionScheduledFor,
                                ),
                                url = settings.backendUrl,
                            )
                            deviceLinkSession = null
                            deviceLinkStatusText = "Restored!"
                            showMessage("Device approved & restored as ${poll.user.username}")
                            onRestored()
                            return@launch
                        }
                    }
                    deviceLinkStatusText = "Code expired — tap Refresh to generate a new code"
                }
            }.onFailure { err ->
                restoreError = friendlyThrowable(err, "Unable to start device link")
                deviceLinkStatusText = null
            }
            restoreBusy = false
        }
    }

    fun cancelDeviceLinkSession() {
        deviceLinkPollJob?.cancel()
        deviceLinkPollJob = null
        deviceLinkSession = null
        deviceLinkStatusText = null
    }

    fun approveOtherDevice(linkTokenOrCode: String, onSuccess: () -> Unit = {}) {
        val clean = linkTokenOrCode.trim()
        if (clean.length < 6) {
            showError("Enter a valid 6-digit link code or scan a device QR")
            return
        }
        scope.launch {
            runCatching { executeAuthed { tok -> api.approveDeviceLink(settings.backendUrl, tok, clean) } }
                .onSuccess { dev ->
                    myDevices = myDevices.filterNot { it.deviceId == dev.deviceId } + dev
                    showMessage("Approved ${dev.name} into your TrustDrop account")
                    onSuccess()
                }
                .onFailure { err ->
                    showError("Approval failed: ${friendlyThrowable(err)}")
                }
        }
    }

    fun registerPasskey(activityContext: Context, onSuccess: () -> Unit = {}) {
        if (!isBackendConnected) {
            showError("Connect to backend first to save a Passkey")
            return
        }
        scope.launch {
            restoreBusy = true
            restoreError = null
            runCatching {
                val opts = executeAuthed { tok -> api.getPasskeyRegisterOptions(settings.backendUrl, tok) }
                val regJson = PasskeyManager.createPasskey(activityContext, opts.optionsJson).getOrThrow()
                val ok = executeAuthed { tok -> api.verifyPasskeyRegister(settings.backendUrl, tok, opts.challengeId, regJson) }
                if (!ok) error("Server rejected passkey registration")
                ok
            }.onSuccess {
                passkeyCount += 1
                sessionPrefs.savePasskeyCount(passkeyCount)
                showMessage("Passkey saved! You can now 1-tap restore after uninstall")
                onSuccess()
            }.onFailure { err ->
                val msg = "Passkey setup: ${friendlyThrowable(err)}"
                restoreError = msg
                showError(msg)
            }
            restoreBusy = false
        }
    }

    fun requestDataDeletion(
        scopeType: String,
        confirmUsername: String?,
        reason: String?,
        feedback: String?,
        onCompleted: (DataDeletionResult) -> Unit = {},
    ) {
        if (!isBackendConnected) {
            showError("Connect to TrustDrop before submitting a deletion request")
            return
        }
        scope.launch {
            restoreBusy = true
            restoreError = null
            val url = settings.backendUrl
            runCatching {
                executeAuthed { tok ->
                    api.requestDataDeletion(
                        serverUrl = url,
                        token = tok,
                        scope = scopeType,
                        confirmUsername = confirmUsername,
                        reason = reason,
                        feedback = feedback,
                    )
                }
            }.onSuccess { receipt ->
                lastDeletionReceipt = receipt
                if (!receipt.scheduledForPermanentDeletion && !receipt.accountDeleted) {
                    transferHistory = emptyList()
                    notifications = emptyList()
                    showMessage("Deleted ${receipt.deletedHistoryCount} history items & alerts (Ref: ${receipt.requestId})")
                }
                onCompleted(receipt)
            }.onFailure { err ->
                val msg = friendlyThrowable(err, "Deletion request failed")
                restoreError = msg
                showError(msg)
            }
            restoreBusy = false
        }
    }

    fun finalizeScheduledAccountDeletion() {
        val scheduledDate = lastDeletionReceipt?.deletionScheduledFor?.take(10)?.ifBlank { null }
        appContext?.let { TrustDropAppHolder.syncAlwaysReadyService(it, enabled = false, hasSession = false) }
        periodicSyncJob?.cancel()
        periodicSyncJob = null
        stopLanTransport()
        closeWebSocket()
        sessionPrefs.clearAuth()
        authToken = null
        refreshToken = null
        tokenIssuedAtMs = 0L
        currentDeviceId = ""
        currentRecoveryKey = null
        recoveryKeyQrPayload = null
        fcmPushActiveOnServer = false
        passkeyCount = 0
        linkedGoogleEmail = null
        scope.launch { PasskeyManager.signOutGoogle(appContext) }
        isBackendConnected = false
        wsConnected = false
        contacts = emptyList()
        groups = emptyList()
        activeTransfers = emptyList()
        transferHistory = emptyList()
        notifications = emptyList()
        myDevices = myDevices.filter { it.isCurrentDevice }
        userProfile = userProfile.copy(userId = "", inviteCode = "")
        backendStatusText = "Deletion Scheduled (30 Days)"
        showOnboarding = true
        showMessage(
            if (scheduledDate != null) {
                "Account scheduled for deletion on $scheduledDate. Log back in within 30 days to cancel."
            } else {
                "Account scheduled for deletion in 30 days. Log back in anytime to cancel."
            },
        )
    }

    fun signInWithPasskey(
        activityContext: Context,
        usernameOrHandle: String?,
        deviceName: String,
        isTv: Boolean = false,
        onSuccess: () -> Unit = {},
    ) {
        val cleanDev = deviceName.trim().ifBlank { if (isTv) "Android TV" else "My Android Phone" }
        scope.launch {
            restoreBusy = true
            restoreError = null
            val url = settings.backendUrl
            runCatching {
                val opts = api.getPasskeyLoginOptions(url, usernameOrHandle?.trim()?.takeIf { it.isNotBlank() })
                val assertionJson = PasskeyManager.signInWithPasskey(activityContext, opts.optionsJson).getOrThrow()
                api.verifyPasskeyLogin(
                    serverUrl = url,
                    challengeId = opts.challengeId,
                    assertionJson = assertionJson,
                    deviceName = cleanDev,
                    deviceType = if (isTv) DeviceType.ANDROID_TV else DeviceType.PHONE,
                    publicKeyBase64 = keyManager.getOrCreatePublicKeyBase64(),
                )
            }.onSuccess { auth ->
                applyAuthenticatedSession(auth, url = url)
                showMessage("Signed in via Passkey as ${auth.user.username}")
                onSuccess()
            }.onFailure { err ->
                restoreError = friendlyThrowable(err, "Passkey sign-in unavailable")
            }
            restoreBusy = false
        }
    }

    fun signInWithGoogle(
        activityContext: Context,
        deviceName: String = "My Android Phone",
        onSuccess: () -> Unit = {},
    ) {
        val cleanDev = deviceName.trim().ifBlank { "My Android Phone" }
        scope.launch {
            restoreBusy = true
            onboardingRegistering = true
            restoreError = null
            restoreRealtimePrimaryIfStuckOnVercel()
            val googleRes = PasskeyManager.signInWithGoogle(activityContext)
            val gs = googleRes.getOrElse { err ->
                restoreBusy = false
                onboardingRegistering = false
                val msg = friendlyThrowable(err, "Google Sign-In cancelled")
                restoreError = msg
                showError(msg)
                return@launch
            }
            val pubKey = keyManager.getOrCreatePublicKeyBase64()
            var targetUrl = settings.backendUrl
            var authAttempt = runCatching {
                api.signInWithGoogle(
                    serverUrl = targetUrl,
                    idToken = gs.idToken,
                    deviceName = cleanDev,
                    deviceType = DeviceType.PHONE,
                    publicKeyBase64 = pubKey,
                    displayName = gs.displayName,
                )
            }
            if (authAttempt.isFailure && tryPromoteBackupServer(allowHttpOnlyServer = true)) {
                targetUrl = settings.backendUrl
                authAttempt = runCatching {
                    api.signInWithGoogle(
                        serverUrl = targetUrl,
                        idToken = gs.idToken,
                        deviceName = cleanDev,
                        deviceType = DeviceType.PHONE,
                        publicKeyBase64 = pubKey,
                        displayName = gs.displayName,
                    )
                }
            }
            authAttempt.onSuccess { auth ->
                applyAuthenticatedSession(auth, url = targetUrl)
                val emailLabel = auth.googleEmail ?: gs.email ?: "Google"
                showMessage(
                    if (auth.isNewAccount) {
                        "Created TrustDrop account (${auth.user.username}) with $emailLabel"
                    } else {
                        "Signed in to ${auth.user.username} via $emailLabel"
                    },
                )
                onSuccess()
            }.onFailure { err ->
                val msg = friendlyThrowable(err, "Google Sign-In failed")
                restoreError = msg
                showError(msg)
            }
            restoreBusy = false
            onboardingRegistering = false
        }
    }

    fun linkGoogleAccount(
        activityContext: Context,
        onSuccess: () -> Unit = {},
    ) {
        if (!isBackendConnected) {
            val currentDevName = myDevices.firstOrNull { it.isCurrentDevice }?.name ?: "My Android Phone"
            signInWithGoogle(activityContext, deviceName = currentDevName, onSuccess = onSuccess)
            return
        }
        scope.launch {
            restoreBusy = true
            restoreError = null
            runCatching {
                val gs = PasskeyManager.signInWithGoogle(activityContext).getOrThrow()
                executeAuthed { tok ->
                    api.linkGoogleAccount(settings.backendUrl, tok, gs.idToken, mergeExisting = true)
                }
            }.onSuccess { res ->
                val mergedAuth = res.authResult
                if (res.merged && mergedAuth != null) {
                    applyAuthenticatedSession(mergedAuth, url = settings.backendUrl)
                    showMessage("Signed in & mapped data to ${res.googleEmail} (${mergedAuth.user.username})")
                } else {
                    linkedGoogleEmail = res.googleEmail
                    sessionPrefs.saveLinkedGoogleEmail(res.googleEmail)
                    showMessage("Linked ${res.googleEmail} — your data & devices now sync with Google")
                }
                onSuccess()
            }.onFailure { err ->
                val msg = friendlyThrowable(err, "Failed linking Google account")
                restoreError = msg
                showError(msg)
            }
            restoreBusy = false
        }
    }

    fun markAllNotificationsRead() {
        notifications = notifications.map { it.copy(unread = false) }
        if (isBackendConnected) {
            scope.launch {
                runCatching { executeAuthed { tok -> api.markAllNotificationsRead(settings.backendUrl, tok) } }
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
