package com.trustdrop.app.notifications

import com.trustdrop.app.platform.PlatformInfo
import java.awt.Desktop
import java.awt.TrayIcon
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Cross-platform Desktop notification, file-opening, and file-reveal helper.
 * - Windows: uses registered AWT [TrayIcon.displayMessage] when available (with PowerShell
 *   Windows balloon/toast fallback), `Desktop.open`, and `explorer.exe /select`.
 * - Linux: delegates to [LinuxDesktopNotifier] (`notify-send` / `xdg-open`).
 */
object DesktopNotifier {
    @Volatile
    private var activeTrayIcon: TrayIcon? = null
    @Volatile
    private var trayHandler: ((title: String, body: String, isError: Boolean) -> Unit)? = null

    fun attachTrayIcon(trayIcon: TrayIcon?) {
        activeTrayIcon = trayIcon
    }

    fun setTrayNotificationHandler(handler: ((title: String, body: String, isError: Boolean) -> Unit)?) {
        trayHandler = handler
    }

    fun notify(title: String, body: String, urgency: String = "normal") {
        if (!PlatformInfo.isWindows) {
            LinuxDesktopNotifier.notify(title, body, urgency)
            return
        }
        val isError = urgency.lowercase() == "critical"
        val customHandler = trayHandler
        if (customHandler != null) {
            val handled = runCatching {
                customHandler(title, body, isError)
                true
            }.getOrDefault(false)
            if (handled) return
        }
        val tray = activeTrayIcon
        if (tray != null) {
            val type = when (urgency.lowercase()) {
                "critical" -> TrayIcon.MessageType.ERROR
                "warning" -> TrayIcon.MessageType.WARNING
                else -> TrayIcon.MessageType.INFO
            }
            val shown = runCatching {
                tray.displayMessage(title, body, type)
                true
            }.getOrDefault(false)
            if (shown) return
        }
        sendWindowsBalloonFallback(title, body)
    }

    fun openFileWithDefaultApp(path: String): Boolean {
        if (!PlatformInfo.isWindows) {
            return LinuxDesktopNotifier.openFileWithDefaultApp(path)
        }
        val file = File(path)
        if (!file.exists()) return false
        val opened = runCatching {
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.OPEN)) {
                Desktop.getDesktop().open(file)
                true
            } else {
                false
            }
        }.getOrDefault(false)
        if (opened) return true
        return runCatching {
            ProcessBuilder("cmd.exe", "/c", "start", "", "\"${file.absolutePath}\"")
                .redirectErrorStream(true)
                .start()
            true
        }.getOrDefault(false)
    }

    fun revealInFileManager(path: String): Boolean {
        val file = File(path)
        if (!file.exists()) return false
        if (PlatformInfo.isWindows) {
            return runCatching {
                ProcessBuilder("explorer.exe", "/select,\"${file.absolutePath}\"")
                    .redirectErrorStream(true)
                    .start()
                true
            }.getOrDefault(false)
        }
        val target = if (file.isDirectory) file.absolutePath else file.parentFile?.absolutePath ?: file.absolutePath
        return LinuxDesktopNotifier.openFileWithDefaultApp(target)
    }

    private fun sendWindowsBalloonFallback(title: String, body: String) {
        runCatching {
            val t = title.replace("'", "''")
            val b = body.replace("'", "''")
            val script = buildString {
                append("Add-Type -AssemblyName System.Windows.Forms; ")
                append("Add-Type -AssemblyName System.Drawing; ")
                append("\$n = New-Object System.Windows.Forms.NotifyIcon; ")
                append("\$n.Icon = [System.Drawing.SystemIcons]::Information; ")
                append("\$n.BalloonTipTitle = '$t'; ")
                append("\$n.BalloonTipText = '$b'; ")
                append("\$n.Visible = \$true; ")
                append("\$n.ShowBalloonTip(4000); ")
                append("Start-Sleep -Milliseconds 3500; ")
                append("\$n.Dispose()")
            }
            val proc = ProcessBuilder("powershell.exe", "-NoProfile", "-WindowStyle", "Hidden", "-Command", script)
                .redirectErrorStream(true)
                .start()
            proc.waitFor(5, TimeUnit.SECONDS)
        }
    }
}
