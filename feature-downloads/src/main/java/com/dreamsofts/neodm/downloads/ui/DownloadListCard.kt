package com.dreamsofts.neodm.downloads.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.data.TransferKind
import com.dreamsofts.neodm.downloads.DownloadCardAction
import com.dreamsofts.neodm.downloads.DownloadCardState
import com.dreamsofts.neodm.downloads.DownloadFileKind
import com.dreamsofts.neodm.downloads.downloadCardAction
import com.dreamsofts.neodm.downloads.downloadCardDoneDateText
import com.dreamsofts.neodm.downloads.downloadCardEtaText
import com.dreamsofts.neodm.downloads.downloadCardFraction
import com.dreamsofts.neodm.downloads.downloadCardPartBins
import com.dreamsofts.neodm.downloads.downloadCardPartFractions
import com.dreamsofts.neodm.downloads.downloadCardPercent
import com.dreamsofts.neodm.downloads.downloadCardState
import com.dreamsofts.neodm.downloads.downloadCardStateWord
import com.dreamsofts.neodm.downloads.downloadCardTickFractions
import com.dreamsofts.neodm.downloads.downloadFileKind
import com.dreamsofts.neodm.runtime.LinkHealthVerdict
import kotlin.math.roundToInt

/**
 * B24: the feature-list Downloads card — the same approved design
 * as the live app shell (preview round 3): compact card, state
 * spine + wash, real type tile, parts / segment ticks / plain bar,
 * one meta line, and a fixed 54 dp action rail whose 44 dp button
 * never moves between states. The row menu keeps its own fixed
 * slot under the rail label; long-press opens it too.
 */
@Composable
internal fun DownloadListCard(
    row: DownloadsListViewModel.RowUi,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
    onPrimary: (DownloadCardAction) -> Unit,
    onRefresh: () -> Unit,
    onRedownload: () -> Unit,
    onSchedule: () -> Unit,
    onDecrypt: () -> Unit,
    onMerge: (Boolean) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val dark = scheme.background.luminance() < 0.5f
    val state = downloadCardState(row.status, isFailed = row.status == DownloadStatus.FAILED || row.status == DownloadStatus.ERROR)
    val action = downloadCardAction(state)
    val palette = listCardPalette(state, dark, scheme.surface, scheme.onSurface, scheme.onSurfaceVariant, scheme.outlineVariant)
    val shape = RoundedCornerShape(18.dp)
    var menuExpanded by remember { mutableStateOf(false) }

    val spine by animateColorAsState(palette.spine, tween(300), label = "card-spine")
    val wash by animateColorAsState(palette.wash, tween(300), label = "card-wash")
    val base by animateColorAsState(palette.base, tween(300), label = "card-base")
    val border by animateColorAsState(palette.border, tween(300), label = "card-border")

    Box(
        modifier = modifier
            .fillMaxWidth()
            .shadow(2.dp, shape, clip = false)
            .clip(shape)
            .background(base)
            .border(1.dp, border, shape)
            .testTag("download-card-${row.id}"),
    ) {
        Box(
            Modifier
                .matchParentSize()
                .background(
                    Brush.horizontalGradient(
                        colorStops = arrayOf(
                            0f to wash,
                            0.46f to Color.Transparent,
                            1f to Color.Transparent,
                        ),
                    ),
                ),
        )
        Box(
            Modifier
                .align(Alignment.CenterStart)
                .padding(start = 6.dp)
                .width(3.dp)
                .fillMaxHeight(0.78f)
                .clip(RoundedCornerShape(3.dp))
                .background(spine)
                .testTag("download-card-spine"),
        )
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
            Column(
                Modifier
                    .weight(1f)
                    .combinedClickable(onClick = onClick, onLongClick = { menuExpanded = true })
                    .padding(start = 15.dp, end = 10.dp, top = 10.dp, bottom = 10.dp)
                    .alpha(if (state == DownloadCardState.Queued) 0.82f else 1f),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(9.dp),
                ) {
                    ListTypeTile(row.extension)
                    Column(Modifier.weight(1f)) {
                        Text(
                            row.fileName,
                            fontSize = 14.sp,
                            lineHeight = 17.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = scheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            subLineOf(row),
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.5.sp,
                            lineHeight = 13.sp,
                            color = scheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = 1.dp),
                        )
                    }
                    ListPercentBlock(row, state, palette)
                }
                ListCardProgress(row, state, palette, Modifier.padding(top = 8.dp))
                ListMetaLine(row, state, palette, Modifier.padding(top = 7.dp))
                SecondaryIndicators(row, onRefresh, onRedownload)
                if (row.status == DownloadStatus.RUNNING && row.skipTotalBytes > 0) {
                    Text(
                        "Resuming… ${formatFileSize(row.skippedBytes)} / ${formatFileSize(row.skipTotalBytes)}",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        color = scheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }
            ListActionRail(
                action = action,
                state = state,
                palette = palette,
                menuExpanded = menuExpanded,
                onMenuExpandedChange = { menuExpanded = it },
                onPrimary = { onPrimary(action) },
                onSchedule = onSchedule,
                onDecrypt = onDecrypt,
                onMerge = onMerge,
                showFileOps = row.status == DownloadStatus.COMPLETED,
            )
        }
    }
}

