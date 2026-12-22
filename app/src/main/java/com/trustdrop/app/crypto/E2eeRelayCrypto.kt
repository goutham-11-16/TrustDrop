package com.trustdrop.app.crypto

import com.google.crypto.tink.subtle.X25519
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Ephemeral X25519 + HKDF-SHA256 + AES-256-GCM relay encryption matching Web & CLI clients.
 */
object E2eeRelayCrypto {
    const val ALG = "X25519-AES-256-GCM"
    private val INFO = "trustdrop-e2ee-v1".toByteArray(Charsets.UTF_8)
    private val random = SecureRandom()

    data class KeyPair(
        val privateKey: ByteArray,
        val publicKeyRawB64: String,
    )

    data class EncryptedChunk(
        val cipherB64: String,
        val ivB64: String,
        val e2eeAlg: String = ALG,
    )

    fun generateEphemeral(): KeyPair {
        val priv = X25519.generatePrivateKey()
        val pub = X25519.publicFromPrivate(priv)
        return KeyPair(priv, Base64.getEncoder().encodeToString(pub))
    }

    fun randomSaltB64(): String {
        val salt = ByteArray(16)
        random.nextBytes(salt)
        return Base64.getEncoder().encodeToString(salt)
    }

    fun deriveAesKey(localPrivateKey: ByteArray, remotePublicRawB64: String, saltB64: String): ByteArray {
        val remotePub = Base64.getDecoder().decode(remotePublicRawB64)
        val shared = X25519.computeSharedSecret(localPrivateKey, remotePub)
        val salt = Base64.getDecoder().decode(saltB64)

        // HKDF-Extract
        val extractMac = Mac.getInstance("HmacSHA256")
        extractMac.init(SecretKeySpec(if (salt.isEmpty()) ByteArray(32) else salt, "HmacSHA256"))
        val prk = extractMac.doFinal(shared)

        // HKDF-Expand (32 bytes = single T(1) block)
        val expandMac = Mac.getInstance("HmacSHA256")
        expandMac.init(SecretKeySpec(prk, "HmacSHA256"))
        expandMac.update(INFO)
        expandMac.update(1.toByte())
        return expandMac.doFinal().copyOf(32)
    }

    fun encryptChunk(aesKey: ByteArray, plaintext: ByteArray): EncryptedChunk {
        val iv = ByteArray(12)
        random.nextBytes(iv)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(aesKey, "AES"), GCMParameterSpec(128, iv))
        val out = cipher.doFinal(plaintext)
        return EncryptedChunk(
            cipherB64 = Base64.getEncoder().encodeToString(out),
            ivB64 = Base64.getEncoder().encodeToString(iv),
        )
    }

    fun decryptChunk(
        aesKey: ByteArray,
        cipherB64: String,
        ivB64: String,
        authTagB64: String? = null,
    ): ByteArray {
        val iv = Base64.getDecoder().decode(ivB64)
        val cipherBytes = Base64.getDecoder().decode(cipherB64)
        val combined = if (!authTagB64.isNullOrBlank()) {
            cipherBytes + Base64.getDecoder().decode(authTagB64)
        } else {
            cipherBytes
        }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(aesKey, "AES"), GCMParameterSpec(128, iv))
        return cipher.doFinal(combined)
    }
}
