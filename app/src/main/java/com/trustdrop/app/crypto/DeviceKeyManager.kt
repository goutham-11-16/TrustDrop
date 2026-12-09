package com.trustdrop.app.crypto

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.google.crypto.tink.subtle.Ed25519Sign
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Manages the device's Ed25519 identity keypair.
 * Private key material is sealed with an AndroidKeyStore AES-256-GCM wrapping key
 * when available on-device, keeping private keys encrypted at rest.
 */
class DeviceKeyManager(context: Context?) {

    private val prefs = context?.getSharedPreferences("trustdrop_device_keys", Context.MODE_PRIVATE)
    private var inMemoryPub: ByteArray? = null
    private var inMemoryPriv: ByteArray? = null

    fun getOrCreatePublicKeyBase64(): String {
        val (pub, _) = ensureKeypair()
        return Base64.encodeToString(pub, Base64.NO_WRAP)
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
            // Backward compatibility with 48-byte PKCS#8 DER Ed25519 private keys
            privBytes.copyOfRange(privBytes.size - 32, privBytes.size)
        } else {
            error("Unsupported Ed25519 private key length: ${privBytes.size}")
        }
        val sig = Ed25519Sign(rawSeed).sign(nonce.toByteArray(StandardCharsets.UTF_8))
        return Base64.encodeToString(sig, Base64.NO_WRAP)
    }

    @Synchronized
    private fun ensureKeypair(): Pair<ByteArray, ByteArray> {
        inMemoryPub?.let { pub ->
            inMemoryPriv?.let { priv -> return pub to priv }
        }

        val savedPubB64 = prefs?.getString(KEY_PUB, null)
        val savedPrivEnc = prefs?.getString(KEY_PRIV_ENC, null)
        val savedPrivIv = prefs?.getString(KEY_PRIV_IV, null)
        if (!savedPubB64.isNullOrBlank() && !savedPrivEnc.isNullOrBlank()) {
            val pub = Base64.decode(savedPubB64, Base64.NO_WRAP)
            val priv = unsealBytes(savedPrivEnc, savedPrivIv)
            if (priv != null && (priv.size == 32 || priv.size >= 48)) {
                inMemoryPub = pub
                inMemoryPriv = priv
                return pub to priv
            }
        }

        val kp = Ed25519Sign.KeyPair.newKeyPair()
        val pub = ED25519_SPKI_PREFIX + kp.publicKey
        val priv = kp.privateKey
        inMemoryPub = pub
        inMemoryPriv = priv

        val (encB64, ivB64) = sealBytes(priv)
        prefs?.edit()
            ?.putString(KEY_PUB, Base64.encodeToString(pub, Base64.NO_WRAP))
            ?.putString(KEY_PRIV_ENC, encB64)
            ?.putString(KEY_PRIV_IV, ivB64)
            ?.apply()

        return pub to priv
    }

    private fun sealBytes(plain: ByteArray): Pair<String, String?> {
        val ksKey = getOrCreateKeystoreAesKey()
        if (ksKey != null) {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, ksKey)
            val enc = cipher.doFinal(plain)
            return Base64.encodeToString(enc, Base64.NO_WRAP) to
                Base64.encodeToString(cipher.iv, Base64.NO_WRAP)
        }
        return Base64.encodeToString(plain, Base64.NO_WRAP) to null
    }

    private fun unsealBytes(encB64: String, ivB64: String?): ByteArray? {
        return runCatching {
            val data = Base64.decode(encB64, Base64.NO_WRAP)
            if (!ivB64.isNullOrBlank()) {
                val ksKey = getOrCreateKeystoreAesKey() ?: return null
                val iv = Base64.decode(ivB64, Base64.NO_WRAP)
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, ksKey, GCMParameterSpec(128, iv))
                cipher.doFinal(data)
            } else {
                data
            }
        }.getOrNull()
    }

    private fun getOrCreateKeystoreAesKey(): SecretKey? {
        return runCatching {
            val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            val existing = ks.getKey(KEYSTORE_ALIAS, null) as? SecretKey
            if (existing != null) return existing
            val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            gen.init(
                KeyGenParameterSpec.Builder(
                    KEYSTORE_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build(),
            )
            gen.generateKey()
        }.getOrNull()
    }

    private companion object {
        val ED25519_SPKI_PREFIX = byteArrayOf(
            0x30, 0x2a, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65, 0x70, 0x03, 0x21, 0x00,
        )
        const val KEYSTORE_ALIAS = "trustdrop_ed25519_wrap_v1"
        const val KEY_PUB = "ed25519_pub_spki"
        const val KEY_PRIV_ENC = "ed25519_priv_sealed"
        const val KEY_PRIV_IV = "ed25519_priv_iv"
    }
}