private fun subLineOf(row: DownloadsListViewModel.RowUi): String =
    row.host.ifBlank {
        when (row.transferKind) {
            TransferKind.PLAYLIST -> "HLS stream"
            TransferKind.RANGE -> "Multithreaded"
            TransferKind.TORRENT -> "Torrent"
            TransferKind.STREAM -> "Single stream"
        }
    }

private fun percentOf(row: DownloadsListViewModel.RowUi, state: DownloadCardState): Int? {
    downloadCardPercent(row.downloadedBytes, row.totalBytes, state)?.let { return it }
    if (state == DownloadCardState.Queued) return null
    if (row.playlistSegmentsTotal > 0) {
        return (row.playlistSegmentsDone.toFloat() / row.playlistSegmentsTotal.toFloat() * 100f)
            .roundToInt()
            .coerceIn(0, 100)
    }
    return null
}

private fun stateWordOf(row: DownloadsListViewModel.RowUi, state: DownloadCardState): String =
    when (row.status) {
        DownloadStatus.PROBING -> "CHECKING"
        DownloadStatus.REFRESHING_LINK -> "REFRESHING"
        DownloadStatus.RETRY_WAIT -> "RETRYING"
        DownloadStatus.VERIFYING -> "VERIFYING"
        DownloadStatus.PUBLISHING -> "FINISHING"
        else -> downloadCardStateWord(state)
    }

@Composable
private fun ListPercentBlock(
    row: DownloadsListViewModel.RowUi,
    state: DownloadCardState,
    palette: ListCardPalette,
) {
    val scheme = MaterialTheme.colorScheme
    val percent = percentOf(row, state)
    Column(
        horizontalAlignment = Alignment.End,
        modifier = Modifier.widthIn(min = 46.dp).testTag("download-percent"),
    ) {
        if (percent == null) {
            Text(
                "—",
                fontFamily = FontFamily.Monospace,
                fontSize = 18.sp,
                lineHeight = 18.sp,
                fontWeight = FontWeight.Bold,
                color = scheme.onSurface,
                maxLines = 1,
                softWrap = false,
            )
        } else {
            Text(
                buildAnnotatedString {
                    append(percent.toString())
                    withStyle(SpanStyle(fontSize = 11.sp, color = scheme.onSurfaceVariant)) {
                        append("%")
                    }
                },
                fontFamily = FontFamily.Monospace,
                fontSize = 18.sp,
                lineHeight = 18.sp,
                fontWeight = FontWeight.Bold,
                color = scheme.onSurface,
                maxLines = 1,
                softWrap = false,
            )
        }
        Text(
            stateWordOf(row, state),
            fontSize = 9.5.sp,
            lineHeight = 11.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 0.8.sp,
            color = palette.stateText,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.padding(top = 3.dp),
        )
    }
}

@Composable
private fun ListTypeTile(extension: String) {
    val kind = downloadFileKind(extension)
    val (top, bottom) = listTileColors(kind)
    Box(
        Modifier
            .size(38.dp)
            .clip(RoundedCornerShape(11.dp))
            .background(Brush.linearGradient(listOf(top, bottom)))
            .border(1.dp, Color.White.copy(alpha = 0.18f), RoundedCornerShape(11.dp))
            .testTag("download-type-tile"),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                extension.uppercase().take(4).ifBlank { "—" },
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                lineHeight = 11.sp,
                fontWeight = FontWeight.Bold,
                color = Color(0xFFFFF9F2),
                maxLines = 1,
                softWrap = false,
            )
            Text(
                kind.label,
                fontSize = 7.sp,
                lineHeight = 8.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.7.sp,
                color = Color(0xFFFFF9F2).copy(alpha = 0.82f),
                maxLines = 1,
                softWrap = false,
                modifier = Modifier.padding(top = 1.dp),
            )
        }
    }
}

