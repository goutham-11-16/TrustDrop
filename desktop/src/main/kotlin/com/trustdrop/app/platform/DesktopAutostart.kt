package com.trustdrop.app.platform

import com.sun.jna.platform.win32.Advapi32Util
import com.sun.jna.platform.win32.WinReg

/**
 * Cross-platform launch-on-login manager for Desktop:
 * - Windows: manages `HKCU\Software\Microsoft\Windows\CurrentVersion\Run\TrustDrop` via JNA.
 * - Linux: delegates to [LinuxAutostart] (`~/.config/autostart/trustdrop.desktop`).
 */
object DesktopAutostart {
    private const val WIN_RUN_KEY = "Software\\Microsoft\\Windows\\CurrentVersion\\Run"
    private const val WIN_VALUE_NAME = "TrustDrop"

    fun isEnabled(): Boolean {
        if (!PlatformInfo.isWindows) return LinuxAutostart.isEnabled()
        return runCatching {
            Advapi32Util.registryValueExists(WinReg.HKEY_CURRENT_USER, WIN_RUN_KEY, WIN_VALUE_NAME)
        }.getOrDefault(false)
    }

    fun setEnabled(enabled: Boolean): Boolean {
        if (!PlatformInfo.isWindows) return LinuxAutostart.setEnabled(enabled)
        return runCatching {
            if (!enabled) {
                if (Advapi32Util.registryValueExists(WinReg.HKEY_CURRENT_USER, WIN_RUN_KEY, WIN_VALUE_NAME)) {
                    Advapi32Util.registryDeleteValue(WinReg.HKEY_CURRENT_USER, WIN_RUN_KEY, WIN_VALUE_NAME)
                }
                true
            } else {
                val exe = resolveWindowsCommand()
                Advapi32Util.registrySetStringValue(
                    WinReg.HKEY_CURRENT_USER,
                    WIN_RUN_KEY,
                    WIN_VALUE_NAME,
                    "\"$exe\" --minimized",
                )
                true
            }
        }.getOrDefault(false)
    }

    private fun resolveWindowsCommand(): String {
        val cmd = ProcessHandle.current().info().command().orElse("TrustDrop.exe")
        return cmd.trim().trim('"')
    }
}
