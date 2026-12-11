package com.trustdrop.app.data

import android.content.Context
import com.trustdrop.app.ui.theme.ThemeMode

data class PersistedSession(
    val serverUrl: String = DEFAULT_BACKEND_URL,
    val backupServerUrl: String = DEFAULT_BACKUP_BACKEND_URL,
    val authToken: String? = null,
    val refreshToken: String? = null,
    val userId: String? = null,
    val deviceId: String? = null,
    val username: String? = null,
    val displayName: String? = null,
    val inviteCode: String? = null,
    val themeMode: ThemeMode = ThemeMode.DARK,
    val saveRelativePath: String = DEFAULT_SAVE_RELATIVE_PATH,
    val saveTreeUri: String? = null,
    val saveTreeLabel: String = "",
    val fcmPushEnabled: Boolean = true,
    val alwaysReadyEnabled: Boolean = false,
    val fcmToken: String? = null,
    val savedRecoveryKeyPreview: String? = null,
    val passkeyRegisteredCount: Int = 0,
    val linkedGoogleEmail: String? = null,
) {
    val hasSession: Boolean
        get() = (!authToken.isNullOrBlank() || !refreshToken.isNullOrBlank()) && !deviceId.isNullOrBlank()

    companion object {
        const val DEFAULT_BACKEND_URL = "https://3000-agrfsfzpytccx5pfvelbqk77cu.instabox.tech"
        const val DEFAULT_BACKUP_BACKEND_URL = "https://trustdrop-backend-three.vercel.app"
        const val DEFAULT_SAVE_RELATIVE_PATH = "Download/TrustDrop"
    }
}

class TrustDropSessionPrefs(context: Context?) {
    private val prefs = context?.getSharedPreferences("trustdrop_session_v1", Context.MODE_PRIVATE)

    fun load(): PersistedSession {
        if (prefs == null) return PersistedSession()
        val themeName = prefs.getString("theme_mode", ThemeMode.DARK.name)
        val theme = ThemeMode.entries.firstOrNull { it.name == themeName } ?: ThemeMode.DARK
        return PersistedSession(
            serverUrl = prefs.getString("server_url", PersistedSession.DEFAULT_BACKEND_URL)
                ?.trim()
                ?.ifBlank { PersistedSession.DEFAULT_BACKEND_URL }
                ?: PersistedSession.DEFAULT_BACKEND_URL,
            backupServerUrl = prefs.getString("backup_server_url", PersistedSession.DEFAULT_BACKUP_BACKEND_URL)
                ?.trim()
                ?.ifBlank { PersistedSession.DEFAULT_BACKUP_BACKEND_URL }
                ?: PersistedSession.DEFAULT_BACKUP_BACKEND_URL,
            authToken = prefs.getString("auth_token", null),
            refreshToken = prefs.getString("refresh_token", null),
            userId = prefs.getString("user_id", null),
            deviceId = prefs.getString("device_id", null),
            username = prefs.getString("username", null),
            displayName = prefs.getString("display_name", null),
            inviteCode = prefs.getString("invite_code", null),
            themeMode = theme,
            saveRelativePath = prefs.getString("save_relative_path", PersistedSession.DEFAULT_SAVE_RELATIVE_PATH)
                ?.trim()
                ?.ifBlank { PersistedSession.DEFAULT_SAVE_RELATIVE_PATH }
                ?: PersistedSession.DEFAULT_SAVE_RELATIVE_PATH,
            saveTreeUri = prefs.getString("save_tree_uri", null)?.takeIf { it.isNotBlank() },
            saveTreeLabel = prefs.getString("save_tree_label", "") ?: "",
            fcmPushEnabled = prefs.getBoolean("fcm_push_enabled", true),
            alwaysReadyEnabled = prefs.getBoolean("always_ready_enabled", false),
            fcmToken = prefs.getString("fcm_token", null)?.takeIf { it.isNotBlank() },
            savedRecoveryKeyPreview = prefs.getString("recovery_key_preview", null)?.takeIf { it.isNotBlank() },
            passkeyRegisteredCount = prefs.getInt("passkey_count", 0),
            linkedGoogleEmail = prefs.getString("linked_google_email", null)?.takeIf { it.isNotBlank() },
        )
    }