private fun listTileColors(kind: DownloadFileKind): Pair<Color, Color> = when (kind) {
    DownloadFileKind.Video -> Color(0xFFF2501B) to Color(0xFFB92F08)
    DownloadFileKind.Archive -> Color(0xFFC98A12) to Color(0xFF8F5E05)
    DownloadFileKind.Audio -> Color(0xFF7C4DBE) to Color(0xFF4E2A86)
    DownloadFileKind.Doc -> Color(0xFF2563EB) to Color(0xFF173E96)
    DownloadFileKind.App -> Color(0xFF1E8E5A) to Color(0xFF0F5C39)
    DownloadFileKind.Image -> Color(0xFF0E7490) to Color(0xFF155E75)
    DownloadFileKind.File -> Color(0xFF8A7F70) to Color(0xFF5D5346)
}

@Composable
private fun ListActionRail(
    action: DownloadCardAction,
    state: DownloadCardState,
    palette: ListCardPalette,
    menuExpanded: Boolean,
    onMenuExpandedChange: (Boolean) -> Unit,
    onPrimary: () -> Unit,
    onSchedule: () -> Unit,
    onDecrypt: () -> Unit,
    onMerge: (Boolean) -> Unit,
    showFileOps: Boolean,
) {
    val scheme = MaterialTheme.colorScheme
    Row(Modifier.width(54.dp).fillMaxHeight().testTag("download-action-rail")) {
        Box(Modifier.width(1.dp).fillMaxHeight().background(scheme.outlineVariant))
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            modifier = Modifier.weight(1f).fillMaxHeight().padding(horizontal = 5.dp, vertical = 6.dp),
        ) {
            val interaction = remember { MutableInteractionSource() }
            val pressed by interaction.collectIsPressedAsState()
            val scale by animateFloatAsState(
                if (pressed) 0.92f else 1f,
                tween(120, easing = FastOutSlowInEasing),
                label = "action-press",
            )
            val label = when (action) {
                DownloadCardAction.Pause -> "Pause"
                DownloadCardAction.Resume -> "Resume"
                DownloadCardAction.Retry -> "Retry"
                DownloadCardAction.Start -> "Start"
                DownloadCardAction.Open -> "Open"
            }
            Box(
                Modifier
                    .size(44.dp)
                    .graphicsLayer { scaleX = scale; scaleY = scale }
                    .shadow(
                        if (state == DownloadCardState.Queued || state == DownloadCardState.Done) 0.dp else 3.dp,
                        CircleShape,
                        clip = false,
                    )
                    .clip(CircleShape)
                    .background(palette.buttonBrush)
                    .border(
                        1.dp,
                        if (state == DownloadCardState.Queued) {
                            scheme.onSurfaceVariant.copy(alpha = 0.55f)
                        } else {
                            Color.Transparent
                        },
                        CircleShape,
                    )
                    .clickable(
                        interactionSource = interaction,
                        indication = null,
                        role = Role.Button,
                        onClick = onPrimary,
                    )
                    .semantics { contentDescription = label }
                    .testTag("download-action"),
                contentAlignment = Alignment.Center,
            ) {
                ActionGlyph(action, palette.buttonContent)
            }
            Text(
                label.uppercase(),
                fontSize = 8.5.sp,
                lineHeight = 10.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.7.sp,
                color = palette.stateText,
                textAlign = TextAlign.Center,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 4.dp).fillMaxWidth(),
            )
            // The row menu keeps a fixed secondary slot so the
            // primary button never shifts to make room for it.
            Box(Modifier.padding(top = 2.dp)) {
                Box(
                    Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .clickable(role = Role.Button) { onMenuExpandedChange(true) }
                        .semantics { contentDescription = "Row actions" },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Filled.MoreVert,
                        contentDescription = null,
                        tint = scheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { onMenuExpandedChange(false) },
                ) {
                    DropdownMenuItem(
                        text = { Text("Schedule…") },
                        onClick = {
                            onMenuExpandedChange(false)
                            onSchedule()
                        },
                    )
                    if (showFileOps) {
                        DropdownMenuItem(
                            text = { Text("Decrypt file…") },
                            onClick = {
                                onMenuExpandedChange(false)
                                onDecrypt()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Merge split files") },
                            onClick = {
                                onMenuExpandedChange(false)
                                onMerge(false)
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Force-merge") },
                            onClick = {
                                onMenuExpandedChange(false)
                                onMerge(true)
                            },
                        )
                    }
                }
            }
        }
    }
}

