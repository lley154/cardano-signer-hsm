package com.seedcarrier.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import com.seedcarrier.ui.screens.TransferScreen
import com.seedcarrier.ui.theme.SeedCarrierTheme
import com.seedcarrier.viewmodel.TransferState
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
            SeedCarrierTheme {
                TransferScreen(
                    state = TransferState.IDLE,
                    token = "",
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
            SeedCarrierTheme {
                TransferScreen(
                    state = TransferState.IDLE,
                    token = "",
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
            SeedCarrierTheme {
                TransferScreen(
                    state = TransferState.AWAITING_BIOMETRIC,
                    token = "",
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
    fun awaitingPassphrase_showsEntryFieldAndSubmit() {
        composeTestRule.setContent {
            SeedCarrierTheme {
                TransferScreen(
                    state = TransferState.AWAITING_PASSPHRASE,
                    token = "",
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
        composeTestRule.onNodeWithText("Start Server").assertIsDisplayed()
    }

    @Test
    fun awaitingPassphrase_submitCallsCallbackWithPassphrase() {
        var submitted = ""
        composeTestRule.setContent {
            SeedCarrierTheme {
                TransferScreen(
                    state = TransferState.AWAITING_PASSPHRASE,
                    token = "",
                    message = "",
                    onBiometricRequest = {},
                    onPassphraseSubmit = { submitted = it },
                    onCancel = {},
                    onBack = {},
                )
            }
        }

        composeTestRule.onNodeWithText("Passphrase").performTextInput("my-secret")
        composeTestRule.onNodeWithText("Start Server").performClick()
        assertEquals("my-secret", submitted)
    }

    @Test
    fun servingState_showsTokenAndInstructions() {
        val testToken = "abc123-test-token-xyz"
        composeTestRule.setContent {
            SeedCarrierTheme {
                TransferScreen(
                    state = TransferState.SERVING,
                    token = testToken,
                    message = "Server listening on 127.0.0.1:8730",
                    onBiometricRequest = {},
                    onPassphraseSubmit = {},
                    onCancel = {},
                    onBack = {},
                )
            }
        }

        composeTestRule.onNodeWithText("Waiting for connection...").assertIsDisplayed()
        composeTestRule.onNodeWithText(testToken).assertIsDisplayed()
        composeTestRule.onNodeWithText("Authorization Token:").assertIsDisplayed()
        composeTestRule.onNodeWithText("Cancel").assertIsDisplayed()
    }

    @Test
    fun servingState_cancelCallsCallback() {
        var cancelled = false
        composeTestRule.setContent {
            SeedCarrierTheme {
                TransferScreen(
                    state = TransferState.SERVING,
                    token = "token",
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
            SeedCarrierTheme {
                TransferScreen(
                    state = TransferState.COMPLETE,
                    token = "",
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
            SeedCarrierTheme {
                TransferScreen(
                    state = TransferState.COMPLETE,
                    token = "",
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
            SeedCarrierTheme {
                TransferScreen(
                    state = TransferState.ERROR,
                    token = "",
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
            SeedCarrierTheme {
                TransferScreen(
                    state = TransferState.ERROR,
                    token = "",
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
