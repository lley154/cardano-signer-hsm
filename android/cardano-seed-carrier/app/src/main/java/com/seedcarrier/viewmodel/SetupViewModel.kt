package com.seedcarrier.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import com.seedcarrier.crypto.Bip39Generator
import com.seedcarrier.crypto.KeystoreManager
import com.seedcarrier.crypto.SecureStore
import javax.crypto.Cipher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Manages the seed generation → confirm → encrypt → store flow.
 * Scoped to the setup navigation graph so the mnemonic survives across screens.
 */
class SetupViewModel(application: Application) : AndroidViewModel(application) {

    private val secureStore = SecureStore(application)

    private var _mnemonic: CharArray? = null
    val words: List<String>
        get() = _mnemonic?.let { Bip39Generator.toWordList(it) } ?: emptyList()

    private val _confirmState = MutableStateFlow(ConfirmState())
    val confirmState: StateFlow<ConfirmState> = _confirmState.asStateFlow()

    /** Generate a fresh 24-word mnemonic. */
    fun generateMnemonic() {
        // Zeroize previous if any
        _mnemonic?.fill('\u0000')
        _mnemonic = Bip39Generator.generate()
        _confirmState.value = ConfirmState()
    }

    /** User taps a word during confirmation. Returns true if correct. */
    fun confirmWord(word: String): Boolean {
        val state = _confirmState.value
        val expectedIndex = state.confirmedCount
        val expected = words.getOrNull(expectedIndex) ?: return false

        if (word != expected) {
            _confirmState.value = state.copy(lastError = "Wrong word — expected #${expectedIndex + 1}")
            return false
        }

        _confirmState.value = state.copy(
            confirmedCount = expectedIndex + 1,
            lastError = null,
        )
        return true
    }

    /** Reset the confirmation state (user wants to start over). */
    fun resetConfirmation() {
        _confirmState.value = ConfirmState()
    }

    val isConfirmComplete: Boolean
        get() = _confirmState.value.confirmedCount == words.size && words.isNotEmpty()

    /**
     * Encrypt the mnemonic with the biometric-authenticated cipher and persist.
     * Call after BiometricPrompt succeeds with an encrypt cipher.
     */
    fun encryptAndStore(cipher: Cipher) {
        val mnemonic = _mnemonic ?: throw IllegalStateException("No mnemonic generated")
        val plaintext = String(mnemonic).toByteArray(Charsets.UTF_8)
        try {
            val blob = KeystoreManager.encrypt(cipher, plaintext)
            secureStore.saveMnemonic(blob)
        } finally {
            plaintext.fill(0)
        }
    }

    override fun onCleared() {
        super.onCleared()
        _mnemonic?.fill('\u0000')
        _mnemonic = null
    }
}

data class ConfirmState(
    val confirmedCount: Int = 0,
    val lastError: String? = null,
)
