package com.seedcarrier.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun WordGrid(
    words: List<String>,
    onWordClick: (String) -> Unit,
    disabledWords: Set<String> = emptySet(),
    modifier: Modifier = Modifier,
) {
    FlowRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        words.forEach { word ->
            WordChip(
                word = word,
                enabled = word !in disabledWords,
                onClick = { onWordClick(word) },
            )
        }
    }
}