/** Pause / play / retry / open glyphs, drawn — no icon-pack dependency. */
@Composable
private fun ActionGlyph(action: DownloadCardAction, color: Color) {
    Canvas(Modifier.size(18.dp)) {
        val w = size.width
        val h = size.height
        when (action) {
            DownloadCardAction.Pause -> {
                val barW = w * 0.18f
                drawRoundRect(
                    color,
                    topLeft = Offset(w * 0.24f, h * 0.18f),
                    size = Size(barW, h * 0.64f),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(barW / 2f),
                )
                drawRoundRect(
                    color,
                    topLeft = Offset(w * 0.58f, h * 0.18f),
                    size = Size(barW, h * 0.64f),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(barW / 2f),
                )
            }
            DownloadCardAction.Resume, DownloadCardAction.Start -> {
                val path = Path().apply {
                    moveTo(w * 0.32f, h * 0.20f)
                    lineTo(w * 0.78f, h * 0.50f)
                    lineTo(w * 0.32f, h * 0.80f)
                    close()
                }
                drawPath(path, color)
            }
            DownloadCardAction.Retry -> {
                drawArc(
                    color,
                    startAngle = -40f,
                    sweepAngle = 300f,
                    useCenter = false,
                    topLeft = Offset(w * 0.16f, h * 0.16f),
                    size = Size(w * 0.68f, h * 0.68f),
                    style = Stroke(width = w * 0.11f, cap = StrokeCap.Round),
                )
                val head = Path().apply {
                    moveTo(w * 0.86f, h * 0.10f)
                    lineTo(w * 0.86f, h * 0.34f)
                    lineTo(w * 0.62f, h * 0.34f)
                }
                drawPath(
                    head,
                    color,
                    style = Stroke(width = w * 0.11f, cap = StrokeCap.Round, join = StrokeJoin.Round),
                )
            }
            DownloadCardAction.Open -> {
                val stroke = Stroke(width = w * 0.11f, cap = StrokeCap.Round, join = StrokeJoin.Round)
                val box = Path().apply {
                    moveTo(w * 0.62f, h * 0.18f)
                    lineTo(w * 0.20f, h * 0.18f)
                    lineTo(w * 0.20f, h * 0.82f)
                    lineTo(w * 0.82f, h * 0.82f)
                    lineTo(w * 0.82f, h * 0.42f)
                }
                drawPath(box, color, style = stroke)
                val arrow = Path().apply {
                    moveTo(w * 0.52f, h * 0.48f)
                    lineTo(w * 0.84f, h * 0.16f)
                    moveTo(w * 0.62f, h * 0.16f)
                    lineTo(w * 0.84f, h * 0.16f)
                    lineTo(w * 0.84f, h * 0.38f)
                }
                drawPath(arrow, color, style = stroke)
            }
        }
    }
}

@Composable
private fun ListCardProgress(
    row: DownloadsListViewModel.RowUi,
    state: DownloadCardState,
    palette: ListCardPalette,
    modifier: Modifier = Modifier,
) {
    val partFractions = downloadCardPartFractions(row.perPartPercents, row.partProgress)
    val isPlaylist = row.transferKind == TransferKind.PLAYLIST && row.playlistSegmentsTotal > 0
    val showParts = !isPlaylist &&
        (partFractions.isNotEmpty() || row.isParallel || row.transferKind == TransferKind.RANGE)
    Box(modifier.fillMaxWidth()) {
        when {
            isPlaylist -> ListTicksBar(row, palette)
            showParts -> ListPartsBar(row, state, palette, partFractions)
            else -> ListPlainBar(row, state, palette)
        }
    }
}

