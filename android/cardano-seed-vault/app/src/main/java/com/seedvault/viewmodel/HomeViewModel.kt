package com.seedvault.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import com.seedvault.crypto.KeystoreManager
import com.seedvault.crypto.SecureStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class HomeViewModel(application: Application) : AndroidViewModel(application) {

    private val secureStore = SecureStore(application)

    private val _hasSeed = MutableStateFlow(secureStore.hasMnemonic())
    val hasSeed: StateFlow<Boolean> = _hasSeed.asStateFlow()

    fun refresh() {
        _hasSeed.value = secureStore.hasMnemonic()
    }

    /** Delete the stored seed and keystore key. */
    fun deleteSeed() {
        secureStore.clear()
        KeystoreManager.deleteKey()
        _hasSeed.value = false
    }
}
