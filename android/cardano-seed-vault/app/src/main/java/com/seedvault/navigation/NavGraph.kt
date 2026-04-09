package com.seedvault.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.seedvault.biometric.BiometricHelper
import com.seedvault.crypto.KeystoreManager
import com.seedvault.crypto.SecureStore
import com.seedvault.crypto.accessory.AccessoryEvents
import com.seedvault.ui.screens.HomeScreen
import com.seedvault.ui.screens.MnemonicConfirmScreen
import com.seedvault.ui.screens.MnemonicDisplayScreen
import com.seedvault.ui.screens.PassphraseSetupScreen
import com.seedvault.ui.screens.TransferScreen
import com.seedvault.ui.screens.WelcomeScreen
import com.seedvault.viewmodel.HomeViewModel
import com.seedvault.viewmodel.SetupViewModel
import com.seedvault.viewmodel.TransferViewModel
import kotlinx.coroutines.launch

object Routes {
    const val WELCOME = "welcome"
    const val MNEMONIC_DISPLAY = "mnemonic_display"
    const val MNEMONIC_CONFIRM = "mnemonic_confirm"
    const val PASSPHRASE_SETUP = "passphrase_setup"
    const val HOME = "home"
    const val TRANSFER = "transfer"
}

@Composable
fun NavGraph() {
    val navController = rememberNavController()
    val context = LocalContext.current
    val activity = context as FragmentActivity
    val secureStore = SecureStore(context)
    val scope = rememberCoroutineScope()

    // Shared ViewModel for the setup flow (survives across setup screens)
    val setupViewModel: SetupViewModel = viewModel()
    val homeViewModel: HomeViewModel = viewModel()
    val transferViewModel: TransferViewModel = viewModel()

    val startRoute = if (secureStore.hasMnemonic()) Routes.HOME else Routes.WELCOME

    // Cold-start: when MainActivity received a USB_ACCESSORY_ATTACHED intent
    // (host script already running), AccessoryEvents.pendingAccessory will be
    // non-null. If we land on Home with a buffered accessory, jump straight
    // to Transfer so the user doesn't have to tap through manually.
    val pendingAccessory by AccessoryEvents.pendingAccessory.collectAsState()
    AutoNavigateOnAccessoryAttached(
        navController = navController,
        hasPendingAccessory = pendingAccessory != null,
        homeRoute = Routes.HOME,
        transferRoute = Routes.TRANSFER,
        onBeforeNavigate = { transferViewModel.cancel() }, // mirror HomeScreen.onStartTransfer
    )

    NavHost(navController = navController, startDestination = startRoute) {

        composable(Routes.WELCOME) {
            WelcomeScreen(
                hasSeed = secureStore.hasMnemonic(),
                onGenerate = {
                    setupViewModel.generateMnemonic()
                    navController.navigate(Routes.MNEMONIC_DISPLAY)
                },
                onUnlock = {
                    navController.navigate(Routes.HOME) {
                        popUpTo(Routes.WELCOME) { inclusive = true }
                    }
                },
            )
        }

        composable(Routes.MNEMONIC_DISPLAY) {
            MnemonicDisplayScreen(
                words = setupViewModel.words,
                onConfirmed = {
                    setupViewModel.resetConfirmation()
                    navController.navigate(Routes.MNEMONIC_CONFIRM)
                },
            )
        }

        composable(Routes.MNEMONIC_CONFIRM) {
            val confirmState by setupViewModel.confirmState.collectAsState()
            MnemonicConfirmScreen(
                words = setupViewModel.words,
                confirmState = confirmState,
                onWordTapped = { setupViewModel.confirmWord(it) },
                onReset = { setupViewModel.resetConfirmation() },
                onComplete = {
                    navController.navigate(Routes.PASSPHRASE_SETUP)
                },
            )
        }

        composable(Routes.PASSPHRASE_SETUP) {
            PassphraseSetupScreen(
                onEncryptAndStore = {
                    scope.launch {
                        try {
                            val cipher = KeystoreManager.getEncryptCipher()
                            val authedCipher = BiometricHelper.authenticate(
                                activity = activity,
                                cipher = cipher,
                                title = "Protect Your Seed",
                                subtitle = "Authenticate to encrypt and store your mnemonic",
                            )
                            setupViewModel.encryptAndStore(authedCipher)
                            homeViewModel.refresh()
                            navController.navigate(Routes.HOME) {
                                popUpTo(Routes.WELCOME) { inclusive = true }
                            }
                        } catch (_: Exception) {
                            // Biometric cancelled or failed — user stays on screen
                        }
                    }
                },
                onSkip = {
                    scope.launch {
                        try {
                            val cipher = KeystoreManager.getEncryptCipher()
                            val authedCipher = BiometricHelper.authenticate(
                                activity = activity,
                                cipher = cipher,
                                title = "Protect Your Seed",
                                subtitle = "Authenticate to encrypt and store your mnemonic",
                            )
                            setupViewModel.encryptAndStore(authedCipher)
                            homeViewModel.refresh()
                            navController.navigate(Routes.HOME) {
                                popUpTo(Routes.WELCOME) { inclusive = true }
                            }
                        } catch (_: Exception) {
                            // Biometric cancelled or failed
                        }
                    }
                },
            )
        }

        composable(Routes.HOME) {
            HomeScreen(
                onStartTransfer = {
                    transferViewModel.cancel() // Reset state
                    navController.navigate(Routes.TRANSFER)
                },
                onDeleteSeed = {
                    homeViewModel.deleteSeed()
                    navController.navigate(Routes.WELCOME) {
                        popUpTo(Routes.HOME) { inclusive = true }
                    }
                },
            )
        }

        composable(Routes.TRANSFER) {
            val transferState by transferViewModel.state.collectAsState()
            val message by transferViewModel.message.collectAsState()

            TransferScreen(
                state = transferState,
                message = message,
                onBiometricRequest = {
                    val cipher = transferViewModel.prepareDecryptCipher() ?: return@TransferScreen
                    scope.launch {
                        try {
                            val authedCipher = BiometricHelper.authenticate(
                                activity = activity,
                                cipher = cipher,
                            )
                            transferViewModel.onBiometricSuccess(authedCipher)
                        } catch (_: Exception) {
                            transferViewModel.cancel()
                        }
                    }
                },
                onPassphraseSubmit = { passphrase ->
                    transferViewModel.setPassphrase(passphrase)
                },
                onCancel = { transferViewModel.cancel() },
                onBack = {
                    transferViewModel.cancel()
                    navController.popBackStack()
                },
            )
        }
    }
}