@Composable
private fun ListPartsBar(
    row: DownloadsListViewModel.RowUi,
    state: DownloadCardState,
    palette: ListCardPalette,
    partFractions: List<Float>,
) {
    val aggregate = downloadCardFraction(row.downloadedBytes, row.totalBytes)
    val bins = if (partFractions.isNotEmpty()) {
        downloadCardPartBins(partFractions)
    } else {
        downloadCardPartBins(List(8) { index -> (aggregate * 8f - index).coerceIn(0f, 1f) })
    }
    val filledCells = bins.count { it >= 0.999f }
    Row(
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        modifier = Modifier
            .fillMaxWidth()
            .height(10.dp)
            .semantics {
                contentDescription = if (partFractions.isNotEmpty()) {
                    "${partFractions.size} parts, ${percentOf(row, state) ?: 0} percent downloaded"
                } else {
                    "Multithreaded download, ${percentOf(row, state) ?: 0} percent downloaded"
                }
            }
            .testTag("segments-$filledCells"),
    ) {
        bins.forEachIndexed { index, fraction ->
            key(index) {
                val fill by animateFloatAsState(
                    fraction,
                    tween(650, easing = FastOutSlowInEasing),
                    label = "part-progress",
                )
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(ListPartNotchShape)
                        .background(palette.track)
                        .testTag("download-segment-$index"),
                ) {
                    Box(
                        Modifier
                            .fillMaxHeight()
                            .fillMaxWidth(fill.coerceIn(0f, 1f))
                            .background(
                                if (fraction >= 0.999f) palette.doneBrush else palette.progressBrush,
                            )
                            .testTag("download-segment-fill-$index"),
                    )
                }
            }
        }
    }
}

@Composable
private fun ListTicksBar(row: DownloadsListViewModel.RowUi, palette: ListCardPalette) {
    val ticks = downloadCardTickFractions(row.playlistSegmentsDone, row.playlistSegmentsTotal)
    val overall by animateFloatAsState(
        if (row.playlistSegmentsTotal > 0) {
            row.playlistSegmentsDone.toFloat() / row.playlistSegmentsTotal.toFloat()
        } else {
            0f
        },
        tween(650, easing = FastOutSlowInEasing),
        label = "segment-progress",
    )
    Row(
        horizontalArrangement = Arrangement.spacedBy(1.5.dp),
        modifier = Modifier
            .fillMaxWidth()
            .height(10.dp)
            .semantics {
                contentDescription =
                    "${row.playlistSegmentsDone} of ${row.playlistSegmentsTotal} segments downloaded"
            }
            .testTag("download-segment-ticks"),
    ) {
        ticks.forEachIndexed { index, _ ->
            val fill = (overall * ticks.size - index).coerceIn(0f, 1f)
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(1.5.dp))
                    .background(palette.track)
                    .testTag("download-tick-$index"),
            ) {
                Box(
                    Modifier
                        .fillMaxHeight()
                        .fillMaxWidth(fill)
                        .background(if (fill >= 0.999f) palette.doneBrush else palette.progressBrush)
                        .testTag("download-tick-fill-$index"),
                )
            }
        }
    }
}

@Composable
private fun ListPlainBar(
    row: DownloadsListViewModel.RowUi,
    state: DownloadCardState,
    palette: ListCardPalette,
) {
    val fraction = when {
        state == DownloadCardState.Done -> 1f
        row.totalBytes != null -> downloadCardFraction(row.downloadedBytes, row.totalBytes)
        else -> 0f
    }
    val animated by animateFloatAsState(
        fraction,
        tween(650, easing = FastOutSlowInEasing),
        label = "progress",
    )
    val indeterminate = row.totalBytes == null &&
        (state == DownloadCardState.Running || state == DownloadCardState.Waiting)
    Box(
        Modifier
            .fillMaxWidth()
            .height(10.dp)
            .clip(RoundedCornerShape(5.dp))
            .background(palette.track)
            .semantics {
                contentDescription = if (row.totalBytes == null) {
                    "Downloading, total size unknown"
                } else {
                    "${percentOf(row, state) ?: 0} percent downloaded"
                }
            }
            .testTag("progress-bar"),
    ) {
        if (indeterminate) {
            val transition = rememberInfiniteTransition(label = "indeterminate")
            val offset by transition.animateFloat(
                initialValue = -0.38f,
                targetValue = 1f,
                animationSpec = infiniteRepeatable(
                    tween(1500, easing = FastOutSlowInEasing),
                    RepeatMode.Restart,
                ),
                label = "indeterminate-offset",
            )
            BoxWithConstraints(Modifier.fillMaxSize()) {
                Box(
                    Modifier
                        .offset(x = maxWidth * offset)
                        .fillMaxWidth(0.38f)
                        .fillMaxHeight()
                        .background(
                            Brush.horizontalGradient(
                                listOf(
                                    Color.Transparent,
                                    palette.progressStart,
                                    palette.progressEnd,
                                    Color.Transparent,
                                ),
                            ),
                        )
                        .testTag("progress-fill"),
                )
            }
        } else {
            Box(
                Modifier
                    .fillMaxHeight()
                    .fillMaxWidth(animated.coerceIn(0f, 1f))
                    .clip(RoundedCornerShape(5.dp))
                    .background(if (state == DownloadCardState.Done) palette.doneBrush else palette.progressBrush)
                    .testTag("progress-fill"),
            )
        }
    }
}