    fun saveSession(
        serverUrl: String,
        authToken: String?,
        refreshToken: String? = null,
        userId: String?,
        deviceId: String?,
        username: String?,
        displayName: String?,
        inviteCode: String?,
    ) {
        prefs?.edit()
            ?.putString("server_url", serverUrl.trim().trimEnd('/'))
            ?.putString("auth_token", authToken)
            ?.putString("refresh_token", refreshToken)
            ?.putString("user_id", userId)
            ?.putString("device_id", deviceId)
            ?.putString("username", username)
            ?.putString("display_name", displayName)
            ?.putString("invite_code", inviteCode)
            ?.apply()
    }

    fun saveServerUrl(url: String) {
        prefs?.edit()?.putString("server_url", url.trim().trimEnd('/'))?.apply()
    }

    fun saveBackupServerUrl(url: String) {
        prefs?.edit()?.putString("backup_server_url", url.trim().trimEnd('/'))?.apply()
    }

    fun saveThemeMode(mode: ThemeMode) {
        prefs?.edit()?.putString("theme_mode", mode.name)?.apply()
    }

    fun saveDownloadLocation(relativePath: String, treeUri: String?, treeLabel: String) {
        prefs?.edit()
            ?.putString("save_relative_path", relativePath.trim().ifBlank { PersistedSession.DEFAULT_SAVE_RELATIVE_PATH })
            ?.putString("save_tree_uri", treeUri)
            ?.putString("save_tree_label", treeLabel)
            ?.apply()
    }

    fun saveFcmPushEnabled(enabled: Boolean) {
        prefs?.edit()?.putBoolean("fcm_push_enabled", enabled)?.apply()
    }

    fun saveAlwaysReadyEnabled(enabled: Boolean) {
        prefs?.edit()?.putBoolean("always_ready_enabled", enabled)?.apply()
    }

    fun saveFcmToken(token: String?) {
        prefs?.edit()?.putString("fcm_token", token?.trim())?.apply()
    }

    fun saveRecoveryKeyPreview(key: String?) {
        prefs?.edit()?.putString("recovery_key_preview", key?.trim())?.apply()
    }

    fun savePasskeyCount(count: Int) {
        prefs?.edit()?.putInt("passkey_count", count.coerceAtLeast(0))?.apply()
    }

    fun saveLinkedGoogleEmail(email: String?) {
        prefs?.edit()?.putString("linked_google_email", email?.trim()?.takeIf { it.isNotBlank() })?.apply()
    }

    fun clearAuth() {
        prefs?.edit()
            ?.remove("auth_token")
            ?.remove("refresh_token")
            ?.remove("device_id")
            ?.remove("dashboard_snapshot_json")
            ?.remove("recovery_key_preview")
            ?.remove("passkey_count")
            ?.remove("linked_google_email")
            ?.apply()
    }

    fun saveDashboardSnapshotJson(json: String) {
        prefs?.edit()?.putString("dashboard_snapshot_json", json)?.apply()
    }

    fun loadDashboardSnapshotJson(): String? {
        return prefs?.getString("dashboard_snapshot_json", null)?.takeIf { it.isNotBlank() }
    }

    fun saveHistoryUri(transferId: String, uriString: String) {
        val p = prefs ?: return
        if (transferId.isBlank() || uriString.isBlank()) return
        val existing = runCatching {
            org.json.JSONObject(p.getString("history_uris_json", "{}") ?: "{}")
        }.getOrElse { org.json.JSONObject() }
        existing.put(transferId, uriString)
        // Keep map bounded to latest 150 entries
        while (existing.length() > 150) {
            val firstKey = existing.keys().asSequence().firstOrNull() ?: break
            existing.remove(firstKey)
        }
        p.edit().putString("history_uris_json", existing.toString()).apply()
    }

    fun getHistoryUriMap(): Map<String, String> {
        val p = prefs ?: return emptyMap()
        val raw = p.getString("history_uris_json", null) ?: return emptyMap()
        val obj = runCatching { org.json.JSONObject(raw) }.getOrNull() ?: return emptyMap()
        val out = LinkedHashMap<String, String>()
        obj.keys().forEach { k ->
            val v = obj.optString(k)
            if (k.isNotBlank() && v.isNotBlank()) out[k] = v
        }
        return out
    }
}
