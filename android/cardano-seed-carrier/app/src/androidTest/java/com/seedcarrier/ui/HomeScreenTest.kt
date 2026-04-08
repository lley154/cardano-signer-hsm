package com.seedcarrier.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.seedcarrier.ui.screens.HomeScreen
import com.seedcarrier.ui.theme.SeedCarrierTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class HomeScreenTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun displaysSecureStorageStatus() {
        composeTestRule.setContent {
            SeedCarrierTheme {
                HomeScreen(onStartTransfer = {}, onDeleteSeed = {})
            }
        }

        composeTestRule.onNodeWithText("Seed Securely Stored").assertIsDisplayed()
        composeTestRule.onNodeWithText("Start Seed Transfer").assertIsDisplayed()
        composeTestRule.onNodeWithText("Delete Seed").assertIsDisplayed()
    }

    @Test
    fun startTransfer_callsCallback() {
        var clicked = false
        composeTestRule.setContent {
            SeedCarrierTheme {
                HomeScreen(onStartTransfer = { clicked = true }, onDeleteSeed = {})
            }
        }

        composeTestRule.onNodeWithText("Start Seed Transfer").performClick()
        assertTrue(clicked)
    }

    @Test
    fun deleteSeed_showsConfirmationDialog() {
        composeTestRule.setContent {
            SeedCarrierTheme {
                HomeScreen(onStartTransfer = {}, onDeleteSeed = {})
            }
        }

        composeTestRule.onNodeWithText("Delete Seed").performClick()

        // Confirmation dialog should appear
        composeTestRule.onNodeWithText("Delete Seed?").assertIsDisplayed()
        composeTestRule.onNodeWithText("Cancel").assertIsDisplayed()
    }

    @Test
    fun deleteSeed_confirmDialog_callsCallback() {
        var deleted = false
        composeTestRule.setContent {
            SeedCarrierTheme {
                HomeScreen(onStartTransfer = {}, onDeleteSeed = { deleted = true })
            }
        }

        // Open dialog
        composeTestRule.onNodeWithText("Delete Seed").performClick()
        // Confirm deletion — click the "Delete" button inside the dialog
        composeTestRule.onNodeWithText("Delete").performClick()

        assertTrue(deleted)
    }

    @Test
    fun deleteSeed_cancelDialog_doesNotCallCallback() {
        var deleted = false
        composeTestRule.setContent {
            SeedCarrierTheme {
                HomeScreen(onStartTransfer = {}, onDeleteSeed = { deleted = true })
            }
        }

        composeTestRule.onNodeWithText("Delete Seed").performClick()
        composeTestRule.onNodeWithText("Cancel").performClick()

        assertTrue(!deleted)
    }
}
