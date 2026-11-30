package com.dreamsofts.neodm.downloads.ui

import android.graphics.BitmapFactory
import androidx.compose.ui.res.stringResource
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.dreamsofts.neodm.downloads.PreviewDecision
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import com.dreamsofts.neodm.downloads.R
import androidx.compose.ui.platform.LocalContext

/** Media type for the preview, from the file extension. */
enum class PreviewMediaType {
    IMAGE,
    AUDIO,
    VIDEO,
    ZIP,
    OTHER,
    ;

    companion object {
        fun of(fileName: String): PreviewMediaType {
            return when (fileName.substringAfterLast('.', "").lowercase()) {
                "jpg", "jpeg", "png", "webp", "gif" -> IMAGE
                "mp3", "aac", "flac", "ogg", "wav", "m4a" -> AUDIO
                "mp4", "mkv", "webm", "mov" -> VIDEO
                "zip" -> ZIP
                else -> OTHER
            }
        }
    }
}

/**
 * Preview screen (Phase 3.11, FR-3.11-04/06, contracts §11.4, T078).
 *
 * Media3 image/audio/video, zip contents listing without extracting.
 * The player is built by [playerProvider] (a real ExoPlayer by
 * default; a fake in tests) and released when the screen leaves.
 * Controls are plain Material3 (play/pause + seek slider) over the
 * [Player] interface — no PlayerView inflation, so the controls are
 * unit-testable with a fake player.
 *
 * The [decision] comes from [com.dreamsofts.neodm.downloads.PreviewGate]:
 * VERIFYING/PUBLISHING is blocked with the reason, and the player
 * never opens a `.part` directly (a sequential while-downloading
 * preview plays a prefix snapshot copy). Preview never modifies the
 * file: the player opens it read-only.
 */
@Composable
fun PreviewScreen(
    fileName: String,
    decision: PreviewDecision,
    zipEntries: List<String> = emptyList(),
    /**
     * The prefix snapshot URI for a while-downloading preview: the
     * caller copies the contiguous prefix ([PreviewGate.prefixSnapshot])
     * and passes the copy's URI here. The screen never resolves the
     * `.part` path itself (FR-3.11-06).
     */
    prefixSnapshotUri: Uri? = null,
    playerProvider: ((Uri) -> Player)? = null,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    // The default player is built here (not in the parameter default):
    // a parameter default is not a @Composable context, so it cannot
    // read LocalContext.
    val provider: (Uri) -> Player = playerProvider ?: { uri ->
        ExoPlayer.Builder(context).build().apply {
            setMediaItem(MediaItem.fromUri(uri))
            prepare()
        }
    }
    val type = PreviewMediaType.of(fileName)
    Column(
        modifier = modifier.fillMaxSize().padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(text = fileName, style = MaterialTheme.typography.headlineSmall)
        when (decision) {
            is PreviewDecision.Blocked -> {
                Text(
                    text = decision.reason,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            is PreviewDecision.Allowed -> {
                PreviewBody(type = type, uri = Uri.parse(decision.uri), zipEntries = zipEntries, playerProvider = provider)
            }
            is PreviewDecision.AllowedPrefix -> {
                Text(
                    text = stringResource(R.string.preview_playing_prefix),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                // The snapshot URI comes from the caller (the copy of
                // the contiguous prefix) — never the .part itself.
                if (prefixSnapshotUri != null) {
                    PreviewBody(
                        type = type,
                        uri = prefixSnapshotUri,
                        zipEntries = zipEntries,
                        playerProvider = provider,
                    )
                } else {
                    Text(stringResource(R.string.preview_preparing), style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
}

@Composable
private fun PreviewBody(
    type: PreviewMediaType,
    uri: Uri,
    zipEntries: List<String>,
    playerProvider: (Uri) -> Player,
) {
    when (type) {
        PreviewMediaType.IMAGE -> ImagePreview(uri)
        PreviewMediaType.AUDIO, PreviewMediaType.VIDEO -> PlayerControls(uri, playerProvider)
        PreviewMediaType.ZIP -> {
            Text(
                text = if (zipEntries.isEmpty()) stringResource(R.string.preview_empty_archive) else stringResource(R.string.preview_files_n, zipEntries.size),
                style = MaterialTheme.typography.bodyMedium,
            )
            LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                items(zipEntries) { entry ->
                    Text(text = entry, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
        PreviewMediaType.OTHER -> {
            Text(
                text = stringResource(R.string.preview_no_preview),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ImagePreview(uri: Uri) {
    var bitmap by remember { mutableStateOf<android.graphics.Bitmap?>(null) }
    LaunchedEffect(uri) {
        bitmap = withContext(Dispatchers.IO) {
            runCatching {
                BitmapFactory.decodeFile(uri.path)
            }.getOrNull()
        }
    }
    bitmap?.let {
        Image(
            bitmap = it.asImageBitmap(),
            contentDescription = stringResource(R.string.preview_desc),
            modifier = Modifier.fillMaxWidth(),
        )
    } ?: Text(stringResource(R.string.preview_image_failed), style = MaterialTheme.typography.bodyMedium)
}

@Composable
private fun PlayerControls(uri: Uri, playerProvider: (Uri) -> Player) {
    val context = LocalContext.current
    val player = remember(uri) { playerProvider(uri) }
    DisposableEffect(player) {
        onDispose { player.release() }
    }
    var isPlaying by remember { mutableStateOf(false) }
    var positionMs by remember { mutableLongStateOf(0L) }
    var durationMs by remember { mutableLongStateOf(0L) }
    LaunchedEffect(player) {
        while (true) {
            isPlaying = player.isPlaying
            positionMs = player.currentPosition.coerceAtLeast(0)
            durationMs = player.duration.coerceAtLeast(0)
            delay(500)
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(
            onClick = {
                if (player.isPlaying) player.pause() else player.play()
            },
            modifier = Modifier.semantics { contentDescription = if (isPlaying) "Pause" else "Play" },
        ) { Text(if (isPlaying) "Pause" else "Play") }
    }
    if (durationMs > 0) {
        Slider(
            value = positionMs.toFloat(),
            onValueChange = { player.seekTo(it.toLong()) },
            valueRange = 0f..durationMs.toFloat(),
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = context.getString(R.string.preview_seek) },
        )
        Text(
            text = stringResource(R.string.preview_time_n, positionMs / 1000, durationMs / 1000),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
