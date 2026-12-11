package com.trustdrop.app.crypto

import com.sun.jna.platform.win32.Crypt32Util
import com.trustdrop.app.platform.PlatformInfo
import java.util.Base64

/**
 * Windows DPAPI (`CryptProtectData` / `CryptUnprotectData`) helper scoped to the active
 * Windows user account. Returns null on non-Windows hosts or if DPAPI is unavailable.
 */
object WindowsDpapiVault {

    fun isAvailable(): Boolean = PlatformInfo.isWindows

    fun protectToBase64(plain: ByteArray): String? {
        if (!PlatformInfo.isWindows || plain.isEmpty()) return null
        return runCatching {
            val protected = Crypt32Util.cryptProtectData(plain)
            Base64.getEncoder().encodeToString(protected)
        }.getOrNull()
    }

    fun unprotectFromBase64(encoded: String?): ByteArray? {
        if (!PlatformInfo.isWindows || encoded.isNullOrBlank()) return null
        return runCatching {
            val raw = Base64.getDecoder().decode(encoded.trim())
            Crypt32Util.cryptUnprotectData(raw)
        }.getOrNull()
    }

    fun protectString(plain: String?): String? {
        if (plain.isNullOrBlank()) return null
        return protectToBase64(plain.toByteArray(Charsets.UTF_8))
    }

    fun unprotectString(encoded: String?): String? {
        val bytes = unprotectFromBase64(encoded) ?: return null
        return String(bytes, Charsets.UTF_8).takeIf { it.isNotBlank() }
    }
}
