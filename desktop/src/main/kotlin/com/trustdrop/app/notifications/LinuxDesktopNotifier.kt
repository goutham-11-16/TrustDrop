package com.trustdrop.app.notifications

import java.util.concurrent.TimeUnit

/**
 * Sends freedesktop desktop notifications via `notify-send` when available on Linux
 * (GNOME, KDE, XFCE, Sway/Hyprland dunst/mako, etc.).
 */
object LinuxDesktopNotifier {

    fun notify(title: String, body: String, urgency: String = "normal") {
        runCatching {
            val proc = ProcessBuilder(
                "notify-send",
                "-a",
                "TrustDrop",
                "-u",
                urgency,
                title,
                body,
            ).redirectErrorStream(true).start()
            proc.waitFor(1500, TimeUnit.MILLISECONDS)
        }
    }

    fun openFileWithDefaultApp(path: String): Boolean {
        return runCatching {
            val proc = ProcessBuilder("xdg-open", path)
                .redirectErrorStream(true)
                .start()
            !proc.waitFor(400, TimeUnit.MILLISECONDS) || proc.exitValue() == 0
        }.getOrDefault(false)
    }
}
