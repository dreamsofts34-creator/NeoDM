package com.dreamsofts.neodm.downloads.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dreamsofts.neodm.data.DownloadEntity
import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.data.TransferKind
import com.dreamsofts.neodm.downloads.R
import com.dreamsofts.neodm.downloads.formatBytes
import com.dreamsofts.neodm.downloads.formatEta
import com.dreamsofts.neodm.downloads.formatSpeed
import com.dreamsofts.neodm.engine.DownloadEvent
import kotlinx.coroutines.flow.Flow

/**
 * Phase 3.3.1 detail screen (T026, FR-3.3-01/02/03, contracts §3.1).
 *
 * Reads live progress (the progress event — speed, `segmentRanges`)
 * and the durable row (status, file name, host, hashes) — both arrive
 * as flows from the caller (MainActivity wires `repository.observe(id)`
 * + `engine.observe(id)`), so this screen never imports the engine or
 * a Room path (architecture test, contracts §8.2; gate fix 2026-11-28:
 * the screen used to take the engine + repository directly). Every
 * status shown is the engine's status verbatim; a stuck-looking card
 * never invents a stage the engine did not report. The segment map is
 * drawn only while this screen is visible — this composable is the
 * only caller of [SegmentMap].
 *
 * Actions are callbacks, wired by the caller through `DownloadCommands`
 * (contracts §8.2) — the screen itself never imports the engine's write
 * path or the command layer, so `:feature-downloads` needs no `:automation`
 * dependency for this screen.
 */
