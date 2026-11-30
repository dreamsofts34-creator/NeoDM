package com.dreamsofts.neodm.extractor

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * The quality picker (Phase 5.3, FR-503/504, T117): a stateless
 * composable showing exactly the formats the extractor returned —
 * nothing invented, nothing hidden. A stream row is one pickable
 * format (its quality label, kind, and bandwidth when known); a
 * manifest row is one pickable playlist (HLS / DASH). The pick flows
 * back to the caller, which resolves it through the ViewModel — the
 * picker never downloads, never parses, and never builds an
 * [EnqueueRequest] itself.
 *
 * Styling follows the app tokens (design-tokens.md): 22dp tab-card
 * radii, 16dp button radii, the host composition's
 * [MaterialTheme.colorScheme] (the app theme provides the NeoDM
 * palette — the picker never hard-codes a colour).
 *
 * Live manifests (FR-511): the picker does not know liveness — only
 * the resolved manifest does — so a live playlist is picked like any
 * other, and the ViewModel shows the record-until-stop confirmation
 * after resolution. The pick is the decision; it is made before the
 * download starts, never mid-download.
 */
@Composable
fun QualityPicker(
    result: ExtractResult.Success,
    onPickStream: (Stream) -> Unit,
    onPickManifest: (Manifest) -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = result.title ?: "Choose quality",
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onSurface,
        )
        if (result.streams.isEmpty() && result.manifests.isEmpty()) {
            Text(
                text = "No downloadable formats found.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        result.streams.forEach { stream ->
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onPickStream(stream) },
                shape = RoundedCornerShape(22.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                ),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = stream.qualityLabel ?: stream.kind.name,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = formatBandwidth(stream.bandwidthBps),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        result.manifests.forEach { manifest ->
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onPickManifest(manifest) },
                shape = RoundedCornerShape(22.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                ),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = when (manifest.kind) {
                            ManifestKind.HLS -> "HLS playlist"
                            ManifestKind.DASH -> "DASH playlist"
                        },
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = hostOf(manifest.url),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        Spacer(modifier = Modifier.height(4.dp))
        TextButton(
            onClick = onCancel,
            shape = RoundedCornerShape(16.dp),
        ) {
            Text("Cancel")
        }
    }
}

/** "5.0 Mbps" / "720 kbps" / "" — never a fabricated number. */
internal fun formatBandwidth(bandwidthBps: Long?): String {
    if (bandwidthBps == null) return ""
    val locale = java.util.Locale.US
    return when {
        bandwidthBps >= 1_000_000 ->
            String.format(locale, "%.1f Mbps", bandwidthBps / 1_000_000.0)
        bandwidthBps >= 1_000 ->
            String.format(locale, "%d kbps", bandwidthBps / 1_000)
        else -> "$bandwidthBps bps"
    }
}

private fun hostOf(url: String): String = try {
    java.net.URI(url).host ?: url
} catch (_: Exception) {
    url
}