private object ListPartNotchShape : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val notch = with(density) { 3.dp.toPx() }.coerceAtMost(size.width / 2f)
        val path = Path().apply {
            moveTo(0f, 0f)
            lineTo(size.width - notch, 0f)
            lineTo(size.width, size.height)
            lineTo(notch, size.height)
            close()
        }
        return Outline.Generic(path)
    }
}

private data class ListMetaSpan(val text: String, val color: Color, val bold: Boolean = false)

@Composable
private fun ListMetaLine(
    row: DownloadsListViewModel.RowUi,
    state: DownloadCardState,
    palette: ListCardPalette,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val spans = listMetaSpans(row, state, palette, scheme.onSurface, scheme.onSurfaceVariant)
    Text(
        buildAnnotatedString {
            spans.forEachIndexed { index, span ->
                if (index > 0) {
                    withStyle(SpanStyle(color = scheme.onSurfaceVariant.copy(alpha = 0.65f))) {
                        append(" · ")
                    }
                }
                withStyle(
                    SpanStyle(
                        color = span.color,
                        fontWeight = if (span.bold) FontWeight.Bold else FontWeight.Medium,
                    ),
                ) { append(span.text) }
            }
        },
        fontFamily = FontFamily.Monospace,
        fontSize = 11.5.sp,
        lineHeight = 14.sp,
        color = scheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier.fillMaxWidth().testTag("download-meta"),
    )
}

private fun listMetaSpans(
    row: DownloadsListViewModel.RowUi,
    state: DownloadCardState,
    palette: ListCardPalette,
    ink: Color,
    mute: Color,
): List<ListMetaSpan> {
    val spans = mutableListOf<ListMetaSpan>()
    val sizeText = when {
        state == DownloadCardState.Queued && row.totalBytes != null ->
            formatFileSize(row.totalBytes)
        state == DownloadCardState.Done ->
            formatFileSize(row.totalBytes ?: row.downloadedBytes)
        row.totalBytes == null -> formatFileSize(row.downloadedBytes)
        else -> "${formatFileSize(row.downloadedBytes)} / ${formatFileSize(row.totalBytes)}"
    }
    val segmentText = if (row.playlistSegmentsTotal > 0) {
        "${row.playlistSegmentsDone}/${row.playlistSegmentsTotal} seg"
    } else {
        null
    }
    val partCount = downloadCardPartFractions(row.perPartPercents, row.partProgress).size
    when (state) {
        DownloadCardState.Running -> {
            spans += ListMetaSpan(sizeText, mute)
            if (!row.resumeSupported) {
                spans += ListMetaSpan("Resume: No", palette.stateText, bold = true)
            }
            spans += ListMetaSpan(formatFileSize(row.bytesPerSecond) + "/s", Color(0xFFF2501B), bold = true)
            segmentText?.let { spans += ListMetaSpan(it, ink, bold = true) }
            if (partCount > 1) spans += ListMetaSpan("$partCount parts", mute)
            val eta = downloadCardEtaText(row.downloadedBytes, row.totalBytes, row.bytesPerSecond)
            when {
                eta != null -> spans += ListMetaSpan(eta, mute)
                row.totalBytes == null && segmentText == null ->
                    spans += ListMetaSpan("size unknown", mute)
            }
        }
        DownloadCardState.Paused, DownloadCardState.Cancelled -> {
            spans += ListMetaSpan(sizeText, mute)
            segmentText?.let { spans += ListMetaSpan(it, ink, bold = true) }
            if (partCount > 1) spans += ListMetaSpan("$partCount parts", mute)
            if (!row.resumeSupported && state == DownloadCardState.Paused) {
                spans += ListMetaSpan("Resume: No", palette.stateText, bold = true)
            }
            if (state == DownloadCardState.Cancelled) spans += ListMetaSpan("Cancelled", mute)
        }
        DownloadCardState.Failed -> {
            if (segmentText != null) {
                spans += ListMetaSpan(segmentText, ink, bold = true)
            } else {
                spans += ListMetaSpan(sizeText, mute)
            }
            spans += ListMetaSpan(
                if (row.linkExpired) "Link expired" else failureText(row.errorReason),
                palette.stateText,
                bold = true,
            )
            if (segmentText != null && row.playlistSegmentsDone > 0) {
                spans += ListMetaSpan("finished segments kept", mute)
            }
        }
        DownloadCardState.Queued -> {
            spans += ListMetaSpan(sizeText, mute)
            spans += ListMetaSpan(
                if (row.queuePosition != null) "Waiting · #${row.queuePosition}" else "Waiting",
                mute,
            )
            segmentText?.let { spans += ListMetaSpan(it, ink, bold = true) }
        }
        DownloadCardState.Waiting -> {
            spans += ListMetaSpan(sizeText, mute)
            segmentText?.let { spans += ListMetaSpan(it, ink, bold = true) }
            spans += ListMetaSpan(waitText(row.errorReason), palette.stateText, bold = true)
        }
        DownloadCardState.Done -> {
            spans += ListMetaSpan(sizeText, mute)
            downloadCardDoneDateText(row.updatedAt, System.currentTimeMillis())
                ?.let { spans += ListMetaSpan(it, mute) }
            if (row.conversionNeeded) {
                spans += ListMetaSpan("Conversion pending", palette.stateText, bold = true)
            }
        }
    }
    return spans
}

