package com.dreamsofts.neodm.extractor

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * The extractor flow's screen (Phase 5.3, FR-503/504/511, G-3,
 * T117): the MainActivity host for the quality picker. It owns no
 * state of its own — it renders the [ExtractorViewModel] state:
 * loading, the pick list, the live-record confirmation, an error, or
 * the enqueued result (reported once to [onDone] with the download
 * id, which navigates to the detail screen).
 *
 * The live confirmation (FR-511) is the record-until-stop decision:
 * "Record until stopped" enqueues with `liveRecording = true`;
 * "Cancel" returns to the pick list. The decision is made before
 * the download starts, never mid-download.
 */
@Composable
fun ExtractorScreen(
    viewModel: ExtractorViewModel,
    url: String,
    onDone: (Long) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.state.collectAsState()

    LaunchedEffect(url) {
        viewModel.load(url)
    }
    LaunchedEffect(state) {
        val enqueued = state as? ExtractorViewModel.UiState.Enqueued ?: return@LaunchedEffect
        onDone(enqueued.downloadId)
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .padding(16.dp),
        contentAlignment = Alignment.TopCenter,
    ) {
        when (val current = state) {
            is ExtractorViewModel.UiState.Loading -> Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator()
            }
            is ExtractorViewModel.UiState.Pick -> QualityPicker(
                result = current.result,
                onPickStream = { stream -> viewModel.pickStream(stream, current.result) },
                onPickManifest = { manifest -> viewModel.pickManifest(manifest, current.result) },
                onCancel = onBack,
            )
            is ExtractorViewModel.UiState.LiveConfirm -> {
                // The pick list stays visible under the dialog; the
                // dialog is the decision, not a second screen.
                QualityPicker(
                    result = current.result,
                    onPickStream = { stream -> viewModel.pickStream(stream, current.result) },
                    onPickManifest = { manifest -> viewModel.pickManifest(manifest, current.result) },
                    onCancel = onBack,
                )
                AlertDialog(
                    onDismissRequest = { viewModel.cancelLiveRecord() },
                    title = { Text("Live stream") },
                    text = {
                        Text(
                            "This is a live stream. Record it until you stop it?",
                        )
                    },
                    confirmButton = {
                        TextButton(onClick = { viewModel.confirmLiveRecord() }) {
                            Text("Record until stopped")
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = { viewModel.cancelLiveRecord() }) {
                            Text("Cancel")
                        }
                    },
                )
            }
            is ExtractorViewModel.UiState.Error -> Text(
                text = current.reason,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(top = 32.dp),
            )
            is ExtractorViewModel.UiState.Enqueued -> Unit
        }
    }
}
