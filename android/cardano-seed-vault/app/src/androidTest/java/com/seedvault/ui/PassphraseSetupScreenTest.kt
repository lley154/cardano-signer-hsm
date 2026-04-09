package com.seedvault.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.seedvault.ui.screens.PassphraseSetupScreen
import com.seedvault.ui.theme.SeedVaultTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class PassphraseSetupScreenTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun displaysPassphraseFields() {
        composeTestRule.setContent {
            SeedVaultTheme {
                PassphraseSetupScreen(onEncryptAndStore = {}, onSkip = {})
            }
        }

        composeTestRule.onNodeWithText("Passphrase (Optional)").assertIsDisplayed()
        composeTestRule.onNodeWithText("Passphrase").assertIsDisplayed()
        composeTestRule.onNodeWithText("Confirm Passphrase").assertIsDisplayed()
    }

    @Test
    fun displaysStoreAndSkipButtons() {
        composeTestRule.setContent {
            SeedVaultTheme {
                PassphraseSetupScreen(onEncryptAndStore = {}, onSkip = {})
            }
        }

        composeTestRule.onNodeWithText("Store Seed (No Passphrase)").assertIsDisplayed()
        composeTestRule.onNodeWithText("Skip — No Passphrase").assertIsDisplayed()
    }

    @Test
    fun displaysNotStoredWarning() {
        composeTestRule.setContent {
            SeedVaultTheme {
                PassphraseSetupScreen(onEncryptAndStore = {}, onSkip = {})
            }
        }

        composeTestRule.onNodeWithText("The passphrase is NOT stored on this device. You must remember it.")
            .assertIsDisplayed()
    }

    @Test
    fun skipButton_callsCallback() {
        var skipped = false
        composeTestRule.setContent {
            SeedVaultTheme {
                PassphraseSetupScreen(
                    onEncryptAndStore = {},
                    onSkip = { skipped = true },
                )
            }
        }

        composeTestRule.onNodeWithText("Skip — No Passphrase").performClick()
        assertTrue(skipped)
    }

    @Test
    fun storeButton_callsCallback() {
        var stored = false
        composeTestRule.setContent {
            SeedVaultTheme {
                PassphraseSetupScreen(
                    onEncryptAndStore = { stored = true },
                    onSkip = {},
                )
            }
        }

        composeTestRule.onNodeWithText("Store Seed (No Passphrase)").performClick()
        assertTrue(stored)
    }
}
