package com.seedvault.viewmodel

import android.app.Application
import android.content.Context
import android.hardware.usb.UsbAccessory
import android.hardware.usb.UsbManager
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.seedvault.crypto.KeystoreManager
import com.seedvault.crypto.SecureStore
import com.seedvault.crypto.accessory.AccessoryEvents
import com.seedvault.crypto.accessory.AccessoryServer
import javax.crypto.Cipher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

enum class TransferState {
    IDLE,
    AWAITING_BIOMETRIC,
    AWAITING_PASSPHRASE,
    AWAITING_USB,
    SERVING,
    COMPLETE,
    ERROR,
}

class TransferViewModel(application: Application) : AndroidViewModel(application) {

    private val secureStore = SecureStore(application)

    private val _state = MutableStateFlow(TransferState.IDLE)
    val state: StateFlow<TransferState> = _state.asStateFlow()

    private val _message = MutableStateFlow("")
    val message: StateFlow<String> = _message.asStateFlow()

    private var decryptedMnemonic: CharArray? = null
    private var passphrase: String = ""
    private var server: AccessoryServer? = null

    init {
        // Wire the activity-level USB events into our state machine.
        //
        // We only consume the pending accessory if rememberAccessory()
        // actually used it. Otherwise it sits in AccessoryEvents until
        // setPassphrase() transitions us to AWAITING_USB and re-checks it.
        // The previous version eagerly cleared pending here even when the
        // state was IDLE, which lost the accessory and stranded the user
        // on the AWAITING_USB screen forever.
        viewModelScope.launch {
            AccessoryEvents.pendingAccessory.collect { acc ->
                if (acc != null && rememberAccessory(acc)) {
                    AccessoryEvents.consumeAttached()
                }
            }
        }
        // drop(1) skips the initial value=0; we only react to *increments*.
        viewModelScope.launch {
            AccessoryEvents.detachTick.drop(1).collect {
                onAccessoryDetached()
            }
        }
    }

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

    /**
     * Step 3: Passphrase entered. Move to AWAITING_USB and immediately attach
     * any accessory that the OS has already buffered (cold-start case).
     */
    fun setPassphrase(pp: String) {
        if (decryptedMnemonic == null) {
            _state.value = TransferState.ERROR
            _message.value = "No decrypted mnemonic"
            return
        }
        passphrase = pp
        _state.value = TransferState.AWAITING_USB
        _message.value = "Waiting for USB accessory…"

        AccessoryEvents.pendingAccessory.value?.let {
            if (rememberAccessory(it)) {
                AccessoryEvents.consumeAttached()
            }
        }
    }

    /**
     * Called when the USB accessory has just attached. If the user is in the
     * right state we attach it and return true so the caller can clear the
     * pending event; otherwise we return false and let the accessory stay
     * pending until [setPassphrase] picks it up.
     */
    private fun rememberAccessory(accessory: UsbAccessory): Boolean {
        if (_state.value != TransferState.AWAITING_USB) {
            // Either too early (no biometric yet — leave it pending in the
            // AccessoryEvents flow for setPassphrase to consume) or too late
            // (already serving).
            return false
        }
        attachAccessory(accessory)
        return true
    }

    private fun attachAccessory(accessory: UsbAccessory) {
        val mnemonic = decryptedMnemonic ?: run {
            _state.value = TransferState.ERROR
            _message.value = "Internal error: no mnemonic"
            return
        }

        val usbManager = getApplication<Application>()
            .getSystemService(Context.USB_SERVICE) as UsbManager

        val srv = AccessoryServer(
            mnemonic = mnemonic,
            passphrase = passphrase,
            onComplete = { success, msg ->
                _state.value = if (success) TransferState.COMPLETE else TransferState.ERROR
                _message.value = msg
                decryptedMnemonic = null // already zeroized by the server
                passphrase = ""
            },
        )
        server = srv
        _state.value = TransferState.SERVING
        // The SERVING screen renders "Transferring seed…" as its title;
        // leave the secondary message blank so the same string isn't shown twice.
        _message.value = ""
        srv.attach(usbManager, accessory)
    }

    private fun onAccessoryDetached() {
        if (_state.value == TransferState.SERVING || _state.value == TransferState.AWAITING_USB) {
            _state.value = TransferState.ERROR
            _message.value = "USB cable disconnected"
            cancel()
        }
    }

    /**
     * Reset transfer state to IDLE: tear down any running server, zero the
     * decrypted mnemonic, clear the passphrase. Used for both genuine
     * cancellation (user tapped Cancel) AND for "fresh transfer" navigation
     * (HomeScreen → Transfer, auto-nav → Transfer).
     *
     * Critically, cancel() **does not** consume the pending accessory. The
     * pending accessory represents an unused USB consent grant from the OS;
     * it should only be consumed by (a) successful attachment in
     * [rememberAccessory] / [setPassphrase], or (b) an explicit OS detach
     * via [onAccessoryDetached]. Consuming it here would let cancel() eat
     * the very accessory that the auto-nav LaunchedEffect is about to use,
     * stranding the user on AWAITING_USB and starving the host bulk pipe.
     */
    fun cancel() {
        try {
            server?.close()
        } catch (_: Exception) {
        }
        server = null
        decryptedMnemonic?.fill('\u0000')
        decryptedMnemonic = null
        passphrase = ""
        _state.value = TransferState.IDLE
        _message.value = ""
    }

    override fun onCleared() {
        super.onCleared()
        cancel()
    }
}
