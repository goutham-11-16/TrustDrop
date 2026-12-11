package com.trustdrop.app.auth

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.awt.Desktop
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.Executors

data class GoogleFirebaseSignInResult(
    val idToken: String,
    val email: String?,
    val displayName: String?,
)

/**
 * Opens the user's default Linux browser (`xdg-open`) to TrustDrop's Firebase Auth
 * web sign-in bridge (`https://trustdrop-app-1116.web.app/desktop-signin.html`) and
 * captures the Firebase ID token via an ephemeral loopback HTTP server (`127.0.0.1:<port>`).
 *
 * Because the same Firebase project (`trustdrop-app-1116`) is used on Android Phone and Linux,
 * devices signing in with the same Google account automatically share the same `user_id`
 * and appear under "My Devices" as trusted own devices.
 */
object LinuxBrowserGoogleAuth {
    private const val HOSTING_SIGNIN_URL = "https://trustdrop-app-1116.web.app/desktop-signin.html"

    suspend fun signInViaDefaultBrowser(
        mode: String = "signin",
        timeoutMs: Long = 180_000L,
    ): Result<GoogleFirebaseSignInResult> = withContext(Dispatchers.IO) {
        val stateBytes = ByteArray(24).also { SecureRandom().nextBytes(it) }
        val expectedState = Base64.getUrlEncoder().withoutPadding().encodeToString(stateBytes)
        val deferred = CompletableDeferred<Result<GoogleFirebaseSignInResult>>()

        val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 4)
        val executor = Executors.newSingleThreadExecutor()
        server.executor = executor

        server.createContext("/callback") { exchange ->
            handleCallback(exchange, expectedState, deferred)
        }
        server.start()

        try {
            val port = server.address.port
            val authUrl = "$HOSTING_SIGNIN_URL?port=$port&state=${URLEncoder.encode(expectedState, "UTF-8")}&mode=${URLEncoder.encode(mode, "UTF-8")}"
            val opened = openDefaultBrowser(authUrl)
            if (!opened) {
                return@withContext Result.failure(
                    IllegalStateException("Could not open your default browser. Visit: $authUrl"),
                )
            }

            val result = withTimeoutOrNull(timeoutMs) { deferred.await() }
                ?: Result.failure(IllegalStateException("Google Sign-In timed out waiting for browser callback"))
            result
        } finally {
            runCatching { server.stop(1) }
            runCatching { executor.shutdownNow() }
        }
    }

    private fun handleCallback(
        exchange: HttpExchange,
        expectedState: String,
        deferred: CompletableDeferred<Result<GoogleFirebaseSignInResult>>,
    ) {
        try {
            val body = exchange.requestBody.readBytes().toString(Charsets.UTF_8)
            val params = parseFormBody(body)
            val queryParams = parseFormBody(exchange.requestURI.rawQuery.orEmpty())
            val state = (params["state"] ?: queryParams["state"] ?: "").trim()
            val idToken = (params["idToken"] ?: queryParams["idToken"] ?: "").trim()
            val email = (params["email"] ?: queryParams["email"])?.trim()?.takeIf { it.isNotBlank() }
            val name = (params["name"] ?: queryParams["name"])?.trim()?.takeIf { it.isNotBlank() }

            if (state != expectedState || idToken.isBlank()) {
                respondHtml(
                    exchange,
                    400,
                    "Sign-in verification failed",
                    "Invalid or expired callback state. Please return to TrustDrop and try again.",
                    ok = false,
                )
                deferred.complete(Result.failure(IllegalStateException("Google Sign-In callback validation failed")))
                return
            }

            respondHtml(
                exchange,
                200,
                "Signed in to TrustDrop",
                "Authenticated${email?.let { " as $it" } ?: ""}. You can close this browser tab and return to TrustDrop.",
                ok = true,
            )
            deferred.complete(Result.success(GoogleFirebaseSignInResult(idToken = idToken, email = email, displayName = name)))
        } catch (err: Throwable) {
            runCatching {
                respondHtml(exchange, 500, "Sign-in error", err.message ?: "Unexpected error", ok = false)
            }
            deferred.complete(Result.failure(err))
        }
    }

    private fun parseFormBody(raw: String): Map<String, String> {
        if (raw.isBlank()) return emptyMap()
        val out = LinkedHashMap<String, String>()
        raw.split('&').forEach { pair ->
            val idx = pair.indexOf('=')
            if (idx > 0) {
                val k = URLDecoder.decode(pair.substring(0, idx), "UTF-8")
                val v = URLDecoder.decode(pair.substring(idx + 1), "UTF-8")
                out[k] = v
            }
        }
        return out
    }

    private fun respondHtml(
        exchange: HttpExchange,
        status: Int,
        heading: String,
        message: String,
        ok: Boolean,
    ) {
        val color = if (ok) "#22c55e" else "#ef4444"
        val html = """
            <!DOCTYPE html>
            <html>
            <head><meta charset="utf-8"><title>$heading</title></head>
            <body style="margin:0;min-height:100vh;display:grid;place-items:center;background:#000;color:#fff;font-family:-apple-system,BlinkMacSystemFont,'Segoe UI',Roboto,sans-serif;">
              <div style="max-width:420px;padding:28px;border-radius:24px;background:rgba(28,28,30,0.92);border:1px solid rgba(255,255,255,0.14);text-align:center;">
                <div style="display:inline-block;padding:6px 12px;border-radius:999px;background:rgba(72,89,130,0.28);color:#c7d4f2;font-size:12px;font-weight:700;">TrustDrop Desktop</div>
                <h1 style="margin:16px 0 8px;font-size:22px;color:$color;">${escapeHtml(heading)}</h1>
                <p style="margin:0;color:#d1d5db;font-size:14px;line-height:1.5;">${escapeHtml(message)}</p>
              </div>
            </body>
            </html>
        """.trimIndent().toByteArray(Charsets.UTF_8)
        exchange.responseHeaders.set("Content-Type", "text/html; charset=utf-8")
        exchange.sendResponseHeaders(status, html.size.toLong())
        exchange.responseBody.use { it.write(html) }
    }

    private fun escapeHtml(s: String): String =
        s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    fun openDefaultBrowser(url: String): Boolean {
        val xdgOk = runCatching {
            val p = ProcessBuilder("xdg-open", url)
                .redirectErrorStream(true)
                .start()
            // xdg-open can spawn browser and exit 0 immediately or remain attached; don't block UI long
            !p.waitFor(500, java.util.concurrent.TimeUnit.MILLISECONDS) || p.exitValue() == 0
        }.getOrDefault(false)
        if (xdgOk) return true
        return runCatching {
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                Desktop.getDesktop().browse(URI(url))
                true
            } else {
                false
            }
        }.getOrDefault(false)
    }
}
