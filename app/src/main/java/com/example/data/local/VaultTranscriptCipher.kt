package com.example.data.local

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class VaultCipherException(message: String, cause: Throwable? = null) :
    IllegalStateException(message, cause)

/**
 * Encrypts OCR / extracted text transcripts before persisting them in Room
 * SQLite using an app-bound AES-256-GCM key stored in AndroidKeyStore.
 *
 * Fails closed: if the key cannot be obtained or encryption fails, throws
 * [VaultCipherException] rather than silently storing plaintext on disk.
 *
 * Pre-existing plaintext rows (which lack the ENCv1 prefix) remain readable
 * on load and are transparently encrypted on the next insert/update.
 */
class VaultTranscriptCipher(
    private val keyProvider: () -> SecretKey? = { getOrCreateAndroidKeyStoreKey() }
) {
    private val secureRandom = SecureRandom()

    fun encrypt(plainText: String): String {
        if (plainText.isEmpty()) return ""
        if (plainText.startsWith(PREFIX)) return plainText
        val key = keyProvider()
            ?: throw VaultCipherException(
                "Android Keystore encryption key unavailable; transcript cannot be persisted safely."
            )
        return try {
            val iv = ByteArray(GCM_IV_LENGTH)
            secureRandom.nextBytes(iv)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
            cipher.updateAAD(AAD)
            val cipherBytes = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))
            "$PREFIX${bytesToHex(iv)}:${bytesToHex(cipherBytes)}"
        } catch (t: Throwable) {
            throw VaultCipherException("Failed to encrypt OCR transcript in Android Keystore.", t)
        }
    }

    fun decrypt(storedText: String): String {
        if (storedText.isEmpty() || !storedText.startsWith(PREFIX)) return storedText
        val key = keyProvider() ?: return ""
        val payload = storedText.removePrefix(PREFIX)
        val sep = payload.indexOf(':')
        if (sep <= 0) return ""
        return try {
            val iv = hexToBytes(payload.substring(0, sep)) ?: return ""
            val cipherBytes = hexToBytes(payload.substring(sep + 1)) ?: return ""
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
            cipher.updateAAD(AAD)
            String(cipher.doFinal(cipherBytes), Charsets.UTF_8)
        } catch (_: Exception) {
            ""
        }
    }

    companion object {
        private const val KEY_ALIAS = "cleandraft_transcript_aes_v1"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_IV_LENGTH = 12
        private const val GCM_TAG_BITS = 128
        internal const val PREFIX = "ENCv1:"
        private val AAD = "cleandraft.transcript.v1".toByteArray(Charsets.UTF_8)
        private val HEX_CHARS = "0123456789abcdef".toCharArray()

        @Volatile
        private var cachedKey: SecretKey? = null

        private fun bytesToHex(bytes: ByteArray): String {
            val out = CharArray(bytes.size * 2)
            for (i in bytes.indices) {
                val v = bytes[i].toInt() and 0xFF
                out[i * 2] = HEX_CHARS[v ushr 4]
                out[i * 2 + 1] = HEX_CHARS[v and 0x0F]
            }
            return String(out)
        }

        private fun hexToBytes(hex: String): ByteArray? {
            if (hex.length % 2 != 0) return null
            val out = ByteArray(hex.length / 2)
            for (i in out.indices) {
                val hi = Character.digit(hex[i * 2], 16)
                val lo = Character.digit(hex[i * 2 + 1], 16)
                if (hi < 0 || lo < 0) return null
                out[i] = ((hi shl 4) or lo).toByte()
            }
            return out
        }

        private fun getOrCreateAndroidKeyStoreKey(): SecretKey? {
            cachedKey?.let { return it }
            return synchronized(this) {
                cachedKey?.let { return it }
                try {
                    val ks = KeyStore.getInstance(ANDROID_KEYSTORE)
                    ks.load(null)
                    val existing = ks.getKey(KEY_ALIAS, null) as? SecretKey
                    if (existing != null) {
                        cachedKey = existing
                        return existing
                    }
                    val spec = KeyGenParameterSpec.Builder(
                        KEY_ALIAS,
                        KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
                    )
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .setKeySize(256)
                        .setRandomizedEncryptionRequired(true)
                        .build()
                    val keyGen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
                    keyGen.init(spec)
                    keyGen.generateKey().also { cachedKey = it }
                } catch (_: Exception) {
                    null
                }
            }
        }

        internal fun destroyAndroidKeyStoreKey() {
            synchronized(this) {
                cachedKey = null
                runCatching {
                    val ks = KeyStore.getInstance(ANDROID_KEYSTORE)
                    ks.load(null)
                    if (ks.containsAlias(KEY_ALIAS)) {
                        ks.deleteEntry(KEY_ALIAS)
                    }
                }
            }
        }
    }
}
