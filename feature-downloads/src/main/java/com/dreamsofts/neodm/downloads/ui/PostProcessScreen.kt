package com.dreamsofts.neodm.downloads.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.dreamsofts.neodm.downloads.ArchiveExtractor
import java.io.File
import com.dreamsofts.neodm.downloads.R
import androidx.compose.ui.platform.LocalContext

/**
 * Post-process state (Phase 3.11, FR-3.11-01/02/03, T075).
 *
 * One state machine for the whole screen: verify, extract, and
 * move/rename run as bounded background jobs with progress (the
 * caller runs [ArchiveExtractor.extract] and reports here); a
 * password-protected ZIP asks once, then errors clearly on a wrong
 * password; a corrupt archive errors with the original intact; RAR
 * offers "open with" instead of failing silently.
 */
sealed interface PostProcessState {
    data object Idle : PostProcessState
    data class Working(val extractedBytes: Long, val totalBytes: Long) : PostProcessState
    data class PasswordNeeded(val archivePath: String) : PostProcessState
    data class Done(val extractedFiles: List<String>) : PostProcessState
    data class Failed(val reason: String) : PostProcessState
    data class UnsupportedRar(val archivePath: String) : PostProcessState
}

/** Maps an [ArchiveExtractor] result onto the screen state. */
fun postProcessStateOf(result: com.dreamsofts.neodm.downloads.ExtractResult): PostProcessState =
    when (result) {
        is com.dreamsofts.neodm.downloads.ExtractResult.Success -> PostProcessState.Done(result.extractedFiles)
        is com.dreamsofts.neodm.downloads.ExtractResult.Failure -> PostProcessState.Failed(result.reason)
        is com.dreamsofts.neodm.downloads.ExtractResult.PasswordRequired -> PostProcessState.PasswordNeeded(result.archivePath)
        is com.dreamsofts.neodm.downloads.ExtractResult.Unsupported -> PostProcessState.UnsupportedRar(result.archivePath)
    }

/**
 * Post-process screen (Phase 3.11, FR-3.11-01/02/03, contracts §11.1/11.2/11.3).
 *
 * The caller owns the job (it calls [ArchiveExtractor.extract] and
 * feeds [state]); this screen renders progress, the password prompt,
 * the clear error, and the RAR "open with" action. It never runs
 * extraction itself and never holds a password beyond the one submit.
 */
@Composable
fun PostProcessScreen(
    archiveName: String,
    state: PostProcessState,
    onExtract: () -> Unit,
    onPasswordSubmit: (CharArray) -> Unit,
    onOpenWith: (String) -> Unit,
    onVerifyChecksum: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var password by remember { mutableStateOf("") }
    Column(
        modifier = modifier.fillMaxSize().padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(text = archiveName, style = MaterialTheme.typography.headlineSmall)
        when (state) {
            PostProcessState.Idle -> {
                Button(onClick = onExtract, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.postprocess_extract))
                }
                TextButton(onClick = onVerifyChecksum) { Text(stringResource(R.string.postprocess_verify)) }
            }
            is PostProcessState.Working -> {
                Text(
                    text = stringResource(R.string.postprocess_extracting_n, state.extractedBytes / 1024, state.totalBytes / 1024),
                    style = MaterialTheme.typography.bodyMedium,
                )
                // Phase 3.13 (T089): progress is announced as text —
                // TalkBack reads the percent, not just the bar.
                LinearProgressIndicator(
                    progress = {
                        if (state.totalBytes <= 0) 0f
                        else (state.extractedBytes.toFloat() / state.totalBytes).coerceIn(0f, 1f)
                    },
                    modifier = Modifier.fillMaxWidth().semantics {
                        val percent = if (state.totalBytes <= 0) 0
                        else (state.extractedBytes * 100 / state.totalBytes).toInt().coerceIn(0, 100)
                        contentDescription = context.getString(R.string.postprocess_extracting_desc, percent)
                    },
                )
            }
            is PostProcessState.PasswordNeeded -> {
                Text(
                    text = stringResource(R.string.postprocess_password_needed),
                    style = MaterialTheme.typography.bodyLarge,
                )
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text(stringResource(R.string.postprocess_password_label)) },
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth().semantics { contentDescription = context.getString(R.string.postprocess_password_label) },
                    singleLine = true,
                )
                Button(
                    onClick = { onPasswordSubmit(password.toCharArray()) },
                    enabled = password.isNotEmpty(),
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(stringResource(R.string.postprocess_extract)) }
            }
            is PostProcessState.Done -> {
                Text(
                    text = stringResource(R.string.postprocess_extracted_n, state.extractedFiles.size),
                    style = MaterialTheme.typography.bodyLarge,
                )
            }
            is PostProcessState.Failed -> {
                Text(
                    text = when (state.reason) {
                        ArchiveExtractor.REASON_CORRUPT -> "This archive is corrupt. The original file is untouched."
                        ArchiveExtractor.REASON_WRONG_PASSWORD -> "Wrong password."
                        ArchiveExtractor.REASON_TRAVERSAL -> "This archive contains an unsafe path and was refused."
                        else -> "Extraction failed: ${state.reason}"
                    },
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.error,
                )
                Button(onClick = onExtract, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.postprocess_try_again)) }
            }
            is PostProcessState.UnsupportedRar -> {
                Text(
                    text = stringResource(R.string.postprocess_rar_unsupported),
                    style = MaterialTheme.typography.bodyLarge,
                )
                Button(
                    onClick = { onOpenWith(state.archivePath) },
                    modifier = Modifier.fillMaxWidth().semantics { contentDescription = context.getString(R.string.postprocess_open_with) },
                ) { Text(stringResource(R.string.postprocess_open_with)) }
            }
        }
    }
}

/**
 * Auto-move / rename job (FR-3.11-03): moves a finished file into
 * [targetDir], resolving a collision as `name (1).ext`, `name (2).ext`,
 * … — the same rule the publisher uses. Pure file work, no Room.
 */
object PostProcessJobs {
    fun moveTo(file: File, targetDir: File): File {
        targetDir.mkdirs()
        var out = File(targetDir, file.name)
        var n = 1
        while (out.exists()) {
            val base = file.nameWithoutExtension
            val ext = file.extension.let { if (it.isEmpty()) "" else ".$it" }
            out = File(targetDir, "$base ($n)$ext")
            n++
        }
        return if (file.renameTo(out)) out else file
    }
}
