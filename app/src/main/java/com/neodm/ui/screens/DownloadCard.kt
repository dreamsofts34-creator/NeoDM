package com.neodm.ui.screens

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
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
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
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
import com.dreamsofts.neodm.downloads.downloadCardHost
import com.dreamsofts.neodm.downloads.downloadCardPartBins
import com.dreamsofts.neodm.downloads.downloadCardPartFractions
import com.dreamsofts.neodm.downloads.downloadCardPercent
import com.dreamsofts.neodm.downloads.downloadCardState
import com.dreamsofts.neodm.downloads.downloadCardStateWord
import com.dreamsofts.neodm.downloads.downloadCardTickFractions
import com.dreamsofts.neodm.downloads.downloadFileKind
import com.neodm.ui.components.Ico
import com.neodm.ui.components.NeoIcon
import com.neodm.ui.components.mono
import com.neodm.ui.model.DlStatus
import com.neodm.ui.model.Download
import com.neodm.ui.model.downloadSizeText
import com.neodm.ui.model.failureReasonText
import com.neodm.ui.model.formatSize
import com.neodm.ui.model.formatSpeed
import com.neodm.ui.model.waitReasonText
import com.neodm.ui.theme.Neo
import com.neodm.ui.theme.NeoColors
import kotlin.math.roundToInt

/**
 * B24: the approved Downloads card (preview round 3, owner-final
 * 2026-12-12). Two zones, always: a flexible content column that
 * truncates, and a fixed 54 dp action rail whose 44 dp circular
 * button sits in the same place in every state — the thumb never
 * hunts, and nothing is layered over text or controls. The state
 * spine + colour wash from the left edge and the notched parts /
 * film-strip progress are the signature; everything else is quiet.
 *
 * Real data only: parts come from the live worker percents or the
 * durable segment table, HLS counts from the playlist tally, an
 * unknown total shows an indeterminate bar and no percentage.
 */
