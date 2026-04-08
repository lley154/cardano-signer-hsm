package com.seedcarrier.crypto

import cash.z.ecc.android.bip39.Mnemonics
import cash.z.ecc.android.bip39.Mnemonics.MnemonicCode
import cash.z.ecc.android.bip39.Mnemonics.WordCount

/**
 * BIP39 mnemonic generation using zcash kotlin-bip39.
 * All sensitive data returned as CharArray for explicit zeroization.
 */
object Bip39Generator {

    /** Generate a new 24-word BIP39 mnemonic as a CharArray. Caller must zeroize. */
    fun generate(): CharArray {
        val mnemonicCode = MnemonicCode(WordCount.COUNT_24)
        return mnemonicCode.chars
    }

    /** Validate that a mnemonic string is well-formed. */
    fun validate(mnemonic: CharArray): Boolean {
        return try {
            val code = MnemonicCode(mnemonic)
            code.validate()
            true
        } catch (_: Mnemonics.InvalidWordException) {
            false
        } catch (_: Mnemonics.ChecksumException) {
            false
        } catch (_: Mnemonics.WordCountException) {
            false
        }
    }

    /** Split a mnemonic CharArray into individual words. */
    fun toWordList(mnemonic: CharArray): List<String> {
        return String(mnemonic).split(" ")
    }

    /** Get the full BIP39 English word list (for confirmation UI). */
    fun wordList(): List<String> {
        return Mnemonics.getCachedWords(java.util.Locale.ENGLISH.language)
    }
}
