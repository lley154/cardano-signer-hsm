package com.seedcarrier.crypto

import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.spec.GCMParameterSpec
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests the encrypt/decrypt logic of KeystoreManager using a standard JVM AES key.
 * The Android Keystore binding (biometric auth, hardware-backed key) cannot be tested
 * off-device, but the AES-256-GCM encrypt/decrypt operations are identical.
 */
class KeystoreManagerTest {

    private fun generateTestKey(): javax.crypto.SecretKey {
        val gen = KeyGenerator.getInstance("AES")
        gen.init(256)
        return gen.generateKey()
    }

    private fun encryptCipher(key: javax.crypto.SecretKey): Cipher {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        return cipher
    }

    private fun decryptCipher(key: javax.crypto.SecretKey, iv: ByteArray): Cipher {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
        return cipher
    }

    @Test
    fun `encrypt then decrypt round-trips plaintext`() {
        val key = generateTestKey()
        val plaintext = "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon about".toByteArray()

        val encCipher = encryptCipher(key)
        val blob = KeystoreManager.encrypt(encCipher, plaintext)

        assertNotNull(blob.iv)
        assertNotNull(blob.ciphertext)
        assertTrue("IV should be non-empty", blob.iv.isNotEmpty())
        assertTrue("Ciphertext should be non-empty", blob.ciphertext.isNotEmpty())

        val decCipher = decryptCipher(key, blob.iv)
        val recovered = KeystoreManager.decrypt(decCipher, blob)

        assertArrayEquals(plaintext, recovered)
    }

    @Test
    fun `ciphertext differs from plaintext`() {
        val key = generateTestKey()
        val plaintext = "secret mnemonic words here".toByteArray()

        val blob = KeystoreManager.encrypt(encryptCipher(key), plaintext)

        assertFalse(
            "Ciphertext should not equal plaintext",
            plaintext.contentEquals(blob.ciphertext),
        )
    }

    @Test
    fun `different encryptions produce different ciphertexts`() {
        val key = generateTestKey()
        val plaintext = "same data both times".toByteArray()

        val blob1 = KeystoreManager.encrypt(encryptCipher(key), plaintext)
        val blob2 = KeystoreManager.encrypt(encryptCipher(key), plaintext)

        // GCM uses a random IV each time, so ciphertexts should differ
        assertFalse(
            "Two encryptions of the same data should produce different ciphertext (different IVs)",
            blob1.ciphertext.contentEquals(blob2.ciphertext),
        )
    }

    @Test
    fun `IV is 12 bytes for GCM`() {
        val key = generateTestKey()
        val blob = KeystoreManager.encrypt(encryptCipher(key), "test".toByteArray())
        // Standard GCM IV is 12 bytes
        assertTrue("GCM IV should be 12 bytes", blob.iv.size == 12)
    }

    @Test
    fun `ciphertext includes GCM auth tag`() {
        val key = generateTestKey()
        val plaintext = "hello".toByteArray() // 5 bytes
        val blob = KeystoreManager.encrypt(encryptCipher(key), plaintext)

        // GCM ciphertext = plaintext + 16-byte auth tag
        assertTrue(
            "Ciphertext should be plaintext length + 16 (GCM tag)",
            blob.ciphertext.size == plaintext.size + 16,
        )
    }

    @Test(expected = Exception::class)
    fun `decrypt with wrong key throws`() {
        val key1 = generateTestKey()
        val key2 = generateTestKey()
        val plaintext = "secret".toByteArray()

        val blob = KeystoreManager.encrypt(encryptCipher(key1), plaintext)
        // Decrypt with wrong key should throw AEADBadTagException
        KeystoreManager.decrypt(decryptCipher(key2, blob.iv), blob)
    }

    @Test(expected = Exception::class)
    fun `tampered ciphertext fails authentication`() {
        val key = generateTestKey()
        val plaintext = "secret data".toByteArray()

        val blob = KeystoreManager.encrypt(encryptCipher(key), plaintext)

        // Flip a byte in the ciphertext
        val tampered = blob.ciphertext.copyOf()
        tampered[0] = (tampered[0].toInt() xor 0xFF).toByte()

        val tamperedBlob = EncryptedBlob(blob.iv, tampered)
        KeystoreManager.decrypt(decryptCipher(key, blob.iv), tamperedBlob)
    }

    @Test
    fun `handles large plaintext (full mnemonic)`() {
        val key = generateTestKey()
        // Simulate a 24-word mnemonic (~240 chars)
        val mnemonic = List(24) { "abandon" }.joinToString(" ")
        val plaintext = mnemonic.toByteArray()

        val blob = KeystoreManager.encrypt(encryptCipher(key), plaintext)
        val recovered = KeystoreManager.decrypt(decryptCipher(key, blob.iv), blob)

        assertArrayEquals(plaintext, recovered)
        assertEquals(mnemonic, String(recovered))
    }
}
