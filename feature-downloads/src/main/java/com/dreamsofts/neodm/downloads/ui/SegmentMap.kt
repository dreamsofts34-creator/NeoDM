package com.dreamsofts.neodm.downloads.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dreamsofts.neodm.downloads.formatBytes

/**
 * Phase 3.3.1 segment map (T027, FR-3.3-02).
 *
 * One bar per live segment, drawn from `DownloadEvent.Progress.segmentRanges`
 * — the bar row and the per-segment byte ranges come from the engine, never
 * from the list rows: this composable is only ever called by the detail
 * screen, while it is visible.
 *
 * Fill rule (same as the debug screen's 8-segment bar, extended per
 * segment): a bar is filled by the share of its own range covered by the
 * overall downloaded bytes, assuming segments fill in order. The engine's
 * `Progress` carries ranges but not per-segment byte counts, so exact
 * per-segment fill would need a segments poll the repository does not
 * expose as a Flow — the fill is the overall progress visualised across
 * the segment layout, exactly like the debug bar, never an invented
 * per-segment number. The ranges themselves are exact.
 *
 * No ranges yet (single-stream, or no progress emitted): the 8-bar overall
 * pattern from the debug screen, with no fabricated percentage when the
 * total is unknown (no segment is filled then — bytes only). Build 14
 * phone verdict, improvement 2 (2026-12-11): that 8-bar pattern is
 * only for a genuinely parallel download (`isParallel`); a
 * single-threaded download shows one straight bar with the real
 * aggregate progress instead — 8 boxes would fake 8 connections.
 */
@Composable
fun SegmentMap(
    segmentRanges: List<Pair<Long, Long>>,
    downloadedBytes: Long,
    totalBytes: Long?,
    modifier: Modifier = Modifier,
    isParallel: Boolean = false,
) {
    val filledDescription = if (totalBytes == null) {
        "Segment map, ${formatBytes(downloadedBytes)} downloaded, total size unknown"
    } else {
        "Segment map, ${formatBytes(downloadedBytes)} of ${formatBytes(totalBytes)} downloaded"
    }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .semantics { contentDescription = filledDescription },
    ) {
        if (segmentRanges.isEmpty() && !isParallel) {
            // Single-threaded, no live ranges: one straight bar,
            // real aggregate progress — 8 boxes would fake 8
            // connections that never existed. An unknown total
            // leaves the bar empty, never a fabricated fill.
            val fraction = if (totalBytes == null || totalBytes <= 0) {
                0f
            } else {
                (downloadedBytes.toDouble() / totalBytes).toFloat().coerceIn(0f, 1f)
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(8.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .testTag("segment-map-bar"),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(fraction)
                        .height(8.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(MaterialTheme.colorScheme.primary)
                        .testTag("segment-map-fill"),
                )
            }
        } else if (segmentRanges.isEmpty()) {
            // Parallel, no live ranges yet: the debug screen's 8-bar pattern.
            val filled = if (totalBytes == null || totalBytes <= 0) {
                0
            } else {
                ((downloadedBytes.toDouble() / totalBytes) * 8).toInt().coerceIn(0, 8)
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                repeat(8) { index ->
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(8.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .background(
                                if (index < filled) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.surfaceVariant,
                            )
                            .testTag("segment-map-segment-$index"),
                    )
                }
            }
        } else {
            Row(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                for ((start, endExclusive) in segmentRanges) {
                    val size = (endExclusive - start).coerceAtLeast(1)
                    val fraction = ((downloadedBytes - start).toDouble() / size)
                        .coerceIn(0.0, 1.0)
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(8.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(fraction.toFloat())
                                .height(8.dp)
                                .clip(RoundedCornerShape(4.dp))
                                .background(MaterialTheme.colorScheme.primary),
                        )
                    }
                }
            }
            // Per-segment ranges, mono — a 2-column grid (eight labels in
            // one row would clip; a 128-connection download has 128 ranges
            // and shows bars only, no labels).
            if (segmentRanges.size <= 8) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp),
                ) {
                    for (pair in segmentRanges.chunked(2)) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            for ((start, endExclusive) in pair) {
                                Text(
                                    text = "${formatBytes(start)}–${formatBytes(endExclusive)}",
                                    fontSize = 11.5.sp,
                                    fontFamily = FontFamily.Monospace,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                            if (pair.size == 1) {
                                androidx.compose.foundation.layout.Spacer(Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
        }
    }
}
