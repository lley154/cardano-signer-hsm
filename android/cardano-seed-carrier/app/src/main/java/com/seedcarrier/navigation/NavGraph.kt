package com.seedcarrier.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.seedcarrier.biometric.BiometricHelper
import com.seedcarrier.crypto.KeystoreManager
import com.seedcarrier.crypto.SecureStore
import com.seedcarrier.ui.screens.HomeScreen
import com.seedcarrier.ui.screens.MnemonicConfirmScreen
import com.seedcarrier.ui.screens.MnemonicDisplayScreen
import com.seedcarrier.ui.screens.PassphraseSetupScreen
import com.seedcarrier.ui.screens.TransferScreen
import com.seedcarrier.ui.screens.WelcomeScreen
import com.seedcarrier.viewmodel.HomeViewModel
import com.seedcarrier.viewmodel.SetupViewModel
import com.seedcarrier.viewmodel.TransferViewModel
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
            val token by transferViewModel.token.collectAsState()
            val message by transferViewModel.message.collectAsState()

            TransferScreen(
                state = transferState,
                token = token,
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
                    transferViewModel.startServer(passphrase)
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
