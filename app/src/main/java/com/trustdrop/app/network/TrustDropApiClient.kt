package com.trustdrop.app.network

import com.trustdrop.app.data.AppNotification
import com.trustdrop.app.data.ContactStatus
import com.trustdrop.app.data.DataDeletionResult
import com.trustdrop.app.data.DeviceLinkPollResult
import com.trustdrop.app.data.DeviceLinkStartInfo
import com.trustdrop.app.data.DeviceType
import com.trustdrop.app.data.GroupMember
import com.trustdrop.app.data.GroupRole
import com.trustdrop.app.data.NotificationKind
import com.trustdrop.app.data.PasskeyChallengeOptions
import com.trustdrop.app.data.QuickDropPeer
import com.trustdrop.app.data.QuickDropSession
import com.trustdrop.app.data.RecoveryStatusInfo
import com.trustdrop.app.data.SharedDeviceMember
import com.trustdrop.app.data.TransferDirection
import com.trustdrop.app.data.TransferHistoryItem
import com.trustdrop.app.data.TransferPath
import com.trustdrop.app.data.TransferPermission
import com.trustdrop.app.data.TransferState
import com.trustdrop.app.data.TrustGroup
import com.trustdrop.app.data.TrustedContact
import com.trustdrop.app.data.TvPairPollResult
import com.trustdrop.app.data.TvPairSessionStart
import com.trustdrop.app.data.UserDevice
import com.trustdrop.app.data.UserProfile
import com.trustdrop.app.ui.theme.TrustDropColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

data class GoogleLinkResult(
    val googleEmail: String,
    val merged: Boolean = false,
    val mergedFromUsername: String? = null,
    val authResult: AuthResult? = null,
)

data class AuthResult(
    val token: String,
    val refreshToken: String? = null,
    val expiresInSeconds: Int = 900,
    val user: UserProfile,
    val device: UserDevice,
    val recoveryKey: String? = null,
    val googleEmail: String? = null,
    val isNewAccount: Boolean = false,
    val deletionCancelledOnLogin: Boolean = false,
    val previousDeletionScheduledFor: String? = null,
)

data class RefreshedTokenPair(
    val token: String,
    val refreshToken: String,
    val expiresInSeconds: Int,
)

data class UsernameCheckResult(
    val normalized: String,
    val valid: Boolean,
    val available: Boolean,
    val reason: String? = null,
)

data class IceServerSpec(
    val urls: List<String>,
    val username: String? = null,
    val credential: String? = null,
)

class ApiException(val statusCode: Int, message: String) : Exception(message)

class TrustDropApiClient {
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .writeTimeout(25, TimeUnit.SECONDS)
        .pingInterval(25, TimeUnit.SECONDS)
        .build()

    // Secondary PaaS hosts (e.g. Render Free) take ~50s to cold-start from sleep.
    private val wakeClient = client.newBuilder()
        .connectTimeout(25, TimeUnit.SECONDS)
        .readTimeout(70, TimeUnit.SECONDS)
        .callTimeout(75, TimeUnit.SECONDS)
        .build()

    private fun normalizeBase(serverUrl: String): String {
        return serverUrl.trim().trimEnd('/').ifBlank { "https://3000-agrfsfzpytccx5pfvelbqk77cu.instabox.tech" }
    }

    private fun apiUrl(serverUrl: String, path: String): String {
        val base = normalizeBase(serverUrl)
        return if (base.endsWith("/api/v1")) "$base$path" else "$base/api/v1$path"
    }

    private fun wsUrl(serverUrl: String): String {
        val base = normalizeBase(serverUrl).removeSuffix("/api/v1")
        val schemeBase = when {
            base.startsWith("https://", ignoreCase = true) -> "wss://" + base.removePrefix("https://")
            base.startsWith("http://", ignoreCase = true) -> "ws://" + base.removePrefix("http://")
            else -> "ws://$base"
        }
        return "$schemeBase/ws"
    }

