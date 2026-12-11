package com.trustdrop.app.auth

/**
 * Backward-compatible alias delegating to [DesktopBrowserGoogleAuth] (supports both Windows and Linux).
 */
object LinuxBrowserGoogleAuth {
    suspend fun signInViaDefaultBrowser(
        mode: String = "signin",
        timeoutMs: Long = 180_000L,
    ): Result<GoogleFirebaseSignInResult> = DesktopBrowserGoogleAuth.signInViaDefaultBrowser(mode, timeoutMs)

    fun openDefaultBrowser(url: String): Boolean = DesktopBrowserGoogleAuth.openDefaultBrowser(url)
}
