package com.seedcarrier.ui.screens

import android.content.ClipData
import android.view.WindowManager
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Error
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import com.seedcarrier.server.SeedServer
import com.seedcarrier.ui.components.SecureTextField
import com.seedcarrier.viewmodel.TransferState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TransferScreen(
    state: TransferState,
    token: String,
    message: String,
    onBiometricRequest: () -> Unit,
    onPassphraseSubmit: (String) -> Unit,
    onCancel: () -> Unit,
    onBack: () -> Unit,
) {
    // Block screenshots while token is visible
    val context = LocalContext.current
    DisposableEffect(Unit) {
        val window = (context as? android.app.Activity)?.window
        window?.setFlags(
            WindowManager.LayoutParams.FLAG_SECURE,
            WindowManager.LayoutParams.FLAG_SECURE,
        )
        onDispose {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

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

                TransferState.SERVING -> {
                    ServingState(token = token, message = message)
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
            Text("Start Server")
        }
    }
}

@Composable
private fun ServingState(token: String, message: String) {
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()

    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        CircularProgressIndicator()

        Spacer(Modifier.height(16.dp))

        Text(
            text = "Waiting for connection...",
            style = MaterialTheme.typography.titleLarge,
        )

        Spacer(Modifier.height(8.dp))

        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Spacer(Modifier.height(24.dp))

        Text(
            text = "Authorization Token:",
            style = MaterialTheme.typography.titleMedium,
        )

        Spacer(Modifier.height(8.dp))

        Card(
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceVariant,
            ),
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = token,
                    style = MaterialTheme.typography.labelLarge.copy(
                        fontFamily = FontFamily.Monospace,
                    ),
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(8.dp))
                IconButton(onClick = {
                    scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("token", token))) }
                }) {
                    Icon(
                        imageVector = Icons.Default.ContentCopy,
                        contentDescription = "Copy token",
                    )
                }
            }
        }

        Spacer(Modifier.height(16.dp))

        Text(
            text = "On your host machine:\n" +
                "adb forward tcp:${SeedServer.PORT} tcp:${SeedServer.PORT}\n" +
                "curl -H \"Authorization: Bearer <TOKEN>\" \\\n" +
                "  http://127.0.0.1:${SeedServer.PORT}/seed",
            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
            textAlign = TextAlign.Start,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
