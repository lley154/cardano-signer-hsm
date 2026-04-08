package com.seedcarrier.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Key
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

@Composable
fun WelcomeScreen(
    hasSeed: Boolean,
    onGenerate: () -> Unit,
    onUnlock: () -> Unit,
) {
    Scaffold { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Icon(
                imageVector = Icons.Default.Key,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.height(64.dp),
            )

            Spacer(Modifier.height(24.dp))

            Text(
                text = "Cardano Seed Carrier",
                style = MaterialTheme.typography.headlineLarge,
                textAlign = TextAlign.Center,
            )

            Spacer(Modifier.height(12.dp))

            Text(
                text = "Secure BIP39 mnemonic storage with biometric protection",
                style = MaterialTheme.typography.bodyLarge,
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Spacer(Modifier.height(48.dp))

            if (hasSeed) {
                Button(
                    onClick = onUnlock,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Unlock Existing Seed")
                }

                Spacer(Modifier.height(12.dp))

                OutlinedButton(
                    onClick = onGenerate,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Generate New Seed")
                }
            } else {
                Button(
                    onClick = onGenerate,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Generate New Seed")
                }
            }
        }
    }
}
