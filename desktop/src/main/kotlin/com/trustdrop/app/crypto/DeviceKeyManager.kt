package com.trustdrop.app.crypto

import com.google.crypto.tink.subtle.Ed25519Sign
import com.trustdrop.app.platform.PlatformInfo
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
 * Manages this Desktop device's Ed25519 cryptographic identity keypair.
 * - On Windows: protects the private seed using Windows DPAPI (`CryptProtectData`),
 *   scoped to the current Windows user, under `%LOCALAPPDATA%\TrustDrop\device_identity.json`.
 * - On Linux: stores the private seed in the desktop Secret Service (`secret-tool`)
 *   when available, with a strict `0600` keyfile fallback under `$XDG_DATA_HOME/trustdrop/`.
 */
class DeviceKeyManager(
    dataDir: File = PlatformInfo.dataDir(),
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
                    val priv: ByteArray? = when {
                        obj.optBoolean("inDpapi", false) -> {
                            WindowsDpapiVault.unprotectFromBase64(obj.optString("privDpapi", ""))
                                ?: obj.optString("priv", "").takeIf { it.isNotBlank() }?.let { Base64.getDecoder().decode(it) }
                        }
                        obj.optBoolean("inKeyring", false) -> {
                            val b64 = lookupFromSecretTool() ?: obj.optString("priv", "")
                            b64.takeIf { it.isNotBlank() }?.let { Base64.getDecoder().decode(it) }
                        }
                        else -> {
                            obj.optString("priv", "").takeIf { it.isNotBlank() }?.let { Base64.getDecoder().decode(it) }
                        }
                    }
                    if (priv != null && pub.size == 32 && priv.size >= 32) {
                        inMemoryPub = pub
                        inMemoryPriv = priv
                        return pub to priv
                    }
                }
            }
        }

        val keyPair = Ed25519Sign.KeyPair.newKeyPair()
        val pub = keyPair.publicKey
        val priv = keyPair.privateKey
        val pubB64 = Base64.getEncoder().encodeToString(pub)
        val privB64 = Base64.getEncoder().encodeToString(priv)

        keyFile.parentFile?.mkdirs()
        val obj = JSONObject().put("pub", pubB64)

        if (PlatformInfo.isWindows) {
            val dpapiBlob = WindowsDpapiVault.protectToBase64(priv)
            if (dpapiBlob != null) {
                obj.put("inDpapi", true).put("privDpapi", dpapiBlob)
            } else {
                obj.put("inDpapi", false).put("priv", privB64)
            }
        } else {
            val storedInKeyring = storeInSecretTool(privB64)
            obj.put("inKeyring", storedInKeyring)
            if (!storedInKeyring || lookupFromSecretTool() == null) {
                obj.put("inKeyring", false)
                obj.put("priv", privB64)
            }
        }

        keyFile.writeText(obj.toString(2), Charsets.UTF_8)
        applyPrivatePermissions(keyFile)

        inMemoryPub = pub
        inMemoryPriv = priv
        return pub to priv
    }

    private fun applyPrivatePermissions(file: File) {
        if (PlatformInfo.isWindows) {
            runCatching {
                file.setReadable(false, false)
                file.setWritable(false, false)
                file.setReadable(true, true)
                file.setWritable(true, true)
            }
        } else {
            runCatching {
                Files.setPosixFilePermissions(file.toPath(), PosixFilePermissions.fromString("rw-------"))
            }
        }
    }

    private fun storeInSecretTool(privB64: String): Boolean {
        if (!PlatformInfo.isLinux) return false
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
        if (!PlatformInfo.isLinux) return null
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
