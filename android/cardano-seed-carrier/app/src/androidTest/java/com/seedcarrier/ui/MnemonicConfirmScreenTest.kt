package com.seedcarrier.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.seedcarrier.ui.screens.MnemonicConfirmScreen
import com.seedcarrier.ui.theme.SeedCarrierTheme
import com.seedcarrier.viewmodel.ConfirmState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class MnemonicConfirmScreenTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val testWords = listOf(
        "abandon", "ability", "able", "about", "above", "absent",
        "absorb", "abstract", "absurd", "abuse", "access", "accident",
        "account", "accuse", "achieve", "acid", "acoustic", "acquire",
        "across", "act", "action", "actor", "actress", "actual",
    )

    @Test
    fun displaysInstructions() {
        composeTestRule.setContent {
            SeedCarrierTheme {
                MnemonicConfirmScreen(
                    words = testWords,
                    confirmState = ConfirmState(),
                    onWordTapped = {},
                    onReset = {},
                    onComplete = {},
                )
            }
        }

        composeTestRule.onNodeWithText("Verify Recovery Phrase").assertIsDisplayed()
        composeTestRule.onNodeWithText("Select word #1:").assertIsDisplayed()
    }

    @Test
    fun showsShuffledWords() {
        composeTestRule.setContent {
            SeedCarrierTheme {
                MnemonicConfirmScreen(
                    words = testWords,
                    confirmState = ConfirmState(),
                    onWordTapped = {},
                    onReset = {},
                    onComplete = {},
                )
            }
        }

        // All words should be present (shuffled but same words)
        testWords.forEach { word ->
            composeTestRule.onNodeWithText(word).assertIsDisplayed()
        }
    }

    @Test
    fun tappingWord_callsCallback() {
        var tappedWord = ""
        composeTestRule.setContent {
            SeedCarrierTheme {
                MnemonicConfirmScreen(
                    words = testWords,
                    confirmState = ConfirmState(),
                    onWordTapped = { tappedWord = it },
                    onReset = {},
                    onComplete = {},
                )
            }
        }

        // Tap the first word in the original list
        composeTestRule.onNodeWithText("abandon").performClick()
        assertEquals("abandon", tappedWord)
    }

    @Test
    fun showsErrorMessage() {
        composeTestRule.setContent {
            SeedCarrierTheme {
                MnemonicConfirmScreen(
                    words = testWords,
                    confirmState = ConfirmState(confirmedCount = 0, lastError = "Wrong word — expected #1"),
                    onWordTapped = {},
                    onReset = {},
                    onComplete = {},
                )
            }
        }

        composeTestRule.onNodeWithText("Wrong word — expected #1").assertIsDisplayed()
    }

    @Test
    fun resetButton_callsCallback() {
        var reset = false
        composeTestRule.setContent {
            SeedCarrierTheme {
                MnemonicConfirmScreen(
                    words = testWords,
                    confirmState = ConfirmState(confirmedCount = 5),
                    onWordTapped = {},
                    onReset = { reset = true },
                    onComplete = {},
                )
            }
        }

        composeTestRule.onNodeWithText("Reset").performClick()
        assertTrue(reset)
    }

    @Test
    fun allWordsConfirmed_showsContinueButton() {
        composeTestRule.setContent {
            SeedCarrierTheme {
                MnemonicConfirmScreen(
                    words = testWords,
                    confirmState = ConfirmState(confirmedCount = 24),
                    onWordTapped = {},
                    onReset = {},
                    onComplete = {},
                )
            }
        }

        composeTestRule.onNodeWithText("Continue").assertIsDisplayed()
    }

    @Test
    fun partialConfirmation_noContinueButton() {
        composeTestRule.setContent {
            SeedCarrierTheme {
                MnemonicConfirmScreen(
                    words = testWords,
                    confirmState = ConfirmState(confirmedCount = 12),
                    onWordTapped = {},
                    onReset = {},
                    onComplete = {},
                )
            }
        }

        composeTestRule.onNodeWithText("Select word #13:").assertIsDisplayed()
        // Continue should not exist when incomplete
        composeTestRule.onNodeWithText("Continue").assertDoesNotExist()
    }

    @Test
    fun completeConfirmation_continueCallsCallback() {
        var completed = false
        composeTestRule.setContent {
            SeedCarrierTheme {
                MnemonicConfirmScreen(
                    words = testWords,
                    confirmState = ConfirmState(confirmedCount = 24),
                    onWordTapped = {},
                    onReset = {},
                    onComplete = { completed = true },
                )
            }
        }

        composeTestRule.onNodeWithText("Continue").performClick()
        assertTrue(completed)
    }
}
