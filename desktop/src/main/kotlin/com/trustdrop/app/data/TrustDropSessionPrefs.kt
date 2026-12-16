package com.trustdrop.app.data

import com.trustdrop.app.crypto.WindowsDpapiVault
import com.trustdrop.app.platform.PlatformInfo
import com.trustdrop.app.ui.theme.ThemeMode
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions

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
    val liquidGlassEnabled: Boolean = true,
    val reduceBlur: Boolean = false,
    val preferLanDirect: Boolean = true,
    val allowTurnFallback: Boolean = true,
    val autoVerifySha256: Boolean = true,
    val autoAcceptOwnDevices: Boolean = true,
    val defaultPermission: TransferPermission = TransferPermission.ASK_EVERY_TIME,
    val notificationsEnabled: Boolean = true,
    val saveDirectoryPath: String = defaultDownloadDir(),
    val alwaysReadyEnabled: Boolean = true,
    val minimizeToTrayOnClose: Boolean = true,
    val launchOnLogin: Boolean = false,
    val savedRecoveryKeyPreview: String? = null,
    val passkeyRegisteredCount: Int = 0,
    val linkedGoogleEmail: String? = null,
) {
    val hasSession: Boolean
        get() = (!authToken.isNullOrBlank() || !refreshToken.isNullOrBlank()) && !deviceId.isNullOrBlank()

    companion object {
        const val DEFAULT_BACKEND_URL = "https://3000-agrfsfzpytccx5pfvelbqk77cu.instabox.tech"
        const val DEFAULT_BACKUP_BACKEND_URL = "https://trustdrop-backend-three.vercel.app"

        fun defaultDownloadDir(): String = PlatformInfo.defaultDownloadDir()
    }
}

/**
 * Cross-platform persistent session, settings, and dashboard cache store for Desktop.
 * - Windows: `%APPDATA%\TrustDrop\session.json` (tokens DPAPI-sealed) & `%LOCALAPPDATA%\TrustDrop\`
 * - Linux: `$XDG_CONFIG_HOME/trustdrop/session.json` (`chmod 600`) & `$XDG_DATA_HOME/trustdrop/`
 */
