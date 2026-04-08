package com.seedcarrier.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.seedcarrier.ui.components.SecureTextField

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PassphraseSetupScreen(
    onEncryptAndStore: () -> Unit,
    onSkip: () -> Unit,
) {
    // Passphrase is NOT stored — just shown during setup so user knows the flow.
    // They'll re-enter it each time they transfer.
    var passphrase by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    val mismatch = passphrase.isNotEmpty() && confirm.isNotEmpty() && passphrase != confirm

    Scaffold(
        topBar = { TopAppBar(title = { Text("Passphrase (Optional)") }) },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp),
        ) {
            Text(
                text = "A passphrase acts as a 25th word for your mnemonic. " +
                    "You will need to enter it each time you transfer the seed. " +
                    "If you don't want a passphrase, tap Skip.",
                style = MaterialTheme.typography.bodyLarge,
            )

            Spacer(Modifier.height(24.dp))

            SecureTextField(
                value = passphrase,
                onValueChange = { passphrase = it },
                label = "Passphrase",
                modifier = Modifier.fillMaxWidth(),
            )

            Spacer(Modifier.height(12.dp))

            SecureTextField(
                value = confirm,
                onValueChange = { confirm = it },
                label = "Confirm Passphrase",
                modifier = Modifier.fillMaxWidth(),
            )

            if (mismatch) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "Passphrases do not match",
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }

            Spacer(Modifier.height(24.dp))

            Text(
                text = "The passphrase is NOT stored on this device. You must remember it.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Spacer(Modifier.height(24.dp))

            Button(
                onClick = onEncryptAndStore,
                enabled = !mismatch,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(if (passphrase.isEmpty()) "Store Seed (No Passphrase)" else "Store Seed")
            }

            Spacer(Modifier.height(12.dp))

            OutlinedButton(
                onClick = onSkip,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Skip — No Passphrase")
            }
        }
    }
}
