package com.seedcarrier.crypto

import android.content.Context
import android.util.Base64

/**
 * Persists the encrypted mnemonic blob in SharedPreferences.
 * The actual encryption is handled by KeystoreManager — this stores only ciphertext + IV.
 */
class SecureStore(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun saveMnemonic(blob: EncryptedBlob) {
        prefs.edit()
            .putString(KEY_IV, Base64.encodeToString(blob.iv, Base64.NO_WRAP))
            .putString(KEY_CIPHERTEXT, Base64.encodeToString(blob.ciphertext, Base64.NO_WRAP))
            .apply()
    }

    fun loadMnemonic(): EncryptedBlob? {
        val ivStr = prefs.getString(KEY_IV, null) ?: return null
        val ctStr = prefs.getString(KEY_CIPHERTEXT, null) ?: return null
        return EncryptedBlob(
            iv = Base64.decode(ivStr, Base64.NO_WRAP),
            ciphertext = Base64.decode(ctStr, Base64.NO_WRAP),
        )
    }

    fun hasMnemonic(): Boolean {
        return prefs.contains(KEY_IV) && prefs.contains(KEY_CIPHERTEXT)
    }

    fun clear() {
        prefs.edit().clear().apply()
    }

    companion object {
        private const val PREFS_NAME = "seed_carrier_secure"
        private const val KEY_IV = "mnemonic_iv"
        private const val KEY_CIPHERTEXT = "mnemonic_ciphertext"
    }
}