private fun failureText(reason: String?): String = when (reason) {
    "NETWORK_ERROR" -> "Network error"
    "NOT_FOUND" -> "File not found"
    "FORBIDDEN" -> "Access denied by the host"
    "LINK_EXPIRED" -> "Link expired"
    "OUT_OF_SPACE" -> "Not enough space"
    "DB_CORRUPT", "DB_OPEN_FAILED" -> "Storage error"
    null -> "Download failed"
    else -> reason
}

private fun waitText(reason: String?): String = when (reason) {
    "WIFI_ONLY" -> "Waiting for Wi-Fi"
    "ROAMING" -> "Waiting — roaming"
    "METERED_NOT_ALLOWED" -> "Waiting — mobile data off"
    "CAPTIVE_PORTAL" -> "Waiting — sign in to Wi-Fi"
    "CHARGING_REQUIRED" -> "Waiting — plug in to charge"
    "BATTERY_LOW" -> "Waiting — low battery"
    "THERMAL_LIMIT" -> "Waiting — phone is hot"
    "VPN_REQUIRED" -> "Waiting — VPN required"
    null -> "Waiting for network"
    else -> "Waiting"
}

/**
 * Scheduled / hidden / file-missing / link-health markers. These
 * are secondary facts, so they sit under the meta line only when
 * present — the card's fixed zones never move for them.
 */
@Composable
private fun SecondaryIndicators(
    row: DownloadsListViewModel.RowUi,
    onRefresh: () -> Unit,
    onRedownload: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    if (row.scheduled || row.hidden) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.padding(top = 4.dp),
        ) {
            if (row.scheduled) {
                Text(
                    "Scheduled",
                    fontSize = 11.sp,
                    color = scheme.onSurfaceVariant,
                    modifier = Modifier.testTag("scheduled-indicator"),
                )
            }
            if (row.hidden) {
                Text(
                    "Hidden",
                    fontSize = 11.sp,
                    color = scheme.onSurfaceVariant,
                    modifier = Modifier.testTag("hidden-indicator"),
                )
            }
        }
    }
    if (row.fileMissing) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.testTag("file-missing-indicator"),
        ) {
            Text(
                "File missing",
                fontSize = 11.5.sp,
                color = scheme.error,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onRedownload) { Text("Re-download") }
        }
    }
    val health = row.health
    if (health != null && health.verdict != LinkHealthVerdict.HEALTHY) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.testTag("health-indicator"),
        ) {
            Text(
                health.reason,
                fontSize = 11.5.sp,
                color = if (health.verdict == LinkHealthVerdict.DEAD) {
                    scheme.error
                } else {
                    scheme.onSurfaceVariant
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (health.refreshAvailable) {
                TextButton(onClick = onRefresh) { Text("Refresh") }
            }
        }
    }
}

