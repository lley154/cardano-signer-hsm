package com.seedcarrier.biometric

import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import javax.crypto.Cipher
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine

/** Result of a biometric check. */
enum class BiometricStatus {
    AVAILABLE,
    NOT_ENROLLED,
    NOT_AVAILABLE,
}

/** Wraps BiometricPrompt for use with coroutines and CryptoObject. */
object BiometricHelper {

    fun checkAvailability(activity: FragmentActivity): BiometricStatus {
        return when (BiometricManager.from(activity).canAuthenticate(BIOMETRIC_STRONG)) {
            BiometricManager.BIOMETRIC_SUCCESS -> BiometricStatus.AVAILABLE
            BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED -> BiometricStatus.NOT_ENROLLED
            else -> BiometricStatus.NOT_AVAILABLE
        }
    }

    /**
     * Show biometric prompt with a CryptoObject.
     * Returns the authenticated Cipher on success.
     * Throws [BiometricException] on failure or cancellation.
     */
    suspend fun authenticate(
        activity: FragmentActivity,
        cipher: Cipher,
        title: String = "Unlock Seed",
        subtitle: String = "Authenticate to access your mnemonic",
    ): Cipher = suspendCancellableCoroutine { cont ->
        val executor = ContextCompat.getMainExecutor(activity)

        val callback = object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                val authedCipher = result.cryptoObject?.cipher
                if (authedCipher != null && cont.isActive) {
                    cont.resume(authedCipher)
                } else if (cont.isActive) {
                    cont.resumeWithException(BiometricException("No cipher in result"))
                }
            }

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                if (cont.isActive) {
                    cont.resumeWithException(BiometricException(errString.toString()))
                }
            }

            override fun onAuthenticationFailed() {
                // Called on a single failed attempt; prompt stays open for retry.
                // Don't cancel — the user can try again.
            }
        }

        val prompt = BiometricPrompt(activity, executor, callback)

        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .setSubtitle(subtitle)
            .setNegativeButtonText("Cancel")
            .setAllowedAuthenticators(BIOMETRIC_STRONG)
            .build()

        prompt.authenticate(info, BiometricPrompt.CryptoObject(cipher))

        cont.invokeOnCancellation { prompt.cancelAuthentication() }
    }
}

class BiometricException(message: String) : Exception(message)
