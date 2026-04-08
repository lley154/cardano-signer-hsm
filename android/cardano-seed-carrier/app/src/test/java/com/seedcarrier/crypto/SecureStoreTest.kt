package com.seedcarrier.crypto

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class SecureStoreTest {

    private lateinit var store: SecureStore

    @Before
    fun setup() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        store = SecureStore(context)
        store.clear()
    }

    @Test
    fun `hasMnemonic returns false when empty`() {
        assertFalse(store.hasMnemonic())
    }

    @Test
    fun `saveMnemonic then hasMnemonic returns true`() {
        val blob = EncryptedBlob(
            iv = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12),
            ciphertext = byteArrayOf(100, 101, 102, 103),
        )
        store.saveMnemonic(blob)
        assertTrue(store.hasMnemonic())
    }

    @Test
    fun `loadMnemonic returns null when empty`() {
        assertNull(store.loadMnemonic())
    }

    @Test
    fun `saveMnemonic then loadMnemonic round-trips data correctly`() {
        val iv = byteArrayOf(10, 20, 30, 40, 50, 60, 70, 80, 90, 100, 110, 120)
        val ciphertext = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 10)

        store.saveMnemonic(EncryptedBlob(iv, ciphertext))

        val loaded = store.loadMnemonic()
        assertNotNull(loaded)
        assertArrayEquals(iv, loaded!!.iv)
        assertArrayEquals(ciphertext, loaded.ciphertext)
    }

    @Test
    fun `clear removes stored mnemonic`() {
        store.saveMnemonic(EncryptedBlob(
            iv = byteArrayOf(1, 2, 3),
            ciphertext = byteArrayOf(4, 5, 6),
        ))
        assertTrue(store.hasMnemonic())

        store.clear()
        assertFalse(store.hasMnemonic())
        assertNull(store.loadMnemonic())
    }

    @Test
    fun `overwriting mnemonic replaces previous data`() {
        val blob1 = EncryptedBlob(
            iv = byteArrayOf(1, 1, 1),
            ciphertext = byteArrayOf(2, 2, 2),
        )
        val blob2 = EncryptedBlob(
            iv = byteArrayOf(3, 3, 3),
            ciphertext = byteArrayOf(4, 4, 4),
        )

        store.saveMnemonic(blob1)
        store.saveMnemonic(blob2)

        val loaded = store.loadMnemonic()
        assertNotNull(loaded)
        assertArrayEquals(byteArrayOf(3, 3, 3), loaded!!.iv)
        assertArrayEquals(byteArrayOf(4, 4, 4), loaded.ciphertext)
    }

    @Test
    fun `handles large ciphertext blobs`() {
        val iv = ByteArray(12) { it.toByte() }
        val ciphertext = ByteArray(2048) { (it % 256).toByte() }

        store.saveMnemonic(EncryptedBlob(iv, ciphertext))

        val loaded = store.loadMnemonic()
        assertNotNull(loaded)
        assertArrayEquals(iv, loaded!!.iv)
        assertArrayEquals(ciphertext, loaded.ciphertext)
    }

    @Test
    fun `separate SecureStore instances share the same data`() {
        val context = ApplicationProvider.getApplicationContext<Context>()

        val store1 = SecureStore(context)
        val store2 = SecureStore(context)

        val blob = EncryptedBlob(
            iv = byteArrayOf(5, 5, 5),
            ciphertext = byteArrayOf(9, 9, 9),
        )

        store1.saveMnemonic(blob)
        assertTrue(store2.hasMnemonic())

        val loaded = store2.loadMnemonic()
        assertNotNull(loaded)
        assertArrayEquals(blob.iv, loaded!!.iv)
        assertArrayEquals(blob.ciphertext, loaded.ciphertext)
    }
}