private data class ListCardPalette(
    val spine: Color,
    val wash: Color,
    val base: Color,
    val border: Color,
    val track: Color,
    val stateText: Color,
    val progressStart: Color,
    val progressEnd: Color,
    val buttonBrush: Brush,
    val buttonContent: Color,
) {
    val progressBrush: Brush get() = Brush.horizontalGradient(listOf(progressStart, progressEnd))
    val doneBrush: Brush
        get() = Brush.horizontalGradient(listOf(Color(0xFF1E8E5A), Color(0xFF35B57A)))
}

private fun listCardPalette(
    state: DownloadCardState,
    dark: Boolean,
    surface: Color,
    onSurface: Color,
    onSurfaceVariant: Color,
    outline: Color,
): ListCardPalette {
    val pri = Color(0xFFF2501B)
    val ok = Color(0xFF1E8E5A)
    val amber = if (dark) Color(0xFFE0A83C) else Color(0xFFB97A0E)
    val amber2 = Color(0xFFE0A83C)
    val rose = if (dark) Color(0xFFF0766A) else Color(0xFFC23325)
    val rose2 = Color(0xFFE4573D)
    val track = if (dark) Color(0xFF2C2620) else Color(0xFFEFE7D9)
    return when (state) {
        DownloadCardState.Running -> ListCardPalette(
            spine = pri,
            wash = pri.copy(alpha = if (dark) 0.15f else 0.09f),
            base = surface,
            border = if (dark) Color(0xFF5A3120) else Color(0xFFF3C9B8),
            track = track,
            stateText = pri,
            progressStart = pri,
            progressEnd = Color(0xFFFF8A3D),
            buttonBrush = Brush.linearGradient(listOf(onSurface, onSurface)),
            buttonContent = surface,
        )
        DownloadCardState.Paused, DownloadCardState.Waiting -> ListCardPalette(
            spine = amber,
            wash = amber.copy(alpha = 0.15f),
            base = if (state == DownloadCardState.Paused) {
                if (dark) Color(0xFF2A2111) else Color(0xFFFBF3DF)
            } else {
                surface
            },
            border = if (dark) Color(0xFF4A3A17) else Color(0xFFEBD9AC),
            track = track,
            stateText = amber,
            progressStart = amber,
            progressEnd = amber2,
            buttonBrush = Brush.linearGradient(listOf(amber2, amber)),
            buttonContent = Color(0xFFFFF9EC),
        )
        DownloadCardState.Failed -> ListCardPalette(
            spine = rose,
            wash = rose.copy(alpha = 0.13f),
            base = if (dark) Color(0xFF2E1815) else Color(0xFFFBEAE6),
            border = if (dark) Color(0xFF52251F) else Color(0xFFF0C4BA),
            track = track,
            stateText = rose,
            progressStart = rose,
            progressEnd = rose2,
            buttonBrush = Brush.linearGradient(listOf(rose2, rose)),
            buttonContent = Color(0xFFFFF5F2),
        )
        DownloadCardState.Done -> ListCardPalette(
            spine = ok,
            wash = ok.copy(alpha = if (dark) 0.12f else 0.09f),
            base = surface,
            border = outline,
            track = track,
            stateText = ok,
            progressStart = ok,
            progressEnd = Color(0xFF35B57A),
            buttonBrush = Brush.linearGradient(listOf(ok.copy(alpha = 0.14f), ok.copy(alpha = 0.14f))),
            buttonContent = ok,
        )
        DownloadCardState.Queued, DownloadCardState.Cancelled -> ListCardPalette(
            spine = onSurfaceVariant,
            wash = onSurfaceVariant.copy(alpha = 0.09f),
            base = surface,
            border = outline,
            track = track,
            stateText = onSurfaceVariant,
            progressStart = onSurfaceVariant,
            progressEnd = onSurfaceVariant,
            buttonBrush = Brush.linearGradient(listOf(Color.Transparent, Color.Transparent)),
            buttonContent = onSurfaceVariant,
        )
    }
}
