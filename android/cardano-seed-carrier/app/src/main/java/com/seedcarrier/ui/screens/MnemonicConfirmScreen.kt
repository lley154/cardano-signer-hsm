package com.seedcarrier.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.seedcarrier.ui.components.WordChip
import com.seedcarrier.ui.components.WordGrid
import com.seedcarrier.viewmodel.ConfirmState

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun MnemonicConfirmScreen(
    words: List<String>,
    confirmState: ConfirmState,
    onWordTapped: (String) -> Unit,
    onReset: () -> Unit,
    onComplete: () -> Unit,
) {
    val shuffledWords = remember(words) { words.shuffled() }
    val confirmedWords = words.take(confirmState.confirmedCount)
    val isComplete = confirmState.confirmedCount == words.size && words.isNotEmpty()

    Scaffold(
        topBar = { TopAppBar(title = { Text("Verify Recovery Phrase") }) },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp)
                .verticalScroll(rememberScrollState()),
        ) {
            Text(
                text = "Tap the words in the correct order (1-24) to verify your backup.",
                style = MaterialTheme.typography.bodyLarge,
            )

            Spacer(Modifier.height(16.dp))

            // Confirmed words display
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(120.dp),
            ) {
                Column(
                    modifier = Modifier
                        .padding(12.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    if (confirmedWords.isEmpty()) {
                        Text(
                            text = "Tap words below in order...",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            confirmedWords.forEachIndexed { index, word ->
                                WordChip(word = word, index = index, enabled = false)
                            }
                        }
                    }
                }
            }

            // Error message
            confirmState.lastError?.let { error ->
                Spacer(Modifier.height(8.dp))
                Text(
                    text = error,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }

            Spacer(Modifier.height(16.dp))

            Text(
                text = "Select word #${confirmState.confirmedCount + 1}:",
                style = MaterialTheme.typography.titleMedium,
            )

            Spacer(Modifier.height(8.dp))

            // Shuffled word grid
            WordGrid(
                words = shuffledWords,
                onWordClick = onWordTapped,
                disabledWords = confirmedWords.toSet(),
            )

            Spacer(Modifier.height(16.dp))

            OutlinedButton(
                onClick = onReset,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Reset")
            }

            if (isComplete) {
                Spacer(Modifier.height(12.dp))
                Button(
                    onClick = onComplete,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Continue")
                }
            }

            Spacer(Modifier.height(24.dp))
        }
    }
}
