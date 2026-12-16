package com.trustdrop.app.platform

import java.io.File
import java.net.InetAddress

/**
 * Cross-platform OS detection, standard directories, default device naming, and safe filename
 * sanitization for Windows (NTFS/Win32) and Linux (XDG).
 */
object PlatformInfo {
    private val osNameRaw: String = System.getProperty("os.name").orEmpty()
    private val osNameLower: String = osNameRaw.lowercase()

    val isWindows: Boolean = osNameLower.contains("win")
    val isMacOs: Boolean = osNameLower.contains("mac")
    val isLinux: Boolean = !isWindows && !isMacOs

    val osLabel: String = when {
        isWindows -> "Windows"
        isMacOs -> "macOS"
        else -> "Linux"
    }

    private val WINDOWS_RESERVED_NAMES = setOf(
        "CON", "PRN", "AUX", "NUL",
        "COM1", "COM2", "COM3", "COM4", "COM5", "COM6", "COM7", "COM8", "COM9",
        "LPT1", "LPT2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8", "LPT9",
    )

    fun userHomeDir(): File {
        val home = System.getProperty("user.home").orEmpty().ifBlank {
            System.getenv("USERPROFILE").orEmpty().ifBlank {
                System.getProperty("java.io.tmpdir").orEmpty().ifBlank { "." }
            }
        }
        return File(home)
    }

    fun snapBaseDir(): File? {
        if (!isLinux) return null
        val snap = System.getenv("SNAP")?.takeIf { it.isNotBlank() } ?: return null
        val userBase = System.getenv("SNAP_USER_COMMON")?.takeIf { it.isNotBlank() }
            ?: System.getenv("SNAP_USER_DATA")?.takeIf { it.isNotBlank() }
            ?: return null
        return File(userBase)
    }

    fun configDir(): File {
        val dir = if (isWindows) {
            val appData = System.getenv("APPDATA")?.takeIf { it.isNotBlank() }
                ?: File(userHomeDir(), "AppData\\Roaming").absolutePath
            File(appData, "TrustDrop")
        } else if (snapBaseDir() != null) {
            File(snapBaseDir()!!, "config/trustdrop")
        } else {
            val xdg = System.getenv("XDG_CONFIG_HOME")?.takeIf { it.isNotBlank() }
                ?: File(userHomeDir(), ".config").absolutePath
            File(xdg, "trustdrop")
        }
        return dir.apply { mkdirs() }
    }

    fun dataDir(): File {
        val dir = if (isWindows) {
            val localAppData = System.getenv("LOCALAPPDATA")?.takeIf { it.isNotBlank() }
                ?: File(userHomeDir(), "AppData\\Local").absolutePath
            File(localAppData, "TrustDrop")
        } else if (snapBaseDir() != null) {
            File(snapBaseDir()!!, "data/trustdrop")
        } else {
            val xdg = System.getenv("XDG_DATA_HOME")?.takeIf { it.isNotBlank() }
                ?: File(userHomeDir(), ".local/share").absolutePath
            File(xdg, "trustdrop")
        }
        return dir.apply { mkdirs() }
    }

    fun defaultDownloadDir(): String {
        val downloads = File(userHomeDir(), "Downloads")
        return File(downloads, "TrustDrop").absolutePath
    }

    fun defaultDeviceName(): String {
        val host = runCatching {
            System.getenv("COMPUTERNAME")?.takeIf { it.isNotBlank() }
                ?: System.getenv("HOSTNAME")?.takeIf { it.isNotBlank() }
                ?: InetAddress.getLocalHost().hostName?.takeIf { it.isNotBlank() }
        }.getOrNull()?.trim().orEmpty()
        return when {
            host.isNotBlank() && isWindows -> "$host (Windows)"
            host.isNotBlank() -> host
            isWindows -> "Windows PC"
            else -> "Linux Desktop"
        }
    }

    /**
     * Sanitizes an untrusted incoming file name so it is safe on both Windows NTFS and POSIX:
     * strips directory segments, control chars, forbidden Win32 symbols (`<>:"/\|?*`), trailing
     * dots/spaces, prefixes DOS reserved device names, and preserves file extensions on truncation.
     */
    fun sanitizeFileName(raw: String, fallback: String = "received_file.bin"): String {
        val leaf = raw.replace('\\', '/').substringAfterLast('/').trim()
        val cleanedBuilder = StringBuilder(leaf.length)
        for (ch in leaf) {
            when {
                ch.code < 0x20 || ch.code == 0x7F -> continue
                ch in "<>:\"/\\|?*" -> cleanedBuilder.append('_')
                else -> cleanedBuilder.append(ch)
            }
        }
        var cleaned = cleanedBuilder.toString().trim().trimEnd('.', ' ')
        if (cleaned.isBlank() || cleaned == "." || cleaned == "..") {
            return fallback
        }
        val basePart = cleaned.substringBefore('.').uppercase()
        if (basePart in WINDOWS_RESERVED_NAMES) {
            cleaned = "_$cleaned"
        }
        if (cleaned.length > 200) {
            val dotIdx = cleaned.lastIndexOf('.')
            if (dotIdx > 0 && cleaned.length - dotIdx <= 16) {
                val ext = cleaned.substring(dotIdx)
                cleaned = cleaned.substring(0, 200 - ext.length) + ext
            } else {
                cleaned = cleaned.substring(0, 200)
            }
        }
        return cleaned.trimEnd('.', ' ').ifBlank { fallback }
    }
}
