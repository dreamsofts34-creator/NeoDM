package com.dreamsofts.neodm.browser

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// Design tokens (design-tokens.md — the single source of truth).
// The :feature-browser module cannot depend on :app's theme, so the
// token values are restated here and nowhere else in this module.
private val TokenBg = Color(0xFFF5F1EA)
private val TokenCard = Color(0xFFFFFDF8)
private val TokenInk = Color(0xFF15110F)
private val TokenMute = Color(0xFF7C7468)
private val TokenLine = Color(0xFFE4DDD0)
private val TokenPri = Color(0xFFF2501B)
private val TokenPriTint = Color(0xFFFCE4DA)
private val TokenOk = Color(0xFF1E8E5A)

/**
 * "Media on this page" panel (Phase 4.3, T040; FR-416/FR-418/FR-419).
 *
 * A bottom sheet listing what the sniffer observed on the current tab:
 * type + size where known, source stated per entry. A playlist entry
 * routes to the extractor ([onPlaylistSelected]); a direct file routes
 * to the normal add-flow ([onDownload]). The panel never claims
 * blob/MSE content: on a blob/MSE-only page it states "nothing
 * observable" with the reason and suggests the extractor route (FR-419).
 *
 * The limits are stated in the sheet itself (FR-417): only direct media
 * links are listed — in-page players (blob/MSE), POST downloads and
 * redirect targets are not observable here.
 *
 * Routing uses callbacks only (D-4B-11): the host (browser UI / Phase 3
 * add-flow) decides what a tap does. This panel never enqueues a
 * download itself and never navigates.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MediaPanel(
    observations: List<MediaObservation>,
    pageHasOnlyBlobOrMse: Boolean,
    onPlaylistSelected: (String) -> Unit,
    onDownload: (String) -> Unit,
    onOpenExtractor: (() -> Unit)?,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    /**
     * Spec 025 Batch F (§5): opens the Grabber (the full list with
     * multi-select / sort / search / filters / export). Null = no
     * Grabber entry (the old sheet, e.g. a test host).
     */
    onOpenGrabber: (() -> Unit)? = null,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        modifier = modifier,
        containerColor = TokenCard,
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
            Text(
                text = "Media on this page",
                color = TokenInk,
                fontSize = 20.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                // Spec 025 Batch F (§5): the sheet is fed by all three
                // sniffer inputs now — direct files, playlists
                // (HLS/DASH), and media the page's scripts or service
                // worker loaded (XHR/fetch/SW). Blob/MSE players and
                // POST downloads are still not observable here.
                text = "Direct media, playlists (HLS/DASH), and media loaded by the page's scripts or service worker are listed. In-page players (blob/MSE) and POST downloads are not observable here.",
                color = TokenMute,
                fontSize = 13.sp,
            )
            if (onOpenGrabber != null) {
                Spacer(modifier = Modifier.height(12.dp))
                OutlinedButton(onClick = onOpenGrabber) {
                    Text(text = "Open Grabber", color = TokenPri)
                }
            }
            Spacer(modifier = Modifier.height(12.dp))
            if (observations.isEmpty()) {
                if (pageHasOnlyBlobOrMse) {
                    Text(
                        text = "Nothing observable on this page",
                        color = TokenInk,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "This page streams with an in-page player (blob/MSE), " +
                            "so no direct media link can be seen here. " +
                            "Try the extractor from the page menu instead.",
                        color = TokenMute,
                        fontSize = 14.sp,
                    )
                    if (onOpenExtractor != null) {
                        Spacer(modifier = Modifier.height(12.dp))
                        Button(
                            onClick = onOpenExtractor,
                            colors = ButtonDefaults.buttonColors(containerColor = TokenPri),
                        ) {
                            Text(text = "Open extractor", color = TokenBg)
                        }
                    }
                } else {
                    Text(
                        text = "No media found on this page.",
                        color = TokenMute,
                        fontSize = 14.sp,
                    )
                }
            } else {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(0.dp)) {
                    items(observations, key = { it.url }) { observation ->
                        MediaPanelEntry(
                            observation = observation,
                            onPlaylistSelected = onPlaylistSelected,
                            onDownload = onDownload,
                        )
                        androidx.compose.material3.HorizontalDivider(color = TokenLine)
                    }
                }
            }
            Spacer(modifier = Modifier.height(24.dp))
        }
    }
}

@Composable
private fun MediaPanelEntry(
    observation: MediaObservation,
    onPlaylistSelected: (String) -> Unit,
    onDownload: (String) -> Unit,
) {
    // Flat list row (Hallmark Floor 11: no card inside the sheet card).
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MediaKindBadge(kind = observation.kind)
            Text(
                text = when (observation.source) {
                    MediaSource.PLAYLIST -> "Playlist — opens in extractor"
                    MediaSource.DIRECT -> "Direct file"
                },
                color = TokenMute,
                fontSize = 12.sp,
            )
        }
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = observation.url.substringAfterLast('/').ifEmpty { observation.url },
            color = TokenInk,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        observation.mimeType?.let {
            Text(text = it, color = TokenMute, fontSize = 12.sp)
        }
        Text(
            text = observation.sizeBytes?.let { formatBytes(it) } ?: "Size unknown",
            color = TokenMute,
            fontSize = 12.sp,
        )
        Spacer(modifier = Modifier.height(8.dp))
        if (observation.kind == MediaKind.PLAYLIST) {
            OutlinedButton(onClick = { onPlaylistSelected(observation.url) }) {
                Text(text = "Open in extractor", color = TokenPri)
            }
        } else {
            Button(
                onClick = { onDownload(observation.url) },
                colors = ButtonDefaults.buttonColors(containerColor = TokenPri),
            ) {
                Text(text = "Download", color = TokenBg)
            }
        }
    }
}

@Composable
private fun MediaKindBadge(kind: MediaKind) {
    val label = when (kind) {
        MediaKind.VIDEO -> "Video"
        MediaKind.AUDIO -> "Audio"
        MediaKind.PLAYLIST -> "Playlist"
        // Spec 025 Batch F (§5): the sniffer's FILE kind (a direct
        // file that is not video/audio/playlist).
        MediaKind.FILE -> "File"
    }
    Surface(color = TokenPriTint, shape = androidx.compose.foundation.shape.RoundedCornerShape(13.dp)) {
        Text(
            text = label,
            color = TokenPri,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
        )
    }
}

/** Human-readable byte count ("12.4 MB"); never fakes a size. */
private fun formatBytes(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val units = arrayOf("B", "KiB", "MiB", "GiB", "TiB")
    var value = bytes.toDouble()
    var unit = 0
    while (value >= 1024.0 && unit < units.lastIndex) {
        value /= 1024.0
        unit++
    }
    return "%.1f %s".format(value, units[unit])
}
