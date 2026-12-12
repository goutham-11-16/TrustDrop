package com.trustdrop.app.platform

import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Windows Explorer integration helpers: manages a `Send to -> TrustDrop` shortcut
 * in `%APPDATA%\Microsoft\Windows\SendTo\TrustDrop.lnk`.
 */
object WindowsShellIntegration {

    fun sendToShortcutFile(): File? {
        if (!PlatformInfo.isWindows) return null
        val appData = System.getenv("APPDATA")?.takeIf { it.isNotBlank() }
            ?: File(PlatformInfo.userHomeDir(), "AppData\\Roaming").absolutePath
        return File(File(File(appData, "Microsoft\\Windows"), "SendTo"), "TrustDrop.lnk")
    }

    fun isSendToEnabled(): Boolean = sendToShortcutFile()?.exists() == true

    fun setSendToEnabled(enabled: Boolean): Boolean {
        val shortcut = sendToShortcutFile() ?: return false
        if (!enabled) {
            return !shortcut.exists() || shortcut.delete()
        }
        val exePath = ProcessHandle.current().info().command().orElse("TrustDrop.exe").trim().trim('"')
        shortcut.parentFile?.mkdirs()
        return runCatching {
            val lnk = shortcut.absolutePath.replace("'", "''")
            val target = exePath.replace("'", "''")
            val workDir = File(exePath).parentFile?.absolutePath?.replace("'", "''").orEmpty()
            val script = buildString {
                append("\$ws = New-Object -ComObject WScript.Shell; ")
                append("\$sc = \$ws.CreateShortcut('$lnk'); ")
                append("\$sc.TargetPath = '$target'; ")
                if (workDir.isNotBlank()) append("\$sc.WorkingDirectory = '$workDir'; ")
                append("\$sc.Description = 'Send with TrustDrop'; ")
                append("\$sc.Save()")
            }
            val proc = ProcessBuilder("powershell.exe", "-NoProfile", "-WindowStyle", "Hidden", "-Command", script)
                .redirectErrorStream(true)
                .start()
            proc.waitFor(5, TimeUnit.SECONDS) && proc.exitValue() == 0
        }.getOrDefault(false)
    }
}
