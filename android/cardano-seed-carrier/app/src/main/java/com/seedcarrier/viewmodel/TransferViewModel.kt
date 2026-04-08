package com.seedcarrier.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import com.seedcarrier.crypto.KeystoreManager
import com.seedcarrier.crypto.SecureStore
import com.seedcarrier.server.SeedServer
import com.seedcarrier.server.TokenGenerator
import javax.crypto.Cipher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class TransferState {
    IDLE,
    AWAITING_BIOMETRIC,
    AWAITING_PASSPHRASE,
    SERVING,
    COMPLETE,
    ERROR,
}

class TransferViewModel(application: Application) : AndroidViewModel(application) {

    private val secureStore = SecureStore(application)

    private val _state = MutableStateFlow(TransferState.IDLE)
    val state: StateFlow<TransferState> = _state.asStateFlow()

    private val _token = MutableStateFlow("")
    val token: StateFlow<String> = _token.asStateFlow()

    private val _message = MutableStateFlow("")
    val message: StateFlow<String> = _message.asStateFlow()

    private var decryptedMnemonic: CharArray? = null
    private var server: SeedServer? = null

    /** Step 1: Prepare the decrypt cipher for biometric auth. */
    fun prepareDecryptCipher(): Cipher? {
        return try {
            val blob = secureStore.loadMnemonic() ?: run {
                _state.value = TransferState.ERROR
                _message.value = "No stored seed found"
                return null
            }
            _state.value = TransferState.AWAITING_BIOMETRIC
            KeystoreManager.getDecryptCipher(blob.iv)
        } catch (e: Exception) {
            _state.value = TransferState.ERROR
            _message.value = "Keystore error: ${e.message}"
            null
        }
    }

    /** Step 2: Called after biometric success. Decrypts the mnemonic. */
    fun onBiometricSuccess(cipher: Cipher) {
        try {
            val blob = secureStore.loadMnemonic() ?: run {
                _state.value = TransferState.ERROR
                _message.value = "No stored seed found"
                return
            }
            val plaintext = KeystoreManager.decrypt(cipher, blob)
            decryptedMnemonic = String(plaintext, Charsets.UTF_8).toCharArray()
            plaintext.fill(0)
            _state.value = TransferState.AWAITING_PASSPHRASE
        } catch (e: Exception) {
            _state.value = TransferState.ERROR
            _message.value = "Decryption failed: ${e.message}"
        }
    }

    /** Step 3: Start the one-shot seed server with the passphrase. */
    fun startServer(passphrase: String) {
        val mnemonic = decryptedMnemonic ?: run {
            _state.value = TransferState.ERROR
            _message.value = "No decrypted mnemonic"
            return
        }

        try {
            val oneTimeToken = TokenGenerator.generate()
            _token.value = oneTimeToken

            server = SeedServer(
                mnemonic = mnemonic,
                passphrase = passphrase,
                token = oneTimeToken,
                onComplete = { success, msg ->
                    _state.value = if (success) TransferState.COMPLETE else TransferState.ERROR
                    _message.value = msg
                    decryptedMnemonic = null // Already zeroized by server
                },
            )
            server?.start()
            _state.value = TransferState.SERVING
            _message.value = "Server listening on 127.0.0.1:${SeedServer.PORT}"
        } catch (e: Exception) {
            _state.value = TransferState.ERROR
            _message.value = "Failed to start server: ${e.message}"
            zeroize()
        }
    }

    /** Cancel and clean up. */
    fun cancel() {
        zeroize()
        try { server?.stop() } catch (_: Exception) {}
        server = null
        _state.value = TransferState.IDLE
        _token.value = ""
        _message.value = ""
    }

    private fun zeroize() {
        decryptedMnemonic?.fill('\u0000')
        decryptedMnemonic = null
    }

    override fun onCleared() {
        super.onCleared()
        zeroize()
        try { server?.stop() } catch (_: Exception) {}
    }
}
