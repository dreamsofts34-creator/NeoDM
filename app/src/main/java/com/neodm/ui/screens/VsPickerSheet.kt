package com.neodm.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dreamsofts.neodm.vsengine.VsStream
import com.dreamsofts.neodm.vsengine.VsVideo
import com.neodm.ui.components.Ico
import com.neodm.ui.components.NeoIcon
import com.neodm.ui.components.mono
import com.neodm.ui.model.NeoState
import com.neodm.ui.theme.Neo

/**
 * Lane F (VS Engine wiring, 2026-12-09): the detected-videos picker.
 *
 * A bottom sheet over the browser (same shape as the group picker):
 * the current page's detected videos → tap one → its quality
 * variants → tap one → resolve → the download editor → the engine.
 * DRM variants never reach this sheet (the host filters them out of
 * `state.vsVideos` — the resolver refuses DRM, so a tappable DRM row
 * would be a dead end). Audio-only variants are never listed: the
 * registry never produces them as videos, and a variant's companion
 * audio rides with the download, never as its own row.
 *
 * Minimal by design: title, list, variants — no settings, no
 * pre-resolve, no auto-download. Professional English only.
 */
@Composable
fun VsPickerSheet(state: NeoState) {
    val c = Neo.colors
    val selected = state.vsSelectedVideo
    Column(
        Modifier.fillMaxWidth().background(c.card, RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp))
            .navigationBarsPadding().imePadding()
            .padding(start = 20.dp, end = 20.dp, top = 14.dp, bottom = 18.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                if (selected == null) "Videos on this page" else selected.title,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Box(
                Modifier.size(36.dp).clip(CircleShape).clickable { state.closeVsPicker() },
                contentAlignment = Alignment.Center,
            ) { Ico(NeoIcon.Close, size = 18.dp, tint = c.mute, description = "Close") }
        }
        if (selected == null) {
            VsVideoList(state)
        } else {
            VsVariantList(state, selected)
        }
    }
}

/** The video list (one row per detected video). */
@Composable
private fun VsVideoList(state: NeoState) {
    val c = Neo.colors
    val videos = state.vsVideos
    if (videos.isEmpty()) {
        Text(
            "No videos on this page yet",
            fontSize = 14.sp,
            color = c.mute,
            modifier = Modifier.fillMaxWidth().padding(vertical = 18.dp),
        )
        return
    }
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(top = 8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        videos.forEach { video ->
            Row(
                Modifier.fillMaxWidth().height(60.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .clickable { state.selectVsVideo(video) }
                    .padding(horizontal = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // The play tile (the format lives in the meta line —
                // the tile stays one shape for every row).
                Box(
                    Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(c.tone),
                    contentAlignment = Alignment.Center,
                ) { Ico(NeoIcon.Play, size = 18.dp, tint = c.pri, description = null) }
                Column(Modifier.weight(1f)) {
                    Text(
                        video.title,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        vsVideoMeta(video),
                        style = mono(12f, c.mute),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Ico(NeoIcon.Chevron, size = 18.dp, tint = c.mute, description = "Choose quality")
            }
        }
    }
}

/** One video's quality variants (best first). */
@Composable
private fun VsVariantList(state: NeoState, video: VsVideo) {
    val c = Neo.colors
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(top = 8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().height(44.dp)
                .clip(RoundedCornerShape(12.dp))
                .clickable { state.selectVsVideo(null) }
                .padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Ico(NeoIcon.Back, size = 18.dp, tint = c.pri, description = null)
            Text("All videos", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = c.pri)
        }
        video.variants.forEach { variant ->
            val resolving = state.vsResolvingStream == variant
            Row(
                Modifier.fillMaxWidth().height(56.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .clickable(enabled = !resolving) { state.pickVsVariant(variant) }
                    .padding(horizontal = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        variant.qualityLabel,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        vsVariantMeta(variant),
                        style = mono(12f, c.mute),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (resolving) {
                    CircularProgressIndicator(
                        color = c.pri,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(20.dp),
                    )
                } else {
                    Ico(NeoIcon.Down, size = 20.dp, tint = c.pri, description = "Download ${variant.qualityLabel}")
                }
            }
        }
    }
}

/** The meta line under a video row: format · best quality · duration. */
private fun vsVideoMeta(video: VsVideo): String {
    val best = video.bestVariant
    val parts = mutableListOf(video.format.name)
    best?.let {
        if (it.qualityLabel.isNotBlank()) parts += it.qualityLabel
        vsDurationText(it.durationSec)?.let { duration -> parts += duration }
    }
    return parts.joinToString(" · ")
}

/** The meta line under a variant row: format · size / duration. */
private fun vsVariantMeta(variant: VsStream): String {
    val parts = mutableListOf(variant.format.name)
    if (variant.fileSizeBytes > 0) parts += formatVsBytes(variant.fileSizeBytes)
    vsDurationText(variant.durationSec)?.let { parts += it }
    return parts.joinToString(" · ")
}

/** "1:12:34" / "12:34" — null when the duration is unknown. */
private fun vsDurationText(durationSec: Long): String? {
    if (durationSec < 0) return null
    val hours = durationSec / 3600
    val minutes = (durationSec % 3600) / 60
    val seconds = durationSec % 60
    return if (hours > 0) {
        "%d:%02d:%02d".format(hours, minutes, seconds)
    } else {
        "%d:%02d".format(minutes, seconds)
    }
}

/** "24 MB" / "1.2 GB" — the editor's short form, local to this sheet. */
private fun formatVsBytes(bytes: Long): String = when {
    bytes >= 1_000_000_000L -> "%.1f GB".format(bytes / 1_000_000_000.0)
    bytes >= 1_000_000L -> "%.0f MB".format(bytes / 1_000_000.0)
    bytes >= 1_000L -> "%.0f KB".format(bytes / 1_000.0)
    else -> "$bytes B"
}

/**
 * The floating Videos chip (Lane F; Lane G4 restyle): bottom-end of
 * the page area, visible only while the current tab has detected
 * videos. One tap opens the picker. Chrome-parity restyle (approved
 * preview): the pill is NEUTRAL, not orange — dark #35363A with a
 * faint white border, light #202124, video icon #8AB4F8. It is the
 * one NeoDM-only element in the browser, kept but restyled.
 */
@Composable
fun VsVideosChip(state: NeoState, modifier: Modifier = Modifier) {
    val c = Neo.colors
    val count = state.vsVideos.size
    if (count == 0) return
    Box(
        modifier.fillMaxWidth().padding(end = 16.dp, bottom = 12.dp),
        contentAlignment = Alignment.BottomEnd,
    ) {
        Row(
            Modifier.height(42.dp).clip(RoundedCornerShape(21.dp))
                .background(if (c.isDark) c.card else Color(0xFF202124))
                .then(
                    if (c.isDark) Modifier.border(
                        1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(21.dp),
                    ) else Modifier,
                )
                .clickable { state.openVsPicker() }
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Ico(NeoIcon.Play, size = 16.dp, tint = Color(0xFF8AB4F8), description = null)
            Text("Videos", color = c.onPanel, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            Text("$count", color = c.onPanel, style = mono(12f, c.onPanel))
        }
    }
}
