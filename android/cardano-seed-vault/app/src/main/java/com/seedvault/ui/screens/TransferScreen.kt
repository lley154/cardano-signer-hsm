package com.seedvault.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.seedvault.ui.components.SecureTextField
import com.seedvault.viewmodel.TransferState

// FLAG_SECURE is set once on the activity window in MainActivity, so the
// passphrase entry, the "waiting for USB" instructions, and the seed
// transfer state are automatically protected from screenshots and
// screen recorders.
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TransferScreen(
    state: TransferState,
    message: String,
    onBiometricRequest: () -> Unit,
    onPassphraseSubmit: (String) -> Unit,
    onCancel: () -> Unit,
    onBack: () -> Unit,
) {
    Scaffold(
        topBar = { TopAppBar(title = { Text("Seed Transfer") }) },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            when (state) {
                TransferState.IDLE -> {
                    Text(
                        text = "Transfer your seed to the signing container",
                        style = MaterialTheme.typography.bodyLarge,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(24.dp))
                    Button(
                        onClick = onBiometricRequest,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Authenticate & Transfer")
                    }
                }

                TransferState.AWAITING_BIOMETRIC -> {
                    CircularProgressIndicator()
                    Spacer(Modifier.height(16.dp))
                    Text("Waiting for biometric authentication...")
                }

                TransferState.AWAITING_PASSPHRASE -> {
                    PassphraseEntry(onSubmit = onPassphraseSubmit)
                }

                TransferState.AWAITING_USB -> {
                    AwaitingUsbState()
                    Spacer(Modifier.height(24.dp))
                    OutlinedButton(onClick = onCancel) {
                        Text("Cancel")
                    }
                }

                TransferState.SERVING -> {
                    ServingState(message = message)
                    Spacer(Modifier.height(24.dp))
                    OutlinedButton(onClick = onCancel) {
                        Text("Cancel")
                    }
                }

                TransferState.COMPLETE -> {
                    Icon(
                        imageVector = Icons.Default.CheckCircle,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.secondary,
                        modifier = Modifier.height(64.dp),
                    )
                    Spacer(Modifier.height(16.dp))
                    Text(
                        text = message,
                        style = MaterialTheme.typography.titleLarge,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(24.dp))
                    Button(onClick = onBack, modifier = Modifier.fillMaxWidth()) {
                        Text("Done")
                    }
                }

                TransferState.ERROR -> {
                    Icon(
                        imageVector = Icons.Default.Error,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.height(64.dp),
                    )
                    Spacer(Modifier.height(16.dp))
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.error,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(24.dp))
                    Button(onClick = onBiometricRequest, modifier = Modifier.fillMaxWidth()) {
                        Text("Retry")
                    }
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(onClick = onBack, modifier = Modifier.fillMaxWidth()) {
                        Text("Back")
                    }
                }
            }
        }
    }
}

@Composable
private fun PassphraseEntry(onSubmit: (String) -> Unit) {
    var passphrase by remember { mutableStateOf("") }

    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = "Enter your passphrase (25th word)",
            style = MaterialTheme.typography.titleLarge,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = "Leave empty if you didn't set a passphrase",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(16.dp))
        SecureTextField(
            value = passphrase,
            onValueChange = { passphrase = it },
            label = "Passphrase",
            modifier = Modifier.fillMaxWidth(),
            onDone = { onSubmit(passphrase) },
        )
        Spacer(Modifier.height(16.dp))
        Button(
            onClick = { onSubmit(passphrase) },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("Continue")
        }
    }
}

@Composable
private fun AwaitingUsbState() {
    // Reached ONLY in the manual flow: the user opened the app, tapped
    // Authenticate & Transfer, completed biometric and passphrase, all
    // *without* a host script ever having connected. The OS never sent a
    // USB_ACCESSORY_ATTACHED intent and there's no buffered accessory for
    // setPassphrase() to attach.
    //
    // In the cold-start flow (host script ran first, OS launched the app
    // with the accessory intent), TransferViewModel.setPassphrase() attaches
    // the buffered accessory immediately and we skip straight to SERVING,
    // so this screen does NOT render.
    //
    // If a user lands here in the *middle* of a cold-start attempt, that's a
    // bug — the host script is already running, so telling them to "run
    // scripts/provision_key.py" is misleading. The text below addresses the
    // legitimate case (no host script yet) and tells them what to do if
    // they thought they were in the cold-start flow.
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(
            imageVector = Icons.Default.Usb,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.height(64.dp),
        )

        Spacer(Modifier.height(16.dp))

        Text(
            text = "Waiting for host to connect",
            style = MaterialTheme.typography.titleLarge,
        )

        Spacer(Modifier.height(16.dp))

        Card(
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceVariant,
            ),
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text(
                    text = "Your seed is unlocked. The phone is ready to deliver it as soon as a host machine connects over USB.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Spacer(Modifier.height(12.dp))
                Text(
                    text = "If you have NOT yet started the host:",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "    python scripts/provision_key.py",
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontFamily = FontFamily.Monospace,
                    ),
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "Then tap Allow on the USB accessory dialog when it appears.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Spacer(Modifier.height(12.dp))
                Text(
                    text = "If the host script IS already running and you reached this screen, tap Cancel and start over — the cold-start flow should jump straight to \"Transferring seed…\" without showing this screen.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

@Composable
private fun ServingState(message: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        CircularProgressIndicator()
        Spacer(Modifier.height(16.dp))
        Text(
            text = "Transferring seed…",
            style = MaterialTheme.typography.titleLarge,
        )
        if (message.isNotBlank()) {
            Spacer(Modifier.height(8.dp))
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
