package com.seedvault.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.seedvault.ui.screens.WelcomeScreen
import com.seedvault.ui.theme.SeedVaultTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class WelcomeScreenTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun welcomeScreen_noSeed_showsGenerateButton() {
        composeTestRule.setContent {
            SeedVaultTheme {
                WelcomeScreen(
                    hasSeed = false,
                    onGenerate = {},
                    onUnlock = {},
                )
            }
        }

        composeTestRule.onNodeWithText("Cardano Seed Vault").assertIsDisplayed()
        composeTestRule.onNodeWithText("Generate New Seed").assertIsDisplayed()
        composeTestRule.onNodeWithText("Generate New Seed").assertIsEnabled()
    }

    @Test
    fun welcomeScreen_hasSeed_showsBothButtons() {
        composeTestRule.setContent {
            SeedVaultTheme {
                WelcomeScreen(
                    hasSeed = true,
                    onGenerate = {},
                    onUnlock = {},
                )
            }
        }

        composeTestRule.onNodeWithText("Unlock Existing Seed").assertIsDisplayed()
        composeTestRule.onNodeWithText("Generate New Seed").assertIsDisplayed()
    }

    @Test
    fun welcomeScreen_generateClick_callsCallback() {
        var clicked = false
        composeTestRule.setContent {
            SeedVaultTheme {
                WelcomeScreen(
                    hasSeed = false,
                    onGenerate = { clicked = true },
                    onUnlock = {},
                )
            }
        }

        composeTestRule.onNodeWithText("Generate New Seed").performClick()
        assertTrue(clicked)
    }

    @Test
    fun welcomeScreen_unlockClick_callsCallback() {
        var clicked = false
        composeTestRule.setContent {
            SeedVaultTheme {
                WelcomeScreen(
                    hasSeed = true,
                    onGenerate = {},
                    onUnlock = { clicked = true },
                )
            }
        }

        composeTestRule.onNodeWithText("Unlock Existing Seed").performClick()
        assertTrue(clicked)
    }
}
