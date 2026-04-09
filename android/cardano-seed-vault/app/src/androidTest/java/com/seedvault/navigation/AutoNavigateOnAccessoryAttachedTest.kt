package com.seedvault.navigation

import androidx.compose.foundation.layout.Box
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * Verifies the cold-start auto-navigation contract: when a USB accessory
 * arrives while the user is on the Home screen, jump to Transfer.
 *
 * The helper takes a Boolean (`hasPendingAccessory`) rather than the
 * [android.hardware.usb.UsbAccessory] itself so the test can drive it with
 * a plain `Boolean` state — no reflection, no Android-version-specific
 * platform class construction. NavGraph derives the Boolean from
 * `AccessoryEvents.pendingAccessory != null` in production.
 *
 * Each test wires up a tiny two-destination NavHost (`home` and `transfer`)
 * so the LaunchedEffect runs against a real NavController. This avoids
 * needing the full NavGraph (with FragmentActivity, SecureStore, ViewModels,
 * etc.) but still exercises the real navigation logic.
 */
class AutoNavigateOnAccessoryAttachedTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private companion object {
        const val HOME = "home"
        const val TRANSFER = "transfer"
        const val HOME_TEXT = "Home destination"
        const val TRANSFER_TEXT = "Transfer destination"
    }

    @Test
    fun nullPendingAccessory_staysOnHome() {
        composeTestRule.setContent {
            val navController = rememberNavController()
            AutoNavigateOnAccessoryAttached(
                navController = navController,
                hasPendingAccessory = false,
                homeRoute = HOME,
                transferRoute = TRANSFER,
                onBeforeNavigate = {},
            )
            NavHost(navController = navController, startDestination = HOME) {
                composable(HOME) { Box { Text(HOME_TEXT) } }
                composable(TRANSFER) { Box { Text(TRANSFER_TEXT) } }
            }
        }

        composeTestRule.onNodeWithText(HOME_TEXT).assertIsDisplayed()
    }

    @Test
    fun pendingAccessoryArrivesWhileOnHome_navigatesToTransfer() {
        var hasPending by mutableStateOf(false)
        var beforeNavCalled = false

        composeTestRule.setContent {
            val navController = rememberNavController()
            // Re-derive on every recomposition so the helper observes the
            // state change. The 'hasPending' delegate above is captured by
            // reference inside the composition.
            val current = hasPending
            AutoNavigateOnAccessoryAttached(
                navController = navController,
                hasPendingAccessory = current,
                homeRoute = HOME,
                transferRoute = TRANSFER,
                onBeforeNavigate = { beforeNavCalled = true },
            )
            NavHost(navController = navController, startDestination = HOME) {
                composable(HOME) { Box { Text(HOME_TEXT) } }
                composable(TRANSFER) { Box { Text(TRANSFER_TEXT) } }
            }
        }

        // Sanity: starts on Home.
        composeTestRule.onNodeWithText(HOME_TEXT).assertIsDisplayed()

        // Flip the flag — the LaunchedEffect should fire on the next
        // recomposition and navigate to Transfer.
        composeTestRule.runOnIdle {
            hasPending = true
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText(TRANSFER_TEXT).assertIsDisplayed()
        assertTrue("onBeforeNavigate must run before nav", beforeNavCalled)
    }

    @Test
    fun pendingAccessoryPresentAtComposition_navigatesImmediately() {
        // Cold-start ordering: by the time the helper is first composed,
        // the pending accessory is already present. The LaunchedEffect's
        // initial run must navigate.
        composeTestRule.setContent {
            val navController = rememberNavController()
            AutoNavigateOnAccessoryAttached(
                navController = navController,
                hasPendingAccessory = true,
                homeRoute = HOME,
                transferRoute = TRANSFER,
                onBeforeNavigate = {},
            )
            NavHost(navController = navController, startDestination = HOME) {
                composable(HOME) { Box { Text(HOME_TEXT) } }
                composable(TRANSFER) { Box { Text(TRANSFER_TEXT) } }
            }
        }

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText(TRANSFER_TEXT).assertIsDisplayed()
    }

    @Test
    fun pendingAccessoryFromNonHomeRoute_doesNotNavigate() {
        // If the user is mid-setup (e.g. on a hypothetical "welcome" route)
        // when an accessory arrives, the helper must NOT bounce them to
        // Transfer. The auto-nav is gated on the current route being HOME.
        val nonHomeRoute = "welcome"
        composeTestRule.setContent {
            val navController = rememberNavController()
            AutoNavigateOnAccessoryAttached(
                navController = navController,
                hasPendingAccessory = true,
                homeRoute = HOME,
                transferRoute = TRANSFER,
                onBeforeNavigate = {},
            )
            NavHost(navController = navController, startDestination = nonHomeRoute) {
                composable(nonHomeRoute) { Box { Text("Welcome destination") } }
                composable(HOME) { Box { Text(HOME_TEXT) } }
                composable(TRANSFER) { Box { Text(TRANSFER_TEXT) } }
            }
        }

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Welcome destination").assertIsDisplayed()
    }
}
