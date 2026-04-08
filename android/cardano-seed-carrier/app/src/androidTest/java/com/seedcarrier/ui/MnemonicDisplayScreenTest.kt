package com.seedcarrier.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.seedcarrier.ui.screens.MnemonicDisplayScreen
import com.seedcarrier.ui.theme.SeedCarrierTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class MnemonicDisplayScreenTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val testWords = listOf(
        "abandon", "ability", "able", "about", "above", "absent",
        "absorb", "abstract", "absurd", "abuse", "access", "accident",
        "account", "accuse", "achieve", "acid", "acoustic", "acquire",
        "across", "act", "action", "actor", "actress", "actual",
    )

    @Test
    fun displaysAllWords() {
        composeTestRule.setContent {
            SeedCarrierTheme {
                MnemonicDisplayScreen(words = testWords, onConfirmed = {})
            }
        }

        // Check first and last words are displayed
        composeTestRule.onNodeWithText("abandon").assertIsDisplayed()
        composeTestRule.onNodeWithText("actual").assertIsDisplayed()
    }

    @Test
    fun displaysWordNumbers() {
        composeTestRule.setContent {
            SeedCarrierTheme {
                MnemonicDisplayScreen(words = testWords, onConfirmed = {})
            }
        }

        composeTestRule.onNodeWithText("1.").assertIsDisplayed()
        composeTestRule.onNodeWithText("24.").assertIsDisplayed()
    }

    @Test
    fun continueButtonDisabledByDefault() {
        composeTestRule.setContent {
            SeedCarrierTheme {
                MnemonicDisplayScreen(words = testWords, onConfirmed = {})
            }
        }

        composeTestRule.onNodeWithText("Continue to Verification").assertIsNotEnabled()
    }

    @Test
    fun continueButtonEnabledAfterCheckbox() {
        var confirmed = false
        composeTestRule.setContent {
            SeedCarrierTheme {
                MnemonicDisplayScreen(words = testWords, onConfirmed = { confirmed = true })
            }
        }

        // Tap the checkbox text to toggle
        composeTestRule.onNodeWithText("I have written down these 24 words").performClick()

        // Now continue should be clickable
        composeTestRule.onNodeWithText("Continue to Verification").performClick()
        assertTrue(confirmed)
    }
}