    private suspend fun executeJson(
        serverUrl: String,
        path: String,
        method: String = "GET",
        token: String? = null,
        body: JSONObject? = null,
        httpClient: OkHttpClient = client,
    ): JSONObject = withContext(Dispatchers.IO) {
        val builder = Request.Builder().url(apiUrl(serverUrl, path))
        if (!token.isNullOrBlank()) {
            builder.addHeader("Authorization", "Bearer $token")
        }
        val reqBody = body?.toString()?.toRequestBody(jsonMedia)
        when (method) {
            "POST" -> builder.post(reqBody ?: "{}".toRequestBody(jsonMedia))
            "PATCH" -> builder.patch(reqBody ?: "{}".toRequestBody(jsonMedia))
            "DELETE" -> if (reqBody != null) builder.delete(reqBody) else builder.delete()
            else -> builder.get()
        }
        httpClient.newCall(builder.build()).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            val obj = runCatching {
                if (raw.isBlank()) JSONObject() else JSONObject(raw)
            }.getOrElse { JSONObject() }
            if (!resp.isSuccessful) {
                val parsedErr = obj.optString("error").trim()
                val msg = when {
                    parsedErr.isNotEmpty() && !parsedErr.equals("something went wrong", ignoreCase = true) -> parsedErr
                    resp.code == 401 -> "Session expired — refreshing credentials"
                    resp.code == 429 -> "Too many requests — please wait a moment"
                    resp.code == 502 || resp.code == 503 || resp.code == 504 ->
                        "Server is waking up or temporarily unavailable (HTTP ${resp.code})"
                    else -> "Server request failed (HTTP ${resp.code})"
                }
                throw ApiException(resp.code, msg)
            }
            obj
        }
    }

    suspend fun checkHealth(serverUrl: String): Boolean {
        val res = executeJson(serverUrl, "/health", httpClient = wakeClient)
        return res.optString("status") == "ok" && res.optBoolean("dbConnected", true)
    }

    suspend fun suggestUsername(serverUrl: String): String {
        val res = executeJson(serverUrl, "/usernames/suggest")
        return res.getString("username")
    }

    suspend fun checkUsername(serverUrl: String, username: String): UsernameCheckResult {
        val enc = URLEncoder.encode(username, "UTF-8")
        val res = executeJson(serverUrl, "/usernames/check?username=$enc")
        return UsernameCheckResult(
            normalized = res.optString("normalized", username),
            valid = res.optBoolean("valid", false),
            available = res.optBoolean("available", false),
            reason = res.optString("reason").takeIf { it.isNotBlank() },
        )
    }

    suspend fun register(
        serverUrl: String,
        username: String,
        displayName: String,
        deviceName: String,
        deviceType: DeviceType = DeviceType.PHONE,
        publicKeyBase64: String,
    ): AuthResult {
        val body = JSONObject()
            .put("username", username)
            .put("displayName", displayName)
            .put("deviceName", deviceName)
            .put("deviceType", deviceType.name)
            .put("publicKey", publicKeyBase64)
        val res = executeJson(serverUrl, "/auth/register", method = "POST", body = body)
        return AuthResult(
            token = res.getString("token"),
            refreshToken = res.optString("refreshToken").takeIf { it.isNotBlank() && it != "null" },
            expiresInSeconds = res.optInt("expiresInSeconds", 900),
            user = parseUser(res.getJSONObject("user")),
            device = parseDevice(res.getJSONObject("device"), isCurrentOverride = true),
            recoveryKey = res.optString("recoveryKey").takeIf { it.isNotBlank() && it != "null" },
        )
    }

    suspend fun challengeAndVerify(
        serverUrl: String,
        deviceId: String,
        signer: (String) -> String,
    ): AuthResult {
        val chal = executeJson(
            serverUrl,
            "/auth/challenge",
            method = "POST",
            body = JSONObject().put("deviceId", deviceId),
        )
        val challengeId = chal.getString("challengeId")
        val nonce = chal.getString("nonce")
        val signature = signer(nonce)
        val ver = executeJson(
            serverUrl,
            "/auth/verify",
            method = "POST",
            body = JSONObject().put("challengeId", challengeId).put("signature", signature),
        )
        return AuthResult(
            token = ver.getString("token"),
            refreshToken = ver.optString("refreshToken").takeIf { it.isNotBlank() && it != "null" },
            expiresInSeconds = ver.optInt("expiresInSeconds", 900),
            user = parseUser(ver.getJSONObject("user")),
            device = parseDevice(ver.getJSONObject("device"), isCurrentOverride = true),
            deletionCancelledOnLogin = ver.optBoolean("deletionCancelledOnLogin", false),
            previousDeletionScheduledFor = ver.optString("previousDeletionScheduledFor").takeIf { it.isNotBlank() && it != "null" },
        )
    }

    suspend fun refreshTokens(serverUrl: String, refreshToken: String): RefreshedTokenPair {
        val res = executeJson(
            serverUrl,
            "/auth/refresh",
            method = "POST",
            body = JSONObject().put("refreshToken", refreshToken),
        )
        return RefreshedTokenPair(
            token = res.getString("token"),
            refreshToken = res.getString("refreshToken"),
            expiresInSeconds = res.optInt("expiresInSeconds", 900),
        )
    }

    suspend fun logout(serverUrl: String, token: String) {
        executeJson(serverUrl, "/auth/logout", method = "POST", token = token)
    }

    suspend fun getMe(serverUrl: String, token: String): Pair<UserProfile, List<UserDevice>> {
        val res = executeJson(serverUrl, "/auth/me", token = token)
        val user = parseUser(res.getJSONObject("user"))
        val devs = parseDevices(res.optJSONArray("devices"))
        return user to devs
    }

    suspend fun updateProfile(
        serverUrl: String,
        token: String,
        username: String? = null,
        displayName: String? = null,
    ): UserProfile {
        val body = JSONObject()
        if (username != null) body.put("username", username)
        if (displayName != null) body.put("displayName", displayName)
        val res = executeJson(serverUrl, "/auth/profile", method = "PATCH", token = token, body = body)
        return parseUser(res.getJSONObject("user"))
    }

    suspend fun rotateInviteCode(serverUrl: String, token: String): String {
        val res = executeJson(serverUrl, "/auth/invite-code/rotate", method = "POST", token = token)
        return res.getString("inviteCode")
    }

    suspend fun registerPushToken(serverUrl: String, token: String, fcmToken: String): Boolean {
        val res = executeJson(
            serverUrl,
            "/devices/push-token",
            method = "POST",
            token = token,
            body = JSONObject().put("fcmToken", fcmToken),
        )
        return res.optBoolean("fcmConfigured", false)
    }

    suspend fun clearPushToken(serverUrl: String, token: String) {
        executeJson(serverUrl, "/devices/push-token", method = "DELETE", token = token)
    }

    suspend fun getRecoveryStatus(serverUrl: String, token: String): RecoveryStatusInfo {
        val res = executeJson(serverUrl, "/auth/recovery-status", token = token)
        return RecoveryStatusInfo(
            hasRecoveryKey = res.optBoolean("hasRecoveryKey", false),
            recoveryKeyUpdatedAt = res.optString("recoveryKeyUpdatedAt").takeIf { it.isNotBlank() && it != "null" },
            passkeyCount = res.optInt("passkeyCount", 0),
            googleEmail = res.optString("googleEmail").takeIf { it.isNotBlank() && it != "null" },
        )
    }

    suspend fun signInWithGoogle(
        serverUrl: String,
        idToken: String,
        deviceName: String,
        deviceType: DeviceType = DeviceType.PHONE,
        publicKeyBase64: String,
        preferredUsername: String? = null,
        displayName: String? = null,
    ): AuthResult {
        val body = JSONObject()
            .put("idToken", idToken)
            .put("deviceName", deviceName)
            .put("deviceType", deviceType.name)
            .put("publicKey", publicKeyBase64)
        if (!preferredUsername.isNullOrBlank()) body.put("preferredUsername", preferredUsername.trim())
        if (!displayName.isNullOrBlank()) body.put("displayName", displayName.trim())
        val res = executeJson(serverUrl, "/auth/google", method = "POST", body = body)
        return AuthResult(
            token = res.getString("token"),
            refreshToken = res.optString("refreshToken").takeIf { it.isNotBlank() && it != "null" },
            expiresInSeconds = res.optInt("expiresInSeconds", 900),
            user = parseUser(res.getJSONObject("user")),
            device = parseDevice(res.getJSONObject("device"), isCurrentOverride = true),
            recoveryKey = res.optString("recoveryKey").takeIf { it.isNotBlank() && it != "null" },
            googleEmail = res.optString("googleEmail").takeIf { it.isNotBlank() && it != "null" },
            isNewAccount = res.optBoolean("isNewAccount", false),
            deletionCancelledOnLogin = res.optBoolean("deletionCancelledOnLogin", false),
            previousDeletionScheduledFor = res.optString("previousDeletionScheduledFor").takeIf { it.isNotBlank() && it != "null" },
        )
    }

    suspend fun linkGoogleAccount(
        serverUrl: String,
        token: String,
        idToken: String,
        mergeExisting: Boolean = true,
    ): GoogleLinkResult {
        val body = JSONObject()
            .put("idToken", idToken)
            .put("mergeExisting", mergeExisting)
        val res = executeJson(serverUrl, "/auth/google/link", method = "POST", token = token, body = body)
        val email = res.optString("googleEmail").takeIf { it.isNotBlank() && it != "null" }
            ?: error("Google email missing from server response")
        val merged = res.optBoolean("merged", false)
        val authResult = if (merged && res.has("token") && res.has("user") && res.has("device")) {
            AuthResult(
                token = res.getString("token"),
                refreshToken = res.optString("refreshToken").takeIf { it.isNotBlank() && it != "null" },
                expiresInSeconds = res.optInt("expiresInSeconds", 900),
                user = parseUser(res.getJSONObject("user")),
                device = parseDevice(res.getJSONObject("device"), isCurrentOverride = true),
                googleEmail = email,
                deletionCancelledOnLogin = res.optBoolean("deletionCancelledOnLogin", false),
                previousDeletionScheduledFor = res.optString("previousDeletionScheduledFor").takeIf { it.isNotBlank() && it != "null" },
            )
        } else null
        return GoogleLinkResult(
            googleEmail = email,
            merged = merged,
            mergedFromUsername = res.optString("mergedFromUsername").takeIf { it.isNotBlank() && it != "null" },
            authResult = authResult,
        )
    }

    suspend fun rotateRecoveryKey(serverUrl: String, token: String): Pair<String, String> {
        val res = executeJson(serverUrl, "/auth/recovery-key/rotate", method = "POST", token = token)
        return res.getString("recoveryKey") to res.getString("qrPayload")
    }

    suspend fun recoverWithKey(
        serverUrl: String,
        usernameOrHandle: String,
        recoveryKey: String,
        deviceName: String,
        deviceType: DeviceType = DeviceType.PHONE,
        publicKeyBase64: String,
    ): AuthResult {
        val body = JSONObject()
            .put("usernameOrHandle", usernameOrHandle)
            .put("recoveryKey", recoveryKey)
            .put("deviceName", deviceName)
            .put("deviceType", deviceType.name)
            .put("publicKey", publicKeyBase64)
        val res = executeJson(serverUrl, "/auth/recover", method = "POST", body = body)
        return AuthResult(
            token = res.getString("token"),
            refreshToken = res.optString("refreshToken").takeIf { it.isNotBlank() && it != "null" },
            expiresInSeconds = res.optInt("expiresInSeconds", 900),
            user = parseUser(res.getJSONObject("user")),
            device = parseDevice(res.getJSONObject("device"), isCurrentOverride = true),
            deletionCancelledOnLogin = res.optBoolean("deletionCancelledOnLogin", false),
            previousDeletionScheduledFor = res.optString("previousDeletionScheduledFor").takeIf { it.isNotBlank() && it != "null" },
        )
    }

    suspend fun startDeviceLink(
        serverUrl: String,
        deviceName: String,
        deviceType: DeviceType = DeviceType.PHONE,
        publicKeyBase64: String,
    ): DeviceLinkStartInfo {
        val body = JSONObject()
            .put("deviceName", deviceName)
            .put("deviceType", deviceType.name)
            .put("publicKey", publicKeyBase64)
        val res = executeJson(serverUrl, "/auth/link/start", method = "POST", body = body)
        return DeviceLinkStartInfo(
            linkId = res.getString("linkId"),
            linkToken = res.getString("linkToken"),
            linkCode = res.getString("linkCode"),
            expiresAt = res.getString("expiresAt"),
            qrPayload = res.getString("qrPayload"),
        )
    }

    suspend fun pollDeviceLink(serverUrl: String, linkId: String, linkToken: String): DeviceLinkPollResult {
        val res = executeJson(
            serverUrl,
            "/auth/link/$linkId?linkToken=${URLEncoder.encode(linkToken, "UTF-8")}",
        )
        val status = res.optString("status", "PENDING")
        return if (status == "APPROVED") {
            DeviceLinkPollResult(
                status = status,
                token = res.optString("token").takeIf { it.isNotBlank() },
                refreshToken = res.optString("refreshToken").takeIf { it.isNotBlank() && it != "null" },
                user = res.optJSONObject("user")?.let(::parseUser),
                device = res.optJSONObject("device")?.let { parseDevice(it, isCurrentOverride = true) },
                deletionCancelledOnLogin = res.optBoolean("deletionCancelledOnLogin", false),
                previousDeletionScheduledFor = res.optString("previousDeletionScheduledFor").takeIf { it.isNotBlank() && it != "null" },
            )
        } else {
            DeviceLinkPollResult(status = status)
        }
    }

    suspend fun approveDeviceLink(serverUrl: String, token: String, linkTokenOrCode: String): UserDevice {
        val res = executeJson(
            serverUrl,
            "/auth/link/approve",
            method = "POST",
            token = token,
            body = JSONObject().put("linkTokenOrCode", linkTokenOrCode.trim()),
        )
        return parseDevice(res.getJSONObject("device"), isCurrentOverride = false)
    }

    suspend fun getPasskeyRegisterOptions(serverUrl: String, token: String): PasskeyChallengeOptions {
        val res = executeJson(serverUrl, "/auth/passkey/register/options", method = "POST", token = token)
        return PasskeyChallengeOptions(
            challengeId = res.getString("challengeId"),
            optionsJson = res.getJSONObject("options").toString(),
        )
    }

    suspend fun verifyPasskeyRegister(
        serverUrl: String,
        token: String,
        challengeId: String,
        registrationJson: String,
    ): Boolean {
        val body = JSONObject()
            .put("challengeId", challengeId)
            .put("registrationJson", registrationJson)
        val res = executeJson(serverUrl, "/auth/passkey/register/verify", method = "POST", token = token, body = body)
        return res.optBoolean("registered", false)
    }

    suspend fun getPasskeyLoginOptions(serverUrl: String, usernameOrHandle: String? = null): PasskeyChallengeOptions {
        val body = JSONObject()
        if (!usernameOrHandle.isNullOrBlank()) body.put("usernameOrHandle", usernameOrHandle.trim())
        val res = executeJson(serverUrl, "/auth/passkey/login/options", method = "POST", body = body)
        return PasskeyChallengeOptions(
            challengeId = res.getString("challengeId"),
            optionsJson = res.getJSONObject("options").toString(),
        )
    }

    suspend fun verifyPasskeyLogin(
        serverUrl: String,
        challengeId: String,
        assertionJson: String,
        deviceName: String,
        deviceType: DeviceType = DeviceType.PHONE,
        publicKeyBase64: String,
    ): AuthResult {
        val body = JSONObject()
            .put("challengeId", challengeId)
            .put("assertionJson", assertionJson)
            .put("deviceName", deviceName)
            .put("deviceType", deviceType.name)
            .put("publicKey", publicKeyBase64)
        val res = executeJson(serverUrl, "/auth/passkey/login/verify", method = "POST", body = body)
        return AuthResult(
            token = res.getString("token"),
            refreshToken = res.optString("refreshToken").takeIf { it.isNotBlank() && it != "null" },
            expiresInSeconds = res.optInt("expiresInSeconds", 900),
            user = parseUser(res.getJSONObject("user")),
            device = parseDevice(res.getJSONObject("device"), isCurrentOverride = true),
            deletionCancelledOnLogin = res.optBoolean("deletionCancelledOnLogin", false),
            previousDeletionScheduledFor = res.optString("previousDeletionScheduledFor").takeIf { it.isNotBlank() && it != "null" },
        )
    }

    suspend fun requestDataDeletion(
        serverUrl: String,
        token: String,
        scope: String,
        confirmUsername: String? = null,
        reason: String? = null,
        feedback: String? = null,
    ): DataDeletionResult {
        val body = JSONObject().put("scope", scope)
        if (!confirmUsername.isNullOrBlank()) body.put("confirmUsername", confirmUsername.trim())
        if (!reason.isNullOrBlank()) body.put("reason", reason.trim())
        if (!feedback.isNullOrBlank()) body.put("feedback", feedback.trim())
        val res = executeJson(serverUrl, "/auth/delete-request", method = "POST", token = token, body = body)
        return DataDeletionResult(
            requestId = res.optString("requestId"),
            scope = res.optString("scope", scope),
            accountDeleted = res.optBoolean("accountDeleted", false),
            scheduledForPermanentDeletion = res.optBoolean("scheduledForPermanentDeletion", false),
            gracePeriodDays = res.optInt("gracePeriodDays", 30),
            deletionScheduledFor = res.optString("deletionScheduledFor").takeIf { it.isNotBlank() && it != "null" },
            deletedHistoryCount = res.optInt("deletedHistoryCount", 0),
            deletedNotificationCount = res.optInt("deletedNotificationCount", 0),
            processedAt = res.optString("processedAt"),
        )
    }

    suspend fun getDevices(serverUrl: String, token: String): List<UserDevice> {
        val res = executeJson(serverUrl, "/devices", token = token)
        return parseDevices(res.optJSONArray("devices"))
    }

    suspend fun renameDevice(serverUrl: String, token: String, deviceId: String, deviceName: String) {
        executeJson(
            serverUrl,
            "/devices/$deviceId",
            method = "PATCH",
            token = token,
            body = JSONObject().put("deviceName", deviceName),
        )
    }

    suspend fun revokeDevice(serverUrl: String, token: String, deviceId: String) {
        executeJson(serverUrl, "/devices/$deviceId/revoke", method = "POST", token = token)
    }

    suspend fun deleteDevice(serverUrl: String, token: String, deviceId: String) {
        executeJson(serverUrl, "/devices/$deviceId", method = "DELETE", token = token)
    }

    suspend fun claimTvPair(
        serverUrl: String,
        token: String,
        pairToken: String,
        tvName: String?,
    ): UserDevice {
        val body = JSONObject().put("pairToken", pairToken)
        if (!tvName.isNullOrBlank()) body.put("tvName", tvName.trim())
        val res = executeJson(serverUrl, "/devices/tv-pair/claim", method = "POST", token = token, body = body)
        return parseDevice(res.getJSONObject("device"))
    }

    suspend fun createTvPairSession(
        serverUrl: String,
        tvName: String,
        publicKeyBase64: String,
        shared: Boolean = true,
    ): TvPairSessionStart {
        val body = JSONObject()
            .put("tvName", tvName.trim().ifBlank { "Android TV" })
            .put("publicKey", publicKeyBase64)
            .put("shared", shared)
        val res = executeJson(serverUrl, "/devices/tv-pair/session", method = "POST", body = body)
        return TvPairSessionStart(
            pairToken = res.getString("pairToken"),
            tvDeviceId = res.getString("tvDeviceId"),
            tvName = tvName.trim().ifBlank { "Android TV" },
            shared = res.optBoolean("shared", shared),
            expiresAt = res.optString("expiresAt"),
            qrPayload = res.getString("qrPayload"),
        )
    }

    suspend fun pollTvPairSession(
        serverUrl: String,
        pairToken: String,
    ): TvPairPollResult {
        val res = executeJson(
            serverUrl,
            "/devices/tv-pair/session/${android.net.Uri.encode(pairToken)}",
        )
        return TvPairPollResult(
            status = res.optString("status", "PENDING"),
            userId = res.optString("userId").takeIf { it.isNotBlank() && it != "null" },
            deviceId = res.optString("deviceId").takeIf { it.isNotBlank() && it != "null" },
            tvName = res.optString("tvName").takeIf { it.isNotBlank() && it != "null" },
            token = res.optString("token").takeIf { it.isNotBlank() && it != "null" },
            refreshToken = res.optString("refreshToken").takeIf { it.isNotBlank() && it != "null" },
            expiresInSeconds = res.optInt("expiresInSeconds", 604800),
        )
    }

    suspend fun createDeviceShareSession(
        serverUrl: String,
        token: String,
        deviceId: String,
    ): String {
        val res = executeJson(serverUrl, "/devices/$deviceId/share-session", method = "POST", token = token)
        return res.getString("qrPayload")
    }

    suspend fun shareDeviceWithUser(
        serverUrl: String,
        token: String,
        deviceId: String,
        usernameOrCode: String,
    ): SharedDeviceMember {
        val res = executeJson(
            serverUrl,
            "/devices/$deviceId/share",
            method = "POST",
            token = token,
            body = JSONObject().put("usernameOrCode", usernameOrCode.trim()),
        )
        val m = res.getJSONObject("sharedMember")
        return SharedDeviceMember(
            userId = m.getString("userId"),
            username = m.getString("username"),
            displayName = m.getString("displayName"),
            role = m.optString("role", "MEMBER"),
            createdAt = formatShortTimestamp(m.optString("createdAt")),
        )
    }

    suspend fun getDeviceSharedMembers(
        serverUrl: String,
        token: String,
        deviceId: String,
    ): List<SharedDeviceMember> {
        val res = executeJson(serverUrl, "/devices/$deviceId/shared", token = token)
        val arr = res.optJSONArray("sharedMembers") ?: JSONArray()
        return List(arr.length()) { idx ->
            val m = arr.getJSONObject(idx)
            SharedDeviceMember(
                userId = m.getString("userId"),
                username = m.getString("username"),
                displayName = m.getString("displayName"),
                role = m.optString("role", "MEMBER"),
                createdAt = formatShortTimestamp(m.optString("createdAt")),
            )
        }
    }

    suspend fun removeDeviceSharedMember(
        serverUrl: String,
        token: String,
        deviceId: String,
        targetUserId: String,
    ) {
        executeJson(serverUrl, "/devices/$deviceId/shared/$targetUserId", method = "DELETE", token = token)
    }

    suspend fun getContacts(serverUrl: String, token: String): List<TrustedContact> {
        val res = executeJson(serverUrl, "/contacts", token = token)
        val arr = res.optJSONArray("contacts") ?: JSONArray()
        return List(arr.length()) { idx -> parseContact(arr.getJSONObject(idx)) }
    }

    suspend fun sendContactRequest(serverUrl: String, token: String, query: String): TrustedContact {
        val res = executeJson(
            serverUrl,
            "/contacts/request",
            method = "POST",
            token = token,
            body = JSONObject().put("query", query),
        )
        return parseContact(res.getJSONObject("contact"))
    }

    suspend fun acceptContact(serverUrl: String, token: String, contactId: String) {
        executeJson(serverUrl, "/contacts/$contactId/accept", method = "POST", token = token)
    }

    suspend fun rejectContact(serverUrl: String, token: String, contactId: String) {
        executeJson(serverUrl, "/contacts/$contactId/reject", method = "POST", token = token)
    }

    suspend fun patchContact(
        serverUrl: String,
        token: String,
        contactId: String,
        nickname: String? = null,
        includeNickname: Boolean = false,
        isFavourite: Boolean? = null,
        transferPermission: TransferPermission? = null,
    ): String {
        val body = JSONObject()
        if (includeNickname) {
            body.put("nickname", nickname ?: JSONObject.NULL)
        }
        if (isFavourite != null) body.put("isFavourite", isFavourite)
        if (transferPermission != null) body.put("transferPermission", transferPermission.name)
        val res = executeJson(serverUrl, "/contacts/$contactId", method = "PATCH", token = token, body = body)
        return res.optString("status")
    }

    suspend fun deleteContact(serverUrl: String, token: String, contactId: String) {
        executeJson(serverUrl, "/contacts/$contactId", method = "DELETE", token = token)
    }

    suspend fun getGroups(serverUrl: String, token: String): List<TrustGroup> {
        val res = executeJson(serverUrl, "/groups", token = token)
        val arr = res.optJSONArray("groups") ?: JSONArray()
        return List(arr.length()) { idx -> parseGroup(arr.getJSONObject(idx)) }
    }

    suspend fun createGroup(
        serverUrl: String,
        token: String,
        name: String,
        description: String,
        memberUserIds: List<String>,
    ): TrustGroup {
        val body = JSONObject()
            .put("name", name)
            .put("description", description)
            .put("memberUserIds", JSONArray(memberUserIds))
        val res = executeJson(serverUrl, "/groups", method = "POST", token = token, body = body)
        return parseGroup(res.getJSONObject("group"))
    }

    suspend fun renameGroup(serverUrl: String, token: String, groupId: String, name: String) {
        executeJson(
            serverUrl,
            "/groups/$groupId",
            method = "PATCH",
            token = token,
            body = JSONObject().put("name", name),
        )
    }

    suspend fun addGroupMember(serverUrl: String, token: String, groupId: String, userId: String): TrustGroup {
        val res = executeJson(
            serverUrl,
            "/groups/$groupId/members",
            method = "POST",
            token = token,
            body = JSONObject().put("userId", userId),
        )
        return parseGroup(res.getJSONObject("group"))
    }

    suspend fun removeGroupMember(serverUrl: String, token: String, groupId: String, userId: String) {
        executeJson(serverUrl, "/groups/$groupId/members/$userId", method = "DELETE", token = token)
    }

    suspend fun getHistory(
        serverUrl: String,
        token: String,
        scopeDeviceOnly: Boolean = false,
    ): List<TransferHistoryItem> {
        val path = if (scopeDeviceOnly) "/transfers/history?scope=device" else "/transfers/history"
        val res = executeJson(serverUrl, path, token = token)
        return parseHistoryList(res.optJSONArray("history") ?: JSONArray())
    }

    internal fun parseHistoryList(arr: JSONArray): List<TransferHistoryItem> {
        return List(arr.length()) { idx ->
            val obj = arr.getJSONObject(idx)
            val bytes = obj.optLong("fileSizeBytes", -1L)
            val sizeLabel = if (bytes >= 0L) formatHumanBytes(bytes) else obj.optString("fileSizeLabel", "0 B")
            TransferHistoryItem(
                transferId = obj.getString("transferId"),
                fileName = obj.getString("fileName"),
                fileSizeLabel = sizeLabel,
                direction = if (obj.optString("direction") == "SENDING") {
                    TransferDirection.SENDING
                } else {
                    TransferDirection.RECEIVING
                },
                peerName = obj.optString("peerName", "Peer"),
                deviceName = obj.optString("deviceName", "Device"),
                path = runCatching { TransferPath.valueOf(obj.optString("path")) }
                    .getOrDefault(TransferPath.WEBRTC_P2P),
                state = runCatching {
                    val raw = obj.optString("status").ifBlank { obj.optString("state") }
                    TransferState.valueOf(raw)
                }.getOrDefault(TransferState.COMPLETED),
                sha256Verified = obj.optBoolean("sha256Verified", false),
                timestamp = formatShortTimestamp(obj.optString("timestamp")),
                localUri = obj.optString("localUri").takeIf { it.isNotBlank() && it != "null" },
            )
        }
    }

    suspend fun getNotifications(serverUrl: String, token: String): List<AppNotification> {
        val res = executeJson(serverUrl, "/notifications", token = token)
        return parseNotificationsList(res.optJSONArray("notifications") ?: JSONArray())
    }

    internal fun parseNotificationsList(arr: JSONArray): List<AppNotification> {
        return List(arr.length()) { idx ->
            val obj = arr.getJSONObject(idx)
            AppNotification(
                id = obj.getString("id"),
                kind = runCatching { NotificationKind.valueOf(obj.optString("kind")) }
                    .getOrDefault(NotificationKind.DEVICE_ALERT),
                title = obj.optString("title"),
                body = obj.optString("body"),
                timestamp = formatShortTimestamp(obj.optString("timestamp")),
                unread = obj.optBoolean("unread", false),
                relatedContactId = obj.optString("relatedContactId").takeIf { it.isNotBlank() && it != "null" },
            )
        }
    }

    suspend fun markAllNotificationsRead(serverUrl: String, token: String) {
        executeJson(serverUrl, "/notifications/read-all", method = "POST", token = token)
    }

    suspend fun createQuickDropSession(serverUrl: String, token: String): QuickDropSession {
        val res = executeJson(serverUrl, "/transfers/quick-session", method = "POST", token = token)
        return QuickDropSession(
            quickToken = res.getString("quickToken"),
            roomPhrase = res.optString("roomPhrase").takeIf { it.isNotBlank() && it != "null" },
            role = res.optString("role", "receive"),
            deviceId = res.getString("deviceId"),
            deviceName = res.optString("deviceName", "Device"),
            displayName = res.optString("displayName", "TrustDrop User"),
            username = res.optString("username", ""),
            expiresAt = res.optString("expiresAt"),
            qrPayload = res.getString("qrPayload"),
        )
    }

    suspend fun resolveQuickDropSession(serverUrl: String, token: String, quickToken: String): QuickDropPeer {
        val res = executeJson(
            serverUrl,
            "/transfers/quick-session/${android.net.Uri.encode(quickToken)}",
            token = token,
        )
        return QuickDropPeer(
            quickToken = res.getString("quickToken"),
            roomPhrase = res.optString("roomPhrase").takeIf { it.isNotBlank() && it != "null" },
            role = res.optString("role", "receive"),
            userId = res.getString("userId"),
            displayName = res.optString("displayName", "Quick Peer"),
            username = res.optString("username", ""),
            deviceId = res.getString("deviceId"),
            deviceName = res.optString("deviceName", "Device"),
            isOnline = res.optBoolean("isOnline", true),
            expiresAt = res.optString("expiresAt"),
        )
    }

    suspend fun getIceServers(serverUrl: String, token: String): List<IceServerSpec> {
        val res = executeJson(serverUrl, "/ice-servers", token = token)
        val arr = res.optJSONArray("iceServers") ?: return emptyList()
        return buildList {
            for (i in 0 until arr.length()) {
                val entry = arr.optJSONObject(i) ?: continue
                val urls = buildList {
                    val urlsArr = entry.optJSONArray("urls")
                    if (urlsArr != null) {
                        for (j in 0 until urlsArr.length()) {
                            val u = urlsArr.optString(j).trim()
                            if (u.isNotBlank()) add(u)
                        }
                    } else {
                        val single = entry.optString("urls").trim()
                        if (single.isNotBlank()) add(single)
                    }
                }
                if (urls.isNotEmpty()) {
                    add(
                        IceServerSpec(
                            urls = urls,
                            username = entry.optString("username").takeIf { it.isNotBlank() && it != "null" },
                            credential = entry.optString("credential").takeIf { it.isNotBlank() && it != "null" },
                        ),
                    )
                }
            }
        }
    }

    fun openWebSocket(
        serverUrl: String,
        token: String,
        onOpen: () -> Unit,
        onFrame: (JSONObject) -> Unit,
        onClosed: (code: Int, reason: String) -> Unit,
        onFailure: (Throwable) -> Unit,
    ): WebSocket {
        val req = Request.Builder()
            .url(wsUrl(serverUrl))
            .addHeader("Authorization", "Bearer $token")
            .build()
        return client.newWebSocket(
            req,
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    onOpen()
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    runCatching { JSONObject(text) }.onSuccess(onFrame)
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    onClosed(code, reason)
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    if (response?.code == 401) {
                        onFailure(ApiException(401, "WebSocket authentication rejected"))
                    } else {
                        onFailure(t)
                    }
                }
            },
        )
    }

    private fun parseUser(obj: JSONObject): UserProfile {
        return UserProfile(
            userId = obj.getString("userId"),
            username = obj.getString("username"),
            displayName = obj.getString("displayName"),
            inviteCode = obj.getString("inviteCode"),
            createdAt = formatShortTimestamp(obj.optString("createdAt")),
        )
    }

    internal fun parseDevices(arr: JSONArray?): List<UserDevice> {
        if (arr == null) return emptyList()
        return List(arr.length()) { idx -> parseDevice(arr.getJSONObject(idx)) }
    }

    private fun parseDevice(obj: JSONObject, isCurrentOverride: Boolean? = null): UserDevice {
        val type = runCatching { DeviceType.valueOf(obj.optString("type")) }.getOrDefault(DeviceType.PHONE)
        val isOnline = obj.optBoolean("isOnline", false)
        val isRevoked = obj.optBoolean("isRevoked", false)
        val rawLast = obj.optString("lastSeen", "")
        return UserDevice(
            deviceId = obj.getString("deviceId"),
            name = obj.getString("name"),
            type = type,
            isOnline = isOnline,
            lastSeen = when {
                isRevoked -> "Revoked"
                isOnline -> "Online"
                else -> formatShortTimestamp(rawLast).ifBlank { "Offline" }
            },
            registeredAt = formatShortTimestamp(obj.optString("registeredAt")).ifBlank { "Today" },
            publicKeyFingerprint = obj.optString("publicKeyFingerprint", "ED25519"),
            isCurrentDevice = isCurrentOverride ?: obj.optBoolean("isCurrentDevice", false),
            isRevoked = isRevoked,
            isOwner = obj.optBoolean("isOwner", true),
            isShared = obj.optBoolean("isShared", false),
        )
    }

    internal fun parseContact(obj: JSONObject): TrustedContact {
        val status = runCatching { ContactStatus.valueOf(obj.optString("status")) }
            .getOrDefault(ContactStatus.PENDING_OUTGOING)
        val permission = runCatching { TransferPermission.valueOf(obj.optString("permission")) }
            .getOrDefault(TransferPermission.ASK_EVERY_TIME)
        val nick = obj.optString("nickname").takeIf { it.isNotBlank() && it != "null" }
        return TrustedContact(
            contactId = obj.getString("contactId"),
            userId = obj.getString("userId"),
            username = obj.getString("username"),
            displayName = obj.getString("displayName"),
            nickname = nick,
            avatarColor = TrustDropColors.NeutralAvatarDark,
            isFavourite = obj.optBoolean("isFavourite", false),
            status = status,
            permission = permission,
            devices = parseDevices(obj.optJSONArray("devices")),
        )
    }

    internal fun parseGroup(obj: JSONObject): TrustGroup {
        val membersArr = obj.optJSONArray("members") ?: JSONArray()
        val members = List(membersArr.length()) { idx ->
            val m = membersArr.getJSONObject(idx)
            GroupMember(
                userId = m.getString("userId"),
                name = m.getString("name"),
                username = m.getString("username"),
                avatarColor = TrustDropColors.NeutralAvatarDark,
                role = runCatching { GroupRole.valueOf(m.optString("role")) }.getOrDefault(GroupRole.MEMBER),
                isOnline = m.optBoolean("isOnline", false),
                deviceCount = m.optInt("deviceCount", 0),
            )
        }
        return TrustGroup(
            groupId = obj.getString("groupId"),
            name = obj.getString("name"),
            description = obj.optString("description"),
            accentColor = TrustDropColors.NeutralAvatarDark,
            members = members,
            createdAt = formatShortTimestamp(obj.optString("createdAt")),
        )
    }

    private fun formatShortTimestamp(iso: String): String {
        if (iso.isBlank() || iso == "null") return "Just now"
        // Extract YYYY-MM-DD HH:MM concisely when ISO-8601
        val tIdx = iso.indexOf('T')
        return if (tIdx > 0 && iso.length >= tIdx + 6) {
            iso.substring(0, tIdx) + " " + iso.substring(tIdx + 1, tIdx + 6)
        } else {
            iso
        }
    }

    private fun formatHumanBytes(bytes: Long): String {
        return when {
            bytes < 1024L -> "$bytes B"
            bytes < 1024L * 1024L -> String.format("%.1f KB", bytes / 1024.0)
            bytes < 1024L * 1024L * 1024L -> String.format("%.1f MB", bytes / (1024.0 * 1024.0))
            else -> String.format("%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0))
        }
    }
}
