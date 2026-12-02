package com.dreamsofts.neodm.downloads.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp

/**
 * Phase 3.2 (T021, design-tokens.md): the dark hero panel above the
 * Downloads list — `DOWNLOAD SPEED` header and the big mono
 * aggregate speed.
 *
 * The speed is the aggregate of the engine-reported per-download
 * rates across RUNNING rows (the same source as Q4) — never an
 * invented number. The per-network split is NOT shown: the engine
 * exposes no per-network bytes, so the panel shows the aggregate
 * speed only, never a fabricated split.
 */
@Composable
fun DownloadsHeroPanel(
    aggregateBytesPerSecond: Long,
    runningCount: Int,
    modifier: Modifier = Modifier,
) {
    // design-tokens.md: the dark hero panel is #2A241E in both themes,
    // with warm-cream ink on top — a dark island on the cream list.
    val panelColor = Color(0xFF2A241E)
    val panelInk = Color(0xFFF5F1EA)
    val panelMute = Color(0xFFA0978A)
    Card(
        colors = CardDefaults.cardColors(containerColor = panelColor),
        shape = MaterialTheme.shapes.extraLarge,
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = "DOWNLOAD SPEED",
                    style = MaterialTheme.typography.labelMedium,
                    color = panelMute,
                )
                Text(
                    text = "${formatFileSize(aggregateBytesPerSecond)}/s",
                    style = MaterialTheme.typography.displaySmall,
                    fontFamily = FontFamily.Monospace,
                    color = panelInk,
                )
                Text(
                    text = if (runningCount == 0) "Idle"
                    else if (runningCount == 1) "1 download running"
                    else "$runningCount downloads running",
                    style = MaterialTheme.typography.bodyMedium,
                    color = panelMute,
                )
            }
        }
    }
}
