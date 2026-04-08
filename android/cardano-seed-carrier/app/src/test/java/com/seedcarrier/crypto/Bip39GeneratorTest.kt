package com.seedcarrier.crypto

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class Bip39GeneratorTest {

    private var mnemonic: CharArray? = null

    @After
    fun tearDown() {
        mnemonic?.fill('\u0000')
    }

    @Test
    fun `generate returns 24-word mnemonic`() {
        mnemonic = Bip39Generator.generate()
        val words = Bip39Generator.toWordList(mnemonic!!)
        assertEquals(24, words.size)
    }

    @Test
    fun `generate returns space-separated words`() {
        mnemonic = Bip39Generator.generate()
        val str = String(mnemonic!!)
        assertTrue("Mnemonic should contain spaces", str.contains(' '))
        assertFalse("Words should not be empty", str.startsWith(" "))
        assertFalse("Words should not end with space", str.endsWith(" "))
    }

    @Test
    fun `generated mnemonic validates successfully`() {
        mnemonic = Bip39Generator.generate()
        assertTrue(Bip39Generator.validate(mnemonic!!))
    }

    @Test
    fun `invalid mnemonic fails validation`() {
        val invalid = "not a valid mnemonic at all these words are wrong completely".toCharArray()
        assertFalse(Bip39Generator.validate(invalid))
    }

    @Test
    fun `two generated mnemonics are different`() {
        val m1 = Bip39Generator.generate()
        val m2 = Bip39Generator.generate()
        try {
            assertNotEquals(String(m1), String(m2))
        } finally {
            m1.fill('\u0000')
            m2.fill('\u0000')
        }
    }

    @Test
    fun `toWordList splits correctly`() {
        val chars = "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon about".toCharArray()
        val words = Bip39Generator.toWordList(chars)
        assertEquals(12, words.size)
        assertEquals("abandon", words[0])
        assertEquals("about", words[11])
    }

    @Test
    fun `all generated words are from BIP39 wordlist`() {
        mnemonic = Bip39Generator.generate()
        val words = Bip39Generator.toWordList(mnemonic!!)
        val wordList = Bip39Generator.wordList()
        words.forEach { word ->
            assertTrue(
                "Word '$word' should be in BIP39 wordlist",
                word in wordList,
            )
        }
    }

    @Test
    fun `wordList returns 2048 English words`() {
        val words = Bip39Generator.wordList()
        assertEquals(2048, words.size)
        // Spot-check known BIP39 words
        assertTrue("abandon" in words)
        assertTrue("zoo" in words)
        assertTrue("ability" in words)
    }

    @Test
    fun `mnemonic CharArray can be zeroized`() {
        mnemonic = Bip39Generator.generate()
        // Verify it's non-zero before
        assertTrue(mnemonic!!.any { it != '\u0000' })

        mnemonic!!.fill('\u0000')
        assertTrue(mnemonic!!.all { it == '\u0000' })
    }

    @Test
    fun `wrong word count fails validation`() {
        // 12 valid words but we're expecting BIP39 validity (which 12 words can be valid)
        // Use a truncated 24-word mnemonic to get wrong checksum
        val m = Bip39Generator.generate()
        try {
            val words = Bip39Generator.toWordList(m)
            // Take only 10 words — invalid word count
            val truncated = words.take(10).joinToString(" ").toCharArray()
            assertFalse(Bip39Generator.validate(truncated))
        } finally {
            m.fill('\u0000')
        }
    }
}
