package com.seedvault.crypto

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.security.keystore.StrongBoxUnavailableException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Manages AES-256-GCM keys in Android Keystore with biometric binding.
 *
 * The key requires biometric authentication for every use (timeout = 0). On
 * devices with a dedicated secure element (StrongBox / Titan M / equivalent)
 * the key is generated inside that element. If StrongBox is unavailable on
 * the device, the manager falls back to the regular hardware-backed Keystore
 * (TEE) — still hardware-isolated, just not on a dedicated chip.
 */
object KeystoreManager {

    private const val KEY_ALIAS = "seed_vault_mnemonic_key"
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val GCM_TAG_LENGTH = 128

    /** Get existing key or create a new biometric-bound AES-256 key. */
    fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        keyStore.getKey(KEY_ALIAS, null)?.let { return it as SecretKey }

        // Try StrongBox first; fall back to a TEE-backed key if the device
        // has no StrongBox or it rejects this key spec.
        return try {
            generateKey(strongBox = true)
        } catch (_: StrongBoxUnavailableException) {
            generateKey(strongBox = false)
        }
    }

    private fun generateKey(strongBox: Boolean): SecretKey {
        val builder = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setUserAuthenticationRequired(true)
            .setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
            .setInvalidatedByBiometricEnrollment(true)

        if (strongBox) {
            builder.setIsStrongBoxBacked(true)
        }

        val generator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES,
            ANDROID_KEYSTORE,
        )
        generator.init(builder.build())
        return generator.generateKey()
    }

    /** Create a Cipher initialized for encryption. Pass to BiometricPrompt CryptoObject. */
    fun getEncryptCipher(): Cipher {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        return cipher
    }

    /** Create a Cipher initialized for decryption with the given IV. Pass to BiometricPrompt. */
    fun getDecryptCipher(iv: ByteArray): Cipher {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        val spec = GCMParameterSpec(GCM_TAG_LENGTH, iv)
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), spec)
        return cipher
    }

    /** Encrypt plaintext bytes with an already-authenticated cipher. */
    fun encrypt(cipher: Cipher, plaintext: ByteArray): EncryptedBlob {
        val ciphertext = cipher.doFinal(plaintext)
        return EncryptedBlob(iv = cipher.iv.copyOf(), ciphertext = ciphertext)
    }

    /** Decrypt an encrypted blob with an already-authenticated cipher. */
    fun decrypt(cipher: Cipher, blob: EncryptedBlob): ByteArray {
        return cipher.doFinal(blob.ciphertext)
    }

    /** Delete the keystore key (used when clearing seed). */
    fun deleteKey() {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        if (keyStore.containsAlias(KEY_ALIAS)) {
            keyStore.deleteEntry(KEY_ALIAS)
        }
    }

    /** Check if a key already exists. */
    fun hasKey(): Boolean {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        return keyStore.containsAlias(KEY_ALIAS)
    }
}

/** Encrypted data with its IV for later decryption. */
data class EncryptedBlob(val iv: ByteArray, val ciphertext: ByteArray)
