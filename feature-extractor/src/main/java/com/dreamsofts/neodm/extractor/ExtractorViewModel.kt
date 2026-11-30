package com.dreamsofts.neodm.extractor

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.dreamsofts.neodm.automation.DownloadCommands
import com.dreamsofts.neodm.data.SourceType
import com.dreamsofts.neodm.engine.EnqueueRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * The extractor flow's ViewModel (Phase 5.3, FR-503/504/511, G-3,
 * T117): a plain `ViewModel`, constructed by MainActivity through a
 * factory with the Hilt-injected [Extractor] + [DownloadCommands] —
 * the `:feature-extractor` module takes no Hilt plugin, the same
 * pattern as the downloads screens' factories.
 *
 * Flow: `load(url)` → the extractor lists the formats → the picker
 * shows them → a pick resolves the manifest to segments → the
 * request is enqueued through [DownloadCommands] (the UI's single
 * write path — the ViewModel never touches the engine or Room).
 *
 * Live (FR-511): a resolved manifest with `isLive` does NOT enqueue
 * immediately — the state becomes [UiState.LiveConfirm] and the
 * screen asks "Record until stopped?" The pick is the decision, made
 * before the download starts; confirming enqueues with
 * `liveRecording = true`, cancelling returns to the pick list.
 * Continuous re-extraction (new segments as a live playlist grows)
 * rides the 5.5 refresh mechanism — this chunk records the listed
 * window (see `logs/compile-5-3.md`).
 */
class ExtractorViewModel(
    private val extractor: Extractor,
    private val commands: DownloadCommands,
) : ViewModel() {

    sealed interface UiState {
        data object Loading : UiState
        data class Pick(val result: ExtractResult.Success) : UiState
        data class LiveConfirm(
            val result: ExtractResult.Success,
            val manifest: Manifest,
            val parsed: ParsedManifest,
            val bandwidthBps: Long?,
        ) : UiState
        data class Error(val reason: String) : UiState
        data class Enqueued(val downloadId: Long) : UiState
    }

    private val _state = MutableStateFlow<UiState>(UiState.Loading)
    val state: StateFlow<UiState> = _state.asStateFlow()

    /** Loads the formats for [url] (fetching happens on IO). */
    fun load(url: String, context: ExtractContext = ExtractContext()) {
        viewModelScope.launch(Dispatchers.IO) {
            _state.value = UiState.Loading
            _state.value = when (val result = extractor.extract(url, context)) {
                is ExtractResult.Success -> UiState.Pick(result)
                is ExtractResult.NotSupported -> UiState.Error(result.reason)
                is ExtractResult.Error -> UiState.Error(result.reason)
            }
        }
    }

    /**
     * Picks a manifest row (an HLS media playlist, or the DASH MPD):
     * resolves it to segments, then enqueues — or asks about live
     * recording when the manifest is live.
     */
    fun pickManifest(
        manifest: Manifest,
        result: ExtractResult.Success,
        context: ExtractContext = ExtractContext(),
    ) {
        resolveAndEnqueue(manifest, result, representationId = null, bandwidthBps = null, context)
    }

    /**
     * Picks a stream row: a MANIFEST stream is its variant playlist
     * (HLS); a VIDEO_ONLY / AUDIO_ONLY stream with a representation id
     * is a DASH representation (resolved through the MPD); a
     * PROGRESSIVE stream is a plain file (a normal download, not a
     * playlist).
     */
    fun pickStream(
        stream: Stream,
        result: ExtractResult.Success,
        context: ExtractContext = ExtractContext(),
    ) {
        when (stream.kind) {
            StreamKind.MANIFEST -> resolveAndEnqueue(
                Manifest(stream.url, ManifestKind.HLS),
                result,
                representationId = null,
                bandwidthBps = stream.bandwidthBps,
                context,
            )
            StreamKind.VIDEO_ONLY, StreamKind.AUDIO_ONLY -> {
                val manifest = result.manifests.firstOrNull { it.kind == ManifestKind.DASH }
                if (manifest == null) {
                    _state.value = UiState.Error("no DASH manifest for this quality")
                    return
                }
                resolveAndEnqueue(
                    manifest,
                    result,
                    representationId = stream.representationId,
                    bandwidthBps = stream.bandwidthBps,
                    context,
                )
            }
            StreamKind.PROGRESSIVE -> viewModelScope.launch(Dispatchers.IO) {
                val id = commands.add(
                    EnqueueRequest(
                        url = stream.url,
                        fileNameOverride = result.title,
                        sourceType = SourceType.EXTRACTOR,
                        referrer = context.referrer,
                        userAgent = context.userAgent,
                    ),
                )
                _state.value = UiState.Enqueued(id)
            }
        }
    }

    /** Confirms a live recording: enqueues the listed window with the flag. */
    fun confirmLiveRecord() {
        val confirm = _state.value as? UiState.LiveConfirm ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val id = commands.add(
                MediaFlow.buildPlaylistRequest(
                    result = confirm.result,
                    manifest = confirm.manifest,
                    segments = confirm.parsed.segments,
                    estimatedTotalBytes = estimateTotalBytes(
                        confirm.bandwidthBps,
                        confirm.parsed.totalDurationMs,
                    ),
                    liveRecording = true,
                ),
            )
            _state.value = UiState.Enqueued(id)
        }
    }

    /** Cancels a live recording: back to the pick list. */
    fun cancelLiveRecord() {
        val confirm = _state.value as? UiState.LiveConfirm ?: return
        _state.value = UiState.Pick(confirm.result)
    }

    private fun resolveAndEnqueue(
        manifest: Manifest,
        result: ExtractResult.Success,
        representationId: String?,
        bandwidthBps: Long?,
        context: ExtractContext,
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            when (val parsed = extractor.extractSegments(manifest, context, representationId)) {
                is ParseResult.Err -> _state.value = UiState.Error(parsed.reason)
                is ParseResult.Ok -> {
                    if (parsed.value.isLive) {
                        _state.value = UiState.LiveConfirm(
                            result = result,
                            manifest = manifest,
                            parsed = parsed.value,
                            bandwidthBps = bandwidthBps,
                        )
                    } else {
                        val id = commands.add(
                            MediaFlow.buildPlaylistRequest(
                                result = result,
                                manifest = manifest,
                                segments = parsed.value.segments,
                                estimatedTotalBytes = estimateTotalBytes(
                                    bandwidthBps,
                                    parsed.value.totalDurationMs,
                                ),
                                liveRecording = false,
                            ),
                        )
                        _state.value = UiState.Enqueued(id)
                    }
                }
            }
        }
    }

    /**
     * The preflight estimate only (G-8): variant bandwidth × total
     * duration, in bytes. Null when either is unknown — the engine
     * then uses the 512 MiB floor. Never shown as a total.
     */
    internal fun estimateTotalBytes(bandwidthBps: Long?, totalDurationMs: Long?): Long? {
        if (bandwidthBps == null || totalDurationMs == null) return null
        return bandwidthBps * totalDurationMs / 8_000
    }
}

/** The MainActivity factory for [ExtractorViewModel] (no Hilt plugin in this module). */
class ExtractorViewModelFactory(
    private val extractor: Extractor,
    private val commands: DownloadCommands,
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T =
        ExtractorViewModel(extractor, commands) as T
}
