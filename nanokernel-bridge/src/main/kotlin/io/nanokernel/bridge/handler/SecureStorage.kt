package io.nanokernel.bridge.handler

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Supplies the AES-256 key that encrypts one Mini-App's SecureStorage values. */
fun interface SecureKeyProvider {
    fun key(appId: String): SecretKey
}

/** Non-exportable Android Keystore key per app, alias `nanokernel_secure_{appId}`, created on first use. */
object AndroidKeystoreKeys : SecureKeyProvider {
    private const val KEYSTORE = "AndroidKeyStore"

    @Synchronized // two first calls must not generate (and overwrite) the key twice
    override fun key(appId: String): SecretKey {
        val alias = "nanokernel_secure_$appId"
        val keyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (keyStore.getKey(alias, null) as? SecretKey)?.let { return it }
        val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE).apply { init(spec) }.generateKey()
    }
}

/**
 * AES-256-GCM, stored as Base64(iv || ciphertext+tag). The storage key is bound as AAD,
 * so a ciphertext copied under another key fails to decrypt.
 */
internal class SecureValueCipher(private val keys: SecureKeyProvider) {

    fun encrypt(appId: String, key: String, value: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION).apply {
            init(Cipher.ENCRYPT_MODE, keys.key(appId)) // the provider picks a fresh random IV
            updateAAD(key.toByteArray(Charsets.UTF_8))
        }
        return Base64.getEncoder().encodeToString(cipher.iv + cipher.doFinal(value.toByteArray(Charsets.UTF_8)))
    }

    /** Throws on tampering or a lost key; the router turns that into -32603. */
    fun decrypt(appId: String, key: String, stored: String): String {
        val bytes = Base64.getDecoder().decode(stored)
        val cipher = Cipher.getInstance(TRANSFORMATION).apply {
            init(Cipher.DECRYPT_MODE, keys.key(appId), GCMParameterSpec(TAG_BITS, bytes, 0, IV_BYTES))
            updateAAD(key.toByteArray(Charsets.UTF_8))
        }
        return String(cipher.doFinal(bytes, IV_BYTES, bytes.size - IV_BYTES), Charsets.UTF_8)
    }

    private companion object {
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
        const val TAG_BITS = 128
    }
}