/**
 * One-shot navigation effect: when [hasPendingAccessory] flips to true AND
 * the current destination is [homeRoute], navigate to [transferRoute] (after
 * running [onBeforeNavigate]). Doesn't fire from any other route — that's
 * intentional, so it never clobbers the setup flow.
 *
 * Takes a Boolean rather than the [android.hardware.usb.UsbAccessory] itself
 * so that instrumentation tests don't have to construct one (the constructor
 * is hidden by the API allowlist on Android 14+). NavGraph derives the
 * Boolean from `AccessoryEvents.pendingAccessory != null`.
 *
 * Hoisted out of [NavGraph] so it can be exercised in isolation by an
 * instrumentation test with a real [NavHostController] but without needing
 * the full activity / SecureStore / ViewModel wiring.
 */
@Composable
internal fun AutoNavigateOnAccessoryAttached(
    navController: NavHostController,
    hasPendingAccessory: Boolean,
    homeRoute: String,
    transferRoute: String,
    onBeforeNavigate: () -> Unit,
) {
    val currentEntry by navController.currentBackStackEntryAsState()
    LaunchedEffect(hasPendingAccessory, currentEntry?.destination?.route) {
        if (hasPendingAccessory &&
            currentEntry?.destination?.route == homeRoute
        ) {
            onBeforeNavigate()
            navController.navigate(transferRoute)
        }
    }
}
