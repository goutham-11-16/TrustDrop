package com.trustdrop.app.platform

import java.io.File

/**
 * Manages Linux XDG desktop autostart (`~/.config/autostart/trustdrop.desktop`)
 * so TrustDrop stays ready in the system tray when enabled in Settings.
 */
object LinuxAutostart {
    private fun autostartFile(): File {
        val snapBase = PlatformInfo.snapBaseDir()
        val cfgHome = if (snapBase != null) {
            File(snapBase, "config").absolutePath
        } else {
            System.getenv("XDG_CONFIG_HOME")?.takeIf { it.isNotBlank() }
                ?: File(System.getProperty("user.home").orEmpty().ifBlank { "/tmp" }, ".config").absolutePath
        }
        return File(File(cfgHome, "autostart"), "trustdrop.desktop")
    }

    fun isEnabled(): Boolean = autostartFile().exists()

    fun setEnabled(enabled: Boolean): Boolean {
        val file = autostartFile()
        if (!enabled) {
            return !file.exists() || file.delete()
        }
        val execPath = resolveExecutableCommand()
        file.parentFile?.mkdirs()
        val desktopEntry = """
            [Desktop Entry]
            Type=Application
            Name=TrustDrop
            Comment=Trusted cross-device file sharing
            Exec=$execPath --minimized
            Terminal=false
            Categories=Network;FileTransfer;
            X-GNOME-Autostart-enabled=true
        """.trimIndent() + "\n"
        return runCatching {
            file.writeText(desktopEntry, Charsets.UTF_8)
            true
        }.getOrDefault(false)
    }

    private fun resolveExecutableCommand(): String {
        val appImage = System.getenv("APPIMAGE")?.takeIf { it.isNotBlank() }
        if (appImage != null) return "\"$appImage\""
        val cmd = ProcessHandle.current().info().command().orElse("trustdrop")
        return if (cmd.contains(" ")) "\"$cmd\"" else cmd
    }
}