@Composable
fun DownloadDetailScreen(
    downloadId: Long,
    rowFlow: Flow<DownloadEntity?>,
    eventFlow: Flow<DownloadEvent?>,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onRemove: () -> Unit,
    onBack: () -> Unit,
    // E2E run 3 (F09d): a FAILED row had no action at all. B21:
    // Retry resumes the same row (part / playlist segments reused);
    // defaults to no-op for previews/tests that do not wire it.
    onRetry: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val row by rowFlow.collectAsState(initial = null)
    val event by eventFlow.collectAsState(initial = null)
    val progress = (event as? DownloadEvent.Progress)
    val status = row?.status
    // Live bytes from the progress event; the durable row is the fallback
    // before the first event arrives.
    val downloadedBytes = progress?.downloadedBytes ?: row?.downloadedBytes ?: 0L
    val totalBytes = progress?.totalBytes ?: row?.totalBytes
    val bytesPerSecond = progress?.bytesPerSecond ?: 0L
    val segmentRanges = progress?.segmentRanges ?: emptyList()

    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        TextButton(onClick = onBack) {
            Text(text = stringResource(R.string.detail_back))
        }
        if (row == null) {
            Text(
                text = stringResource(R.string.detail_not_found),
                style = MaterialTheme.typography.bodyLarge,
            )
            return@Column
        }
        val fileName = row!!.fileName
        val extension = fileName.substringAfterLast('.', "").uppercase()
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            if (extension.isNotEmpty()) {
                ExtBadge(extension)
            }
            Text(
                text = fileName,
                fontSize = 25.sp,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
        }
        // Engine status, verbatim (FR-3.3-03) — never an invented stage.
        Text(
            text = status?.name ?: "",
            fontFamily = FontFamily.Monospace,
            fontSize = 12.5.sp,
            color = if (status == DownloadStatus.COMPLETED) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            modifier = Modifier.semantics { contentDescription = "Status: ${status?.name}" },
        )
        if (status == DownloadStatus.FAILED && row!!.errorReason != null) {
            Text(
                text = row!!.errorReason!!,
                fontFamily = FontFamily.Monospace,
                fontSize = 12.5.sp,
                color = MaterialTheme.colorScheme.error,
            )
        }
        // Phase 5.4 (FR-531, T127): the remux state — shown while the
        // last event is Remuxing. An event-derived line, not an
        // invented status: the row's status stays RUNNING underneath
        // (FR-3.3-03 — the status line above is verbatim).
        if (event is DownloadEvent.Remuxing) {
            Text(
                text = "Remuxing…",
                fontFamily = FontFamily.Monospace,
                fontSize = 12.5.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.semantics { contentDescription = "Status: Remuxing" },
            )
        }
        Card(
            shape = RoundedCornerShape(28.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                SegmentMap(
                    segmentRanges = segmentRanges,
                    downloadedBytes = downloadedBytes,
                    totalBytes = totalBytes,
                    // Build 14 phone verdict, improvement 2
                    // (2026-12-11): the map's no-ranges fallback is
                    // the 8-bar pattern only for a genuinely parallel
                    // download; a single-threaded download shows one
                    // straight bar.
                    isParallel = row!!.transferKind == TransferKind.RANGE,
                )
                // Mono numbers (tokens): downloaded / total + speed + ETA.
                // Unknown total: bytes only, never a fabricated percentage.
                val progressText = if (totalBytes == null) {
                    "${formatBytes(downloadedBytes)} ${stringResource(R.string.detail_downloaded)}"
                } else {
                    val percent = (downloadedBytes * 100 / totalBytes.coerceAtLeast(1)).coerceIn(0, 100)
                    "${formatBytes(downloadedBytes)} / ${formatBytes(totalBytes)} ($percent%)"
                }
                Text(
                    text = progressText,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 14.5.sp,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = formatSpeed(bytesPerSecond),
                        fontFamily = FontFamily.Monospace,
                        fontSize = 14.5.sp,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    formatEta(downloadedBytes, totalBytes, bytesPerSecond)?.let { eta ->
                        Text(
                            text = eta,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 14.5.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                // Build 14 phone verdict, Bug 1 (2026-12-11): the
                // resume-by-skip phase, same line as the list row —
                // the bar cannot move until the prefix is re-read,
                // so the detail says so instead of looking stuck.
                val skippedBytes = progress?.skippedBytes ?: 0L
                val skipTotalBytes = progress?.skipTotalBytes ?: 0L
                if (skipTotalBytes > 0) {
                    Text(
                        text = "Resuming… ${formatBytes(skippedBytes)} / ${formatBytes(skipTotalBytes)}",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 14.5.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                DetailRow(
                    label = stringResource(R.string.detail_host),
                    value = hostOf(row!!.url),
                )
                // Build 14 phone verdict, improvement 1 (2026-12-11):
                // a download whose host does not support resume says
                // so in the details, like 1DM's "Link (Resume: No)".
                // Resumable rows show nothing — no noise for the
                // normal case.
                if (!row!!.acceptRanges) {
                    DetailRow(
                        label = stringResource(R.string.detail_resume),
                        value = "No",
                    )
                }
                row!!.expectedHash?.let { hash ->
                    DetailRow(
                        label = stringResource(R.string.detail_expected_hash),
                        value = hash,
                    )
                }
                row!!.actualHash?.let { hash ->
                    DetailRow(
                        label = stringResource(R.string.detail_verified_hash),
                        value = hash,
                    )
                }
            }
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            when (status) {
                DownloadStatus.RUNNING, DownloadStatus.PROBING -> {
                    Button(onClick = onPause, shape = RoundedCornerShape(16.dp)) {
                        Text(text = stringResource(R.string.detail_pause))
                    }
                }
                DownloadStatus.PAUSED -> {
                    Button(onClick = onResume, shape = RoundedCornerShape(16.dp)) {
                        Text(text = stringResource(R.string.detail_resume))
                    }
                }
                // E2E run 3 (F09d): a FAILED row is a dead end without
                // this — B21: Retry resumes the same row from its
                // durable state, Remove clears the failed row.
                DownloadStatus.FAILED -> {
                    Button(onClick = onRetry, shape = RoundedCornerShape(16.dp)) {
                        Text(text = stringResource(R.string.detail_retry))
                    }
                }
                else -> Unit
            }
            if (status != DownloadStatus.COMPLETED &&
                status != DownloadStatus.CANCELLED
            ) {
                OutlinedButton(onClick = onRemove, shape = RoundedCornerShape(16.dp)) {
                    Text(text = stringResource(R.string.detail_remove))
                }
            }
        }
        Spacer(Modifier.height(4.dp))
    }
}

/** File-extension badge (tokens: 13dp radius, 1.5dp ink border). */
@Composable
private fun ExtBadge(extension: String) {
    androidx.compose.foundation.layout.Box(
        modifier = Modifier
            .clip(RoundedCornerShape(13.dp))
            .border(
                BorderStroke(1.5.dp, MaterialTheme.colorScheme.outline),
                RoundedCornerShape(13.dp),
            )
            .semantics { contentDescription = "File type $extension" },
    ) {
        Text(
            text = extension,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Medium,
            fontFamily = FontFamily.Monospace,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
        )
    }
}

@Composable
private fun DetailRow(label: String, value: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = label,
            fontSize = 12.5.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            fontFamily = FontFamily.Monospace,
            fontSize = 12.5.sp,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

/** Host derived from the URL; the raw URL when it has none. */
private fun hostOf(url: String): String {
    return try {
        java.net.URI(url).host ?: url
    } catch (_: Exception) {
        url
    }
}
