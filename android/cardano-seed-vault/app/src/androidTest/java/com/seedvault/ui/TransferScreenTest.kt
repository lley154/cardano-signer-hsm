package com.seedvault.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import com.seedvault.ui.screens.TransferScreen
import com.seedvault.ui.theme.SeedVaultTheme
import com.seedvault.viewmodel.TransferState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class TransferScreenTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun idleState_showsAuthenticateButton() {
        composeTestRule.setContent {
            SeedVaultTheme {
                TransferScreen(
                    state = TransferState.IDLE,
                    message = "",
                    onBiometricRequest = {},
                    onPassphraseSubmit = {},
                    onCancel = {},
                    onBack = {},
                )
            }
        }

        composeTestRule.onNodeWithText("Authenticate & Transfer").assertIsDisplayed()
    }

    @Test
    fun idleState_clickAuthenticateCallsCallback() {
        var called = false
        composeTestRule.setContent {
            SeedVaultTheme {
                TransferScreen(
                    state = TransferState.IDLE,
                    message = "",
                    onBiometricRequest = { called = true },
                    onPassphraseSubmit = {},
                    onCancel = {},
                    onBack = {},
                )
            }
        }

        composeTestRule.onNodeWithText("Authenticate & Transfer").performClick()
        assertTrue(called)
    }

    @Test
    fun awaitingBiometric_showsWaitingMessage() {
        composeTestRule.setContent {
            SeedVaultTheme {
                TransferScreen(
                    state = TransferState.AWAITING_BIOMETRIC,
                    message = "",
                    onBiometricRequest = {},
                    onPassphraseSubmit = {},
                    onCancel = {},
                    onBack = {},
                )
            }
        }

        composeTestRule.onNodeWithText("Waiting for biometric authentication...")
            .assertIsDisplayed()
    }

    @Test
    fun awaitingPassphrase_showsEntryFieldAndContinue() {
        composeTestRule.setContent {
            SeedVaultTheme {
                TransferScreen(
                    state = TransferState.AWAITING_PASSPHRASE,
                    message = "",
                    onBiometricRequest = {},
                    onPassphraseSubmit = {},
                    onCancel = {},
                    onBack = {},
                )
            }
        }

        composeTestRule.onNodeWithText("Enter your passphrase (25th word)")
            .assertIsDisplayed()
        composeTestRule.onNodeWithText("Continue").assertIsDisplayed()
    }

    @Test
    fun awaitingPassphrase_submitCallsCallbackWithPassphrase() {
        var submitted = ""
        composeTestRule.setContent {
            SeedVaultTheme {
                TransferScreen(
                    state = TransferState.AWAITING_PASSPHRASE,
                    message = "",
                    onBiometricRequest = {},
                    onPassphraseSubmit = { submitted = it },
                    onCancel = {},
                    onBack = {},
                )
            }
        }

        composeTestRule.onNodeWithText("Passphrase").performTextInput("my-secret")
        composeTestRule.onNodeWithText("Continue").performClick()
        assertEquals("my-secret", submitted)
    }

    @Test
    fun awaitingUsb_showsConnectInstructions() {
        composeTestRule.setContent {
            SeedVaultTheme {
                TransferScreen(
                    state = TransferState.AWAITING_USB,
                    message = "",
                    onBiometricRequest = {},
                    onPassphraseSubmit = {},
                    onCancel = {},
                    onBack = {},
                )
            }
        }

        composeTestRule.onNodeWithText("Waiting for host to connect").assertIsDisplayed()
        composeTestRule.onNodeWithText("    python scripts/provision_key.py").assertIsDisplayed()
    }

    @Test
    fun awaitingUsb_cancelCallsCallback() {
        var cancelled = false
        composeTestRule.setContent {
            SeedVaultTheme {
                TransferScreen(
                    state = TransferState.AWAITING_USB,
                    message = "",
                    onBiometricRequest = {},
                    onPassphraseSubmit = {},
                    onCancel = { cancelled = true },
                    onBack = {},
                )
            }
        }

        composeTestRule.onNodeWithText("Cancel").performClick()
        assertTrue(cancelled)
    }

    @Test
    fun servingState_showsTransferringMessage() {
        composeTestRule.setContent {
            SeedVaultTheme {
                TransferScreen(
                    state = TransferState.SERVING,
                    // The ViewModel passes an empty message for SERVING — the
                    // "Transferring seed…" text is the screen's hardcoded title.
                    message = "",
                    onBiometricRequest = {},
                    onPassphraseSubmit = {},
                    onCancel = {},
                    onBack = {},
                )
            }
        }

        composeTestRule.onNodeWithText("Transferring seed…").assertIsDisplayed()
        composeTestRule.onNodeWithText("Cancel").assertIsDisplayed()
    }

    @Test
    fun servingState_cancelCallsCallback() {
        var cancelled = false
        composeTestRule.setContent {
            SeedVaultTheme {
                TransferScreen(
                    state = TransferState.SERVING,
                    message = "",
                    onBiometricRequest = {},
                    onPassphraseSubmit = {},
                    onCancel = { cancelled = true },
                    onBack = {},
                )
            }
        }

        composeTestRule.onNodeWithText("Cancel").performClick()
        assertTrue(cancelled)
    }

    @Test
    fun completeState_showsSuccessAndDoneButton() {
        composeTestRule.setContent {
            SeedVaultTheme {
                TransferScreen(
                    state = TransferState.COMPLETE,
                    message = "Seed delivered successfully",
                    onBiometricRequest = {},
                    onPassphraseSubmit = {},
                    onCancel = {},
                    onBack = {},
                )
            }
        }

        composeTestRule.onNodeWithText("Seed delivered successfully").assertIsDisplayed()
        composeTestRule.onNodeWithText("Done").assertIsDisplayed()
    }

    @Test
    fun completeState_doneCallsBack() {
        var backed = false
        composeTestRule.setContent {
            SeedVaultTheme {
                TransferScreen(
                    state = TransferState.COMPLETE,
                    message = "Seed delivered successfully",
                    onBiometricRequest = {},
                    onPassphraseSubmit = {},
                    onCancel = {},
                    onBack = { backed = true },
                )
            }
        }

        composeTestRule.onNodeWithText("Done").performClick()
        assertTrue(backed)
    }

    @Test
    fun errorState_showsErrorMessageAndRetry() {
        composeTestRule.setContent {
            SeedVaultTheme {
                TransferScreen(
                    state = TransferState.ERROR,
                    message = "Keystore error: key invalidated",
                    onBiometricRequest = {},
                    onPassphraseSubmit = {},
                    onCancel = {},
                    onBack = {},
                )
            }
        }

        composeTestRule.onNodeWithText("Keystore error: key invalidated").assertIsDisplayed()
        composeTestRule.onNodeWithText("Retry").assertIsDisplayed()
        composeTestRule.onNodeWithText("Back").assertIsDisplayed()
    }

    @Test
    fun errorState_retryCallsBiometricRequest() {
        var retried = false
        composeTestRule.setContent {
            SeedVaultTheme {
                TransferScreen(
                    state = TransferState.ERROR,
                    message = "Error",
                    onBiometricRequest = { retried = true },
                    onPassphraseSubmit = {},
                    onCancel = {},
                    onBack = {},
                )
            }
        }

        composeTestRule.onNodeWithText("Retry").performClick()
        assertTrue(retried)
    }
}
