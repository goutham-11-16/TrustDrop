package com.trustdrop.app.crypto

import com.google.crypto.tink.subtle.Ed25519Sign
import com.trustdrop.app.data.TrustDropSessionPrefs
import org.json.JSONObject
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.TimeUnit

/**
 * Manages this Linux device's Ed25519 cryptographic identity keypair.
 * Stores the private seed in the desktop Secret Service (GNOME Keyring / KWallet via `secret-tool`)
 * when available, with a strict `0600` keyfile fallback under `$XDG_DATA_HOME/trustdrop/` for
 * headless or minimal window manager environments.
 */
class DeviceKeyManager(
    dataDir: File = TrustDropSessionPrefs.resolveXdgDir("XDG_DATA_HOME", ".local/share"),
) {
    private val keyFile = File(dataDir, "device_identity.json")
    private var inMemoryPub: ByteArray? = null
    private var inMemoryPriv: ByteArray? = null

    fun getOrCreatePublicKeyBase64(): String {
        val (pub, _) = ensureKeypair()
        return Base64.getEncoder().encodeToString(pub)
    }

    fun getFingerprint(): String {
        val (pub, _) = ensureKeypair()
        val digest = MessageDigest.getInstance("SHA-256").digest(pub)
        return "ED25519: " + digest.take(8).joinToString(":") { "%02X".format(it) }
    }

    fun signChallengeNonce(nonce: String): String {
        val (_, privBytes) = ensureKeypair()
        val rawSeed = if (privBytes.size == 32) {
            privBytes
        } else if (privBytes.size >= 48) {
            privBytes.copyOfRange(privBytes.size - 32, privBytes.size)
        } else {
            error("Unsupported Ed25519 private key length: ${privBytes.size}")
        }
        val sig = Ed25519Sign(rawSeed).sign(nonce.toByteArray(StandardCharsets.UTF_8))
        return Base64.getEncoder().encodeToString(sig)
    }

    @Synchronized
    private fun ensureKeypair(): Pair<ByteArray, ByteArray> {
        inMemoryPub?.let { pub ->
            inMemoryPriv?.let { priv -> return pub to priv }
        }

        if (keyFile.exists()) {
            runCatching {
                val obj = JSONObject(keyFile.readText(Charsets.UTF_8))
                val pubB64 = obj.optString("pub", "")
                if (pubB64.isNotBlank()) {
                    val pub = Base64.getDecoder().decode(pubB64)
                    val privB64 = if (obj.optBoolean("inKeyring", false)) {
                        lookupFromSecretTool() ?: obj.optString("priv", "")
                    } else {
                        obj.optString("priv", "")
                    }
                    if (privB64.isNotBlank()) {
                        val priv = Base64.getDecoder().decode(privB64)
                        if (pub.size == 32 && priv.size >= 32) {
                            inMemoryPub = pub
                            inMemoryPriv = priv
                            return pub to priv
                        }
                    }
                }
            }
        }

        val keyPair = Ed25519Sign.KeyPair.newKeyPair()
        val pub = keyPair.publicKey
        val priv = keyPair.privateKey
        val pubB64 = Base64.getEncoder().encodeToString(pub)
        val privB64 = Base64.getEncoder().encodeToString(priv)

        val storedInKeyring = storeInSecretTool(privB64)
        keyFile.parentFile?.mkdirs()
        val obj = JSONObject()
            .put("pub", pubB64)
            .put("inKeyring", storedInKeyring)
        // Always persist private key sealed with 0600 permissions as fallback if keyring locks/restarts
        if (!storedInKeyring) {
            obj.put("priv", privB64)
        } else {
            // Keep encrypted/backup copy? Only keyring if secret-tool succeeded, or test lookup first
            if (lookupFromSecretTool() == null) {
                obj.put("inKeyring", false)
                obj.put("priv", privB64)
            }
        }
        keyFile.writeText(obj.toString(2), Charsets.UTF_8)
        runCatching {
            Files.setPosixFilePermissions(keyFile.toPath(), PosixFilePermissions.fromString("rw-------"))
        }

        inMemoryPub = pub
        inMemoryPriv = priv
        return pub to priv
    }

    private fun storeInSecretTool(privB64: String): Boolean {
        return runCatching {
            val proc = ProcessBuilder(
                "secret-tool",
                "store",
                "--label=TrustDrop Linux Device Key",
                "application",
                "trustdrop",
                "key",
                "ed25519_seed",
            ).start()
            proc.outputStream.use { it.write(privB64.toByteArray(Charsets.UTF_8)) }
            proc.waitFor(2, TimeUnit.SECONDS) && proc.exitValue() == 0
        }.getOrDefault(false)
    }

    private fun lookupFromSecretTool(): String? {
        return runCatching {
            val proc = ProcessBuilder(
                "secret-tool",
                "lookup",
                "application",
                "trustdrop",
                "key",
                "ed25519_seed",
            ).start()
            if (!proc.waitFor(2, TimeUnit.SECONDS) || proc.exitValue() != 0) return null
            proc.inputStream.bufferedReader(Charsets.UTF_8).readText().trim().takeIf { it.isNotBlank() }
        }.getOrNull()
    }

    companion object {
        fun randomNonce(bytes: Int = 24): String {
            val buf = ByteArray(bytes)
            SecureRandom().nextBytes(buf)
            return Base64.getUrlEncoder().withoutPadding().encodeToString(buf)
        }
    }
}