@Composable
internal fun DownloadCard(
    d: Download,
    speed: Float,
    modifier: Modifier = Modifier,
    onAction: () -> Unit,
    onStartNow: () -> Unit,
    onDownloadClick: () -> Unit,
    onLongPress: () -> Unit,
    onRefreshLink: () -> Unit,
) {
    val c = Neo.colors
    val state = cardStateOf(d)
    val action = downloadCardAction(state)
    val palette = cardPalette(state, c)
    val shape = RoundedCornerShape(18.dp)
    val linkExpired = d.isFailed && d.errorReason == "LINK_EXPIRED"

    // State colours cross-fade instead of snapping when a download
    // pauses, fails or finishes under the user's eye.
    val spine by animateColorAsState(palette.spine, tween(300), label = "card-spine")
    val wash by animateColorAsState(palette.wash, tween(300), label = "card-wash")
    val base by animateColorAsState(palette.base, tween(300), label = "card-base")
    val border by animateColorAsState(palette.border, tween(300), label = "card-border")

    val doPrimary: () -> Unit = when (action) {
        DownloadCardAction.Open -> onDownloadClick
        DownloadCardAction.Start -> onStartNow
        else -> onAction
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .shadow(2.dp, shape, clip = false)
            .clip(shape)
            .background(base)
            .border(1.dp, border, shape)
            .testTag("download-card-${d.id}"),
    ) {
        // Colour wash from the left edge, fading across the card.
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
        // Inset signal spine. The content column reserves its space
        // with start padding, so it never touches text.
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
                    .combinedClickable(onClick = doPrimary, onLongClick = onLongPress)
                    .padding(start = 15.dp, end = 10.dp, top = 10.dp, bottom = 10.dp)
                    .alpha(if (state == DownloadCardState.Queued) 0.82f else 1f),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(9.dp),
                ) {
                    TypeTile(d.ext)
                    Column(Modifier.weight(1f)) {
                        Text(
                            d.name,
                            fontSize = 14.sp,
                            lineHeight = 17.sp,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = (-0.1).sp,
                            color = c.ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            subLineOf(d),
                            style = mono(10.5f, c.mute),
                            lineHeight = 13.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = 1.dp),
                        )
                    }
                    PercentBlock(d, state, palette)
                }
                CardProgress(d, state, palette, Modifier.padding(top = 8.dp))
                MetaLine(d, state, speed, palette, Modifier.padding(top = 7.dp))
                if (linkExpired) {
                    TextButton(onClick = onRefreshLink) {
                        Text(
                            "Refresh link",
                            color = c.pri,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
                // Resume-by-skip: the bar cannot move until the
                // durable prefix is re-read, so the card says so
                // with live numbers instead of looking dead.
                if (state == DownloadCardState.Running && d.skipTotalBytes > 0) {
                    Text(
                        "Resuming… " + formatSize(d.skippedBytes / 1_000_000f) +
                            " / " + formatSize(d.skipTotalBytes / 1_000_000f),
                        style = mono(11f, c.mute),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }
            ActionRail(action, state, palette, onClick = doPrimary)
        }
    }
}

private fun cardStateOf(d: Download): DownloadCardState =
    d.engineStatus?.let { downloadCardState(it, d.isFailed) }
        ?: when {
            d.isFailed -> DownloadCardState.Failed
            d.status == DlStatus.Running -> DownloadCardState.Running
            d.status == DlStatus.Paused -> DownloadCardState.Paused
            d.status == DlStatus.Waiting -> DownloadCardState.Waiting
            else -> DownloadCardState.Done
        }

private fun subLineOf(d: Download): String {
    val host = d.host.ifBlank { downloadCardHost(d.url) }
    if (host.isNotBlank()) return host
    return when (d.transferKind) {
        TransferKind.PLAYLIST -> "HLS stream"
        TransferKind.RANGE -> "Multithreaded"
        TransferKind.TORRENT -> "Torrent"
        TransferKind.STREAM -> "Single stream"
    }
}

/** Exact stage word for the finishing/checking engine states. */
private fun stateWordOf(d: Download, state: DownloadCardState): String =
    when (d.engineStatus) {
        DownloadStatus.PROBING -> "CHECKING"
        DownloadStatus.REFRESHING_LINK -> "REFRESHING"
        DownloadStatus.RETRY_WAIT -> "RETRYING"
        DownloadStatus.VERIFYING -> "VERIFYING"
        DownloadStatus.PUBLISHING -> "FINISHING"
        else -> downloadCardStateWord(state)
    }

@Composable
private fun PercentBlock(d: Download, state: DownloadCardState, palette: CardPalette) {
    val c = Neo.colors
    val percent = percentOf(d, state)
    Column(
        horizontalAlignment = Alignment.End,
        modifier = Modifier.widthIn(min = 46.dp).testTag("download-percent"),
    ) {
        if (percent == null) {
            Text(
                "—",
                style = mono(18f, c.ink, FontWeight.Bold),
                lineHeight = 18.sp,
                maxLines = 1,
                softWrap = false,
            )
        } else {
            Text(
                buildAnnotatedString {
                    append(percent.toString())
                    withStyle(SpanStyle(fontSize = 11.sp, color = c.mute)) { append("%") }
                },
                style = mono(18f, c.ink, FontWeight.Bold),
                lineHeight = 18.sp,
                maxLines = 1,
                softWrap = false,
            )
        }
        Text(
            stateWordOf(d, state),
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

/**
 * Byte percentage when the total is known; segment percentage for a
 * playlist whose byte total is not (the meta line carries the exact
 * segment count next to it, so the basis is never hidden).
 */
private fun percentOf(d: Download, state: DownloadCardState): Int? {
    downloadCardPercent(d.downloadedBytes, d.totalBytes, state)?.let { return it }
    if (state == DownloadCardState.Queued) return null
    if (d.playlistSegmentsTotal > 0) {
        return (d.playlistSegmentsDone.toFloat() / d.playlistSegmentsTotal.toFloat() * 100f)
            .roundToInt()
            .coerceIn(0, 100)
    }
    return null
}

@Composable
private fun TypeTile(ext: String) {
    val kind = downloadFileKind(ext)
    val (top, bottom) = tileColors(kind)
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
                ext.uppercase().take(4).ifBlank { "—" },
                style = mono(11f, Color(0xFFFFF9F2), FontWeight.Bold),
                lineHeight = 11.sp,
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

private fun tileColors(kind: DownloadFileKind): Pair<Color, Color> = when (kind) {
    DownloadFileKind.Video -> Color(0xFFF2501B) to Color(0xFFB92F08)
    DownloadFileKind.Archive -> Color(0xFFC98A12) to Color(0xFF8F5E05)
    DownloadFileKind.Audio -> Color(0xFF7C4DBE) to Color(0xFF4E2A86)
    DownloadFileKind.Doc -> Color(0xFF2563EB) to Color(0xFF173E96)
    DownloadFileKind.App -> Color(0xFF1E8E5A) to Color(0xFF0F5C39)
    DownloadFileKind.Image -> Color(0xFF0E7490) to Color(0xFF155E75)
    DownloadFileKind.File -> Color(0xFF8A7F70) to Color(0xFF5D5346)
}

/**
 * The fixed action rail: identical width, divider, 44 dp button and
 * label slot on every card. It is a sibling of the clickable
 * content column, so its tap target is unambiguous.
 */
@Composable
private fun ActionRail(
    action: DownloadCardAction,
    state: DownloadCardState,
    palette: CardPalette,
    onClick: () -> Unit,
) {
    val c = Neo.colors
    Row(Modifier.width(54.dp).fillMaxHeight().testTag("download-action-rail")) {
        Box(Modifier.width(1.dp).fillMaxHeight().background(c.line))
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            modifier = Modifier.weight(1f).fillMaxHeight().padding(horizontal = 5.dp, vertical = 8.dp),
        ) {
            val interaction = remember { MutableInteractionSource() }
            val pressed by interaction.collectIsPressedAsState()
            val scale by animateFloatAsState(
                if (pressed) 0.92f else 1f,
                tween(120, easing = FastOutSlowInEasing),
                label = "action-press",
            )
            val icon = when (action) {
                DownloadCardAction.Pause -> NeoIcon.Pause
                DownloadCardAction.Resume, DownloadCardAction.Start -> NeoIcon.Play
                DownloadCardAction.Retry -> NeoIcon.Refresh
                DownloadCardAction.Open -> NeoIcon.ExternalLink
            }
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
                    .shadow(if (state == DownloadCardState.Queued || state == DownloadCardState.Done) 0.dp else 3.dp, CircleShape, clip = false)
                    .clip(CircleShape)
                    .background(palette.buttonBrush)
                    .border(
                        1.dp,
                        if (state == DownloadCardState.Queued) c.mute.copy(alpha = 0.55f) else Color.Transparent,
                        CircleShape,
                    )
                    .clickable(
                        interactionSource = interaction,
                        indication = null,
                        role = Role.Button,
                        onClick = onClick,
                    )
                    .testTag("download-action"),
                contentAlignment = Alignment.Center,
            ) {
                Ico(icon, size = 18.dp, tint = palette.buttonContent, description = label)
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
        }
    }
}

@Composable
private fun CardProgress(
    d: Download,
    state: DownloadCardState,
    palette: CardPalette,
    modifier: Modifier = Modifier,
) {
    val partFractions = downloadCardPartFractions(d.perPartPercents, d.partProgress)
    val isPlaylist = d.transferKind == TransferKind.PLAYLIST && d.playlistSegmentsTotal > 0
    val showParts = !isPlaylist &&
        (partFractions.isNotEmpty() || d.isParallel || d.transferKind == TransferKind.RANGE)
    Box(modifier.fillMaxWidth()) {
        when {
            isPlaylist -> TicksBar(d, state, palette)
            showParts -> PartsBar(d, state, palette, partFractions)
            else -> PlainBar(d, state, palette)
        }
    }
}

/** Notched parts bar: one cell per part (grouped past 16), finished parts green. */
@Composable
private fun PartsBar(
    d: Download,
    state: DownloadCardState,
    palette: CardPalette,
    partFractions: List<Float>,
) {
    val c = Neo.colors
    val aggregate = downloadCardFraction(d.downloadedBytes, d.totalBytes)
    val bins = if (partFractions.isNotEmpty()) {
        downloadCardPartBins(partFractions)
    } else {
        // Genuinely parallel, no part table yet: the aggregate
        // eight-cell look (it really did split) — never for a
        // single-stream row, which takes the plain bar instead.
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
                    "${partFractions.size} parts, ${percentOf(d, state) ?: 0} percent downloaded"
                } else {
                    "Multithreaded download, ${percentOf(d, state) ?: 0} percent downloaded"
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
                        .clip(PartNotchShape)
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

/** Film-strip ticks for HLS; exact counts live in the meta line. */
@Composable
private fun TicksBar(d: Download, state: DownloadCardState, palette: CardPalette) {
    val ticks = downloadCardTickFractions(d.playlistSegmentsDone, d.playlistSegmentsTotal)
    val overall by animateFloatAsState(
        if (d.playlistSegmentsTotal > 0) {
            d.playlistSegmentsDone.toFloat() / d.playlistSegmentsTotal.toFloat()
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
                    "${d.playlistSegmentsDone} of ${d.playlistSegmentsTotal} segments downloaded"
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

/** One straight bar; unknown totals slide indeterminately while active. */
@Composable
private fun PlainBar(d: Download, state: DownloadCardState, palette: CardPalette) {
    val fraction = when {
        state == DownloadCardState.Done -> 1f
        d.totalBytes != null -> downloadCardFraction(d.downloadedBytes, d.totalBytes)
        else -> 0f
    }
    val animated by animateFloatAsState(
        fraction,
        tween(650, easing = FastOutSlowInEasing),
        label = "progress",
    )
    val indeterminate = d.totalBytes == null &&
        (state == DownloadCardState.Running || state == DownloadCardState.Waiting)
    Box(
        Modifier
            .fillMaxWidth()
            .height(10.dp)
            .clip(RoundedCornerShape(5.dp))
            .background(palette.track)
            .semantics {
                contentDescription = if (d.totalBytes == null) {
                    "Downloading, total size unknown"
                } else {
                    "${percentOf(d, state) ?: 0} percent downloaded"
                }
            }
            .testTag("download-progress-bar"),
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
                        .testTag("download-progress-fill"),
                )
            }
        } else {
            Box(
                Modifier
                    .fillMaxHeight()
                    .fillMaxWidth(animated.coerceIn(0f, 1f))
                    .clip(RoundedCornerShape(5.dp))
                    .background(if (state == DownloadCardState.Done) palette.doneBrush else palette.progressBrush)
                    .testTag("download-progress-fill"),
            )
        }
    }
}

/** Parallelogram cell: the notched signal-segment motif. */
private object PartNotchShape : Shape {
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

private data class MetaSpan(val text: String, val color: Color, val bold: Boolean = false)

@Composable
private fun MetaLine(
    d: Download,
    state: DownloadCardState,
    speed: Float,
    palette: CardPalette,
    modifier: Modifier = Modifier,
) {
    val c = Neo.colors
    val spans = metaSpans(d, state, speed, c, palette)
    Text(
        buildAnnotatedString {
            spans.forEachIndexed { index, span ->
                if (index > 0) {
                    withStyle(SpanStyle(color = c.mute.copy(alpha = 0.65f))) { append(" · ") }
                }
                withStyle(
                    SpanStyle(
                        color = span.color,
                        fontWeight = if (span.bold) FontWeight.Bold else FontWeight.Medium,
                    ),
                ) { append(span.text) }
            }
        },
        style = mono(11.5f, c.mute),
        lineHeight = 14.sp,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier.fillMaxWidth().testTag("download-meta"),
    )
}

private fun metaSpans(
    d: Download,
    state: DownloadCardState,
    speed: Float,
    c: NeoColors,
    palette: CardPalette,
): List<MetaSpan> {
    val spans = mutableListOf<MetaSpan>()
    val sizeText = if (state == DownloadCardState.Queued && d.totalBytes != null) {
        formatSize(d.totalBytes / 1_000_000f)
    } else {
        downloadSizeText(d)
    }
    val segmentText = if (d.playlistSegmentsTotal > 0) {
        "${d.playlistSegmentsDone}/${d.playlistSegmentsTotal} seg"
    } else {
        null
    }
    val partCount = downloadCardPartFractions(d.perPartPercents, d.partProgress).size
    when (state) {
        DownloadCardState.Running -> {
            spans += MetaSpan(sizeText, c.mute)
            if (!d.resumeSupported) spans += MetaSpan("Resume: No", palette.stateText, bold = true)
            spans += MetaSpan(formatSpeed(speed) + " MB/s", c.pri, bold = true)
            segmentText?.let { spans += MetaSpan(it, c.ink, bold = true) }
            if (partCount > 1) spans += MetaSpan("$partCount parts", c.mute)
            val eta = downloadCardEtaText(
                d.downloadedBytes,
                d.totalBytes,
                (speed * 1_000_000f).toLong(),
            )
            when {
                eta != null -> spans += MetaSpan(eta, c.mute)
                d.totalBytes == null && segmentText == null ->
                    spans += MetaSpan("size unknown", c.mute)
            }
        }
        DownloadCardState.Paused, DownloadCardState.Cancelled -> {
            spans += MetaSpan(sizeText, c.mute)
            segmentText?.let { spans += MetaSpan(it, c.ink, bold = true) }
            if (partCount > 1) spans += MetaSpan("$partCount parts", c.mute)
            if (!d.resumeSupported && state == DownloadCardState.Paused) {
                spans += MetaSpan("Resume: No", palette.stateText, bold = true)
            }
            if (state == DownloadCardState.Cancelled) spans += MetaSpan("Cancelled", c.mute)
        }
        DownloadCardState.Failed -> {
            if (segmentText != null) {
                spans += MetaSpan(segmentText, c.ink, bold = true)
            } else {
                spans += MetaSpan(sizeText, c.mute)
            }
            spans += MetaSpan(
                if (d.errorReason == "LINK_EXPIRED") {
                    "Link expired"
                } else {
                    failureReasonText(d.errorReason)
                },
                palette.stateText,
                bold = true,
            )
            if (segmentText != null && d.playlistSegmentsDone > 0) {
                spans += MetaSpan("finished segments kept", c.mute)
            }
        }
        DownloadCardState.Queued -> {
            spans += MetaSpan(sizeText, c.mute)
            spans += MetaSpan(
                if (d.queuePosition != null) "Waiting · #${d.queuePosition}" else "Waiting",
                c.mute,
            )
            segmentText?.let { spans += MetaSpan(it, c.ink, bold = true) }
        }
        DownloadCardState.Waiting -> {
            spans += MetaSpan(sizeText, c.mute)
            segmentText?.let { spans += MetaSpan(it, c.ink, bold = true) }
            spans += MetaSpan(waitReasonText(d.errorReason), palette.stateText, bold = true)
        }
        DownloadCardState.Done -> {
            spans += MetaSpan(sizeText, c.mute)
            downloadCardDoneDateText(d.updatedAt, System.currentTimeMillis())
                ?.let { spans += MetaSpan(it, c.mute) }
            if (d.conversionNeeded) {
                spans += MetaSpan("Conversion pending", palette.stateText, bold = true)
            }
        }
    }
    return spans
}

private data class CardPalette(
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

private fun cardPalette(state: DownloadCardState, c: NeoColors): CardPalette {
    val amber = if (c.isDark) Color(0xFFE0A83C) else Color(0xFFB97A0E)
    val amber2 = Color(0xFFE0A83C)
    val rose = if (c.isDark) Color(0xFFF0766A) else Color(0xFFC23325)
    val rose2 = Color(0xFFE4573D)
    val track = if (c.isDark) Color(0xFF2C2620) else Color(0xFFEFE7D9)
    return when (state) {
        DownloadCardState.Running -> CardPalette(
            spine = c.pri,
            wash = c.pri.copy(alpha = if (c.isDark) 0.15f else 0.09f),
            base = c.card,
            border = if (c.isDark) Color(0xFF5A3120) else Color(0xFFF3C9B8),
            track = track,
            stateText = c.pri,
            progressStart = c.pri,
            progressEnd = Color(0xFFFF8A3D),
            buttonBrush = Brush.linearGradient(listOf(c.ink, c.ink)),
            buttonContent = c.bg,
        )
        DownloadCardState.Paused, DownloadCardState.Waiting -> CardPalette(
            spine = amber,
            wash = amber.copy(alpha = 0.15f),
            base = if (state == DownloadCardState.Paused) {
                if (c.isDark) Color(0xFF2A2111) else Color(0xFFFBF3DF)
            } else {
                c.card
            },
            border = if (c.isDark) Color(0xFF4A3A17) else Color(0xFFEBD9AC),
            track = track,
            stateText = amber,
            progressStart = amber,
            progressEnd = amber2,
            buttonBrush = Brush.linearGradient(listOf(amber2, amber)),
            buttonContent = Color(0xFFFFF9EC),
        )
        DownloadCardState.Failed -> CardPalette(
            spine = rose,
            wash = rose.copy(alpha = 0.13f),
            base = if (c.isDark) Color(0xFF2E1815) else Color(0xFFFBEAE6),
            border = if (c.isDark) Color(0xFF52251F) else Color(0xFFF0C4BA),
            track = track,
            stateText = rose,
            progressStart = rose,
            progressEnd = rose2,
            buttonBrush = Brush.linearGradient(listOf(rose2, rose)),
            buttonContent = Color(0xFFFFF5F2),
        )
        DownloadCardState.Done -> CardPalette(
            spine = c.ok,
            wash = c.ok.copy(alpha = if (c.isDark) 0.12f else 0.09f),
            base = c.card,
            border = c.line,
            track = track,
            stateText = c.ok,
            progressStart = c.ok,
            progressEnd = Color(0xFF35B57A),
            buttonBrush = Brush.linearGradient(
                listOf(c.ok.copy(alpha = 0.14f), c.ok.copy(alpha = 0.14f)),
            ),
            buttonContent = c.ok,
        )
        DownloadCardState.Queued, DownloadCardState.Cancelled -> CardPalette(
            spine = c.mute,
            wash = c.mute.copy(alpha = 0.09f),
            base = c.card,
            border = c.line,
            track = track,
            stateText = c.mute,
            progressStart = c.mute,
            progressEnd = c.mute,
            buttonBrush = Brush.linearGradient(listOf(Color.Transparent, Color.Transparent)),
            buttonContent = c.mute,
        )
    }
}