class TrustDropSessionPrefs(
    private val configDir: File = PlatformInfo.configDir(),
    private val dataDir: File = PlatformInfo.dataDir(),
) {
    private val sessionFile = File(configDir, "session.json")
    private val snapshotFile = File(dataDir, "dashboard_snapshot.json")
    private val historyUrisFile = File(dataDir, "history_uris.json")
    private val lock = Any()

    init {
        configDir.mkdirs()
        dataDir.mkdirs()
    }

    private fun readJson(file: File): JSONObject = synchronized(lock) {
        if (!file.exists()) return JSONObject()
        runCatching { JSONObject(file.readText(Charsets.UTF_8)) }.getOrElse { JSONObject() }
    }

    private fun writeJson(file: File, obj: JSONObject, privateFile: Boolean = false) = synchronized(lock) {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, "${file.name}.tmp")
        tmp.writeText(obj.toString(2), Charsets.UTF_8)
        if (privateFile) {
            if (PlatformInfo.isWindows) {
                runCatching {
                    tmp.setReadable(false, false)
                    tmp.setWritable(false, false)
                    tmp.setReadable(true, true)
                    tmp.setWritable(true, true)
                }
            } else {
                runCatching {
                    Files.setPosixFilePermissions(tmp.toPath(), PosixFilePermissions.fromString("rw-------"))
                }
            }
        }
        if (!tmp.renameTo(file)) {
            file.writeText(obj.toString(2), Charsets.UTF_8)
            tmp.delete()
        }
        if (privateFile) {
            if (PlatformInfo.isWindows) {
                runCatching {
                    file.setReadable(false, false)
                    file.setWritable(false, false)
                    file.setReadable(true, true)
                    file.setWritable(true, true)
                }
            } else {
                runCatching {
                    Files.setPosixFilePermissions(file.toPath(), PosixFilePermissions.fromString("rw-------"))
                }
            }
        }
    }

    fun load(): PersistedSession {
        val obj = readJson(sessionFile)
        val themeName = obj.optString("theme_mode", ThemeMode.DARK.name)
        val theme = ThemeMode.entries.firstOrNull { it.name == themeName } ?: ThemeMode.DARK
        val permName = obj.optString("default_permission", TransferPermission.ASK_EVERY_TIME.name)
        val perm = TransferPermission.entries.firstOrNull { it.name == permName } ?: TransferPermission.ASK_EVERY_TIME
        val authToken = WindowsDpapiVault.unprotectString(obj.optString("auth_token_dpapi", ""))
            ?: obj.optString("auth_token", "").ifBlank { null }
        val refreshToken = WindowsDpapiVault.unprotectString(obj.optString("refresh_token_dpapi", ""))
            ?: obj.optString("refresh_token", "").ifBlank { null }
        return PersistedSession(
            serverUrl = obj.optString("server_url", PersistedSession.DEFAULT_BACKEND_URL)
                .trim().ifBlank { PersistedSession.DEFAULT_BACKEND_URL },
            backupServerUrl = obj.optString("backup_server_url", PersistedSession.DEFAULT_BACKUP_BACKEND_URL)
                .trim().ifBlank { PersistedSession.DEFAULT_BACKUP_BACKEND_URL },
            authToken = authToken,
            refreshToken = refreshToken,
            userId = obj.optString("user_id", "").ifBlank { null },
            deviceId = obj.optString("device_id", "").ifBlank { null },
            username = obj.optString("username", "").ifBlank { null },
            displayName = obj.optString("display_name", "").ifBlank { null },
            inviteCode = obj.optString("invite_code", "").ifBlank { null },
            themeMode = theme,
            liquidGlassEnabled = obj.optBoolean("liquid_glass_enabled", true),
            reduceBlur = obj.optBoolean("reduce_blur", false),
            preferLanDirect = obj.optBoolean("prefer_lan_direct", true),
            allowTurnFallback = obj.optBoolean("allow_turn_fallback", true),
            autoVerifySha256 = obj.optBoolean("auto_verify_sha256", true),
            autoAcceptOwnDevices = obj.optBoolean("auto_accept_own_devices", true),
            defaultPermission = perm,
            notificationsEnabled = obj.optBoolean("notifications_enabled", true),
            saveDirectoryPath = obj.optString("save_directory_path", PersistedSession.defaultDownloadDir())
                .trim().ifBlank { PersistedSession.defaultDownloadDir() },
            alwaysReadyEnabled = obj.optBoolean("always_ready_enabled", true),
            minimizeToTrayOnClose = obj.optBoolean("minimize_to_tray_on_close", true),
            launchOnLogin = obj.optBoolean("launch_on_login", false),
            savedRecoveryKeyPreview = obj.optString("recovery_key_preview", "").ifBlank { null },
            passkeyRegisteredCount = obj.optInt("passkey_count", 0).coerceAtLeast(0),
            linkedGoogleEmail = obj.optString("linked_google_email", "").ifBlank { null },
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
        val obj = readJson(sessionFile)
        obj.put("server_url", serverUrl.trim().trimEnd('/'))
        writeProtectedToken(obj, "auth_token", "auth_token_dpapi", authToken)
        writeProtectedToken(obj, "refresh_token", "refresh_token_dpapi", refreshToken)
        if (userId.isNullOrBlank()) obj.remove("user_id") else obj.put("user_id", userId)
        if (deviceId.isNullOrBlank()) obj.remove("device_id") else obj.put("device_id", deviceId)
        if (username.isNullOrBlank()) obj.remove("username") else obj.put("username", username)
        if (displayName.isNullOrBlank()) obj.remove("display_name") else obj.put("display_name", displayName)
        if (inviteCode.isNullOrBlank()) obj.remove("invite_code") else obj.put("invite_code", inviteCode)
        writeJson(sessionFile, obj, privateFile = true)
    }

    fun saveSettings(settings: AppSettingsState) {
        val obj = readJson(sessionFile)
        obj.put("server_url", settings.backendUrl.trim().trimEnd('/'))
        obj.put("backup_server_url", settings.backupBackendUrl.trim().trimEnd('/'))
        obj.put("theme_mode", settings.themeMode.name)
        obj.put("liquid_glass_enabled", settings.liquidGlassEnabled)
        obj.put("reduce_blur", settings.reduceBlur)
        obj.put("prefer_lan_direct", settings.preferLanDirect)
        obj.put("allow_turn_fallback", settings.allowTurnFallback)
        obj.put("auto_verify_sha256", settings.autoVerifySha256)
        obj.put("auto_accept_own_devices", settings.autoAcceptOwnDevices)
        obj.put("default_permission", settings.defaultPermission.name)
        obj.put("notifications_enabled", settings.notificationsEnabled)
        obj.put("save_directory_path", settings.saveDirectoryPath.trim().ifBlank { PersistedSession.defaultDownloadDir() })
        obj.put("always_ready_enabled", settings.alwaysReadyEnabled)
        obj.put("minimize_to_tray_on_close", settings.minimizeToTrayOnClose)
        obj.put("launch_on_login", settings.launchOnLogin)
        writeJson(sessionFile, obj, privateFile = true)
    }

    fun saveServerUrl(url: String) = updateField("server_url", url.trim().trimEnd('/'))
    fun saveBackupServerUrl(url: String) = updateField("backup_server_url", url.trim().trimEnd('/'))
    fun saveThemeMode(mode: ThemeMode) = updateField("theme_mode", mode.name)
    fun saveRecoveryKeyPreview(key: String?) = updateField("recovery_key_preview", key?.trim())
    fun savePasskeyCount(count: Int) {
        val obj = readJson(sessionFile)
        obj.put("passkey_count", count.coerceAtLeast(0))
        writeJson(sessionFile, obj, privateFile = true)
    }
    fun saveLinkedGoogleEmail(email: String?) = updateField("linked_google_email", email?.trim()?.takeIf { it.isNotBlank() })

    private fun updateField(key: String, value: String?) {
        val obj = readJson(sessionFile)
        if (value.isNullOrBlank()) obj.remove(key) else obj.put(key, value)
        writeJson(sessionFile, obj, privateFile = true)
    }

    fun clearAuth() {
        val obj = readJson(sessionFile)
        obj.remove("auth_token")
        obj.remove("auth_token_dpapi")
        obj.remove("refresh_token")
        obj.remove("refresh_token_dpapi")
        obj.remove("device_id")
        obj.remove("recovery_key_preview")
        obj.remove("passkey_count")
        obj.remove("linked_google_email")
        writeJson(sessionFile, obj, privateFile = true)
        snapshotFile.delete()
    }

    private fun writeProtectedToken(
        obj: JSONObject,
        plainKey: String,
        dpapiKey: String,
        value: String?,
    ) {
        obj.remove(plainKey)
        obj.remove(dpapiKey)
        if (value.isNullOrBlank()) return
        val sealed = WindowsDpapiVault.protectString(value)
        if (sealed != null) {
            obj.put(dpapiKey, sealed)
        } else {
            obj.put(plainKey, value)
        }
    }

    fun saveDashboardSnapshotJson(json: String) = synchronized(lock) {
        snapshotFile.parentFile?.mkdirs()
        snapshotFile.writeText(json, Charsets.UTF_8)
    }

    fun loadDashboardSnapshotJson(): String? = synchronized(lock) {
        if (!snapshotFile.exists()) return null
        runCatching { snapshotFile.readText(Charsets.UTF_8) }.getOrNull()?.takeIf { it.isNotBlank() }
    }

    fun saveHistoryUri(transferId: String, uriString: String) {
        if (transferId.isBlank() || uriString.isBlank()) return
        val existing = readJson(historyUrisFile)
        existing.put(transferId, uriString)
        while (existing.length() > 150) {
            val firstKey = existing.keys().asSequence().firstOrNull() ?: break
            existing.remove(firstKey)
        }
        writeJson(historyUrisFile, existing)
    }

    fun getHistoryUriMap(): Map<String, String> {
        val obj = readJson(historyUrisFile)
        val out = LinkedHashMap<String, String>()
        obj.keys().forEach { k ->
            val v = obj.optString(k)
            if (k.isNotBlank() && v.isNotBlank()) out[k] = v
        }
        return out
    }

    fun tempChunkDir(): File = File(dataDir, "transfer_chunks").apply { mkdirs() }

    companion object {
        fun resolveXdgDir(envName: String, fallbackSubdir: String): File {
            val snapBase = PlatformInfo.snapBaseDir()
            if (snapBase != null) {
                val sub = if (envName == "XDG_CONFIG_HOME") "config/trustdrop" else "data/trustdrop"
                return File(snapBase, sub).apply { mkdirs() }
            }
            val base = System.getenv(envName)?.takeIf { it.isNotBlank() }
                ?: File(System.getProperty("user.home").orEmpty().ifBlank { "/tmp" }, fallbackSubdir).absolutePath
            return File(base, "trustdrop").apply { mkdirs() }
        }
    }
}
