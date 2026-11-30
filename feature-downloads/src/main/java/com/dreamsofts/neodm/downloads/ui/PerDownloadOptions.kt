package com.dreamsofts.neodm.downloads.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.dreamsofts.neodm.data.DownloadValidation
import com.dreamsofts.neodm.engine.EnqueueRequest
import com.dreamsofts.neodm.runtime.CredentialRef
import com.dreamsofts.neodm.downloads.R
import androidx.compose.ui.platform.LocalContext

/**
 * Per-download options at add time (Phase 3.6, FR-3.6-08/09/10,
 * contracts §6.4, T054).
 *
 * The request fields (`referrer` / `userAgent` / `cookieRef`) and the
 * engine mapping already exist — Phase 4.2 (FR-411) added them to
 * [EnqueueRequest] and the enqueue mapping, because the browser
 * handoff needs the same columns. This file owns only the add-time UI
 * state + the mapping from it, and the checksum rule (32/40/64-char
 * lowercase hex, shared with [DownloadValidation] — a malformed hash
 * is rejected here, at add time, never at verification).
 *
 * The section is rendered by the add sheet (lane A T013/T014/T016);
 * it is a standalone section so the sheet appends it without
 * restructuring.
 */
data class PerDownloadOptionsState(
    /** Folder override; null = the category folder. */
    val folder: String? = null,
    /** File name override; null = the probed name. */
    val fileName: String? = null,
    /** Category id; null = resolved from the extension. */
    val categoryId: Long? = null,
    /** Queue id; null = Main. */
    val queueId: Long? = null,
    /** Expected checksum (32/40/64 hex); null = none. */
    val expectedHash: String? = null,
    /** Referer header value; null = none. */
    val referrer: String? = null,
    /** User-Agent override; null = default. */
    val userAgent: String? = null,
    /** Cookie credential alias; null = none. Never a value. */
    val cookieAlias: String? = null,
    /**
     * Phase 3.11 (FR-3.11-05, T079): sequential mode — segments fill
     * in order, no work-stealing. Opt-in; the speed cost is stated on
     * the toggle (one line).
     */
    val sequential: Boolean = false,
    /**
     * Phase 3.14 (T095): per-download conflict policy override
     * (RENAME / OVERWRITE / SKIP). Null = the global setting at
     * enqueue time.
     */
    val conflictPolicy: String? = null,
) {
    /**
     * Validation error for the add sheet, or null when the options are
     * acceptable. Only the checksum can fail here (the other fields
     * are free-form); a malformed hash is rejected at add time.
     */
    fun validationError(): String? {
        val hash = expectedHash?.takeIf { it.isNotBlank() } ?: return null
        return if (DownloadValidation.isValidExpectedHash(hash)) null
        else "Checksum must be 32, 40, or 64 lowercase hex characters"
    }

    /** Maps the options onto an [EnqueueRequest] for [url]. */
    fun toEnqueueRequest(url: String): EnqueueRequest = EnqueueRequest(
        url = url,
        fileNameOverride = fileName,
        expectedHash = expectedHash?.takeIf { it.isNotBlank() },
        referrer = referrer?.takeIf { it.isNotBlank() },
        userAgent = userAgent?.takeIf { it.isNotBlank() },
        cookieRef = cookieAlias?.takeIf { it.isNotBlank() }?.let { CredentialRef(it) },
        sequential = sequential,
        conflictPolicy = conflictPolicy,
    )
}

/** Per-download proxy precedence (contracts §6.4): the row wins when set. */
object PerDownloadProxy {
    data class Proxy(val host: String?, val port: Int?)

    /** The row's proxy when both host + port are set, else the global. */
    fun effective(
        rowHost: String?,
        rowPort: Int?,
        globalHost: String?,
        globalPort: Int?,
    ): Proxy = if (rowHost != null && rowPort != null) {
        Proxy(rowHost, rowPort)
    } else {
        Proxy(globalHost, globalPort)
    }
}

@Composable
fun PerDownloadOptionsSection(
    state: PerDownloadOptionsState,
    onStateChange: (PerDownloadOptionsState) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    Column(
        modifier = modifier.fillMaxWidth().padding(horizontal = 4.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(text = stringResource(R.string.options_title), style = MaterialTheme.typography.titleMedium)
        OutlinedTextField(
            value = state.fileName ?: "",
            onValueChange = { onStateChange(state.copy(fileName = it.ifBlank { null })) },
            label = { Text(stringResource(R.string.options_filename_label)) },
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = context.getString(R.string.options_filename_label) },
            singleLine = true,
        )
        OutlinedTextField(
            value = state.folder ?: "",
            onValueChange = { onStateChange(state.copy(folder = it.ifBlank { null })) },
            label = { Text(stringResource(R.string.options_folder_label)) },
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = context.getString(R.string.options_folder_label) },
            singleLine = true,
        )
        OutlinedTextField(
            value = state.expectedHash ?: "",
            onValueChange = { onStateChange(state.copy(expectedHash = it.ifBlank { null })) },
            label = { Text(stringResource(R.string.options_checksum_label)) },
            isError = state.validationError() != null,
            supportingText = state.validationError()?.let { { Text(it) } },
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = context.getString(R.string.options_checksum_desc) },
            singleLine = true,
        )
        OutlinedTextField(
            value = state.referrer ?: "",
            onValueChange = { onStateChange(state.copy(referrer = it.ifBlank { null })) },
            label = { Text(stringResource(R.string.options_referer_label)) },
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = context.getString(R.string.options_referer_label) },
            singleLine = true,
        )
        OutlinedTextField(
            value = state.userAgent ?: "",
            onValueChange = { onStateChange(state.copy(userAgent = it.ifBlank { null })) },
            label = { Text(stringResource(R.string.options_user_agent_label)) },
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = context.getString(R.string.options_user_agent_label) },
            singleLine = true,
        )
        OutlinedTextField(
            value = state.cookieAlias ?: "",
            onValueChange = { onStateChange(state.copy(cookieAlias = it.ifBlank { null })) },
            label = { Text(stringResource(R.string.options_cookie_label)) },
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = context.getString(R.string.options_cookie_label) },
            singleLine = true,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(stringResource(R.string.options_sequential))
            Switch(
                checked = state.sequential,
                onCheckedChange = { onStateChange(state.copy(sequential = it)) },
                modifier = Modifier.semantics { contentDescription = context.getString(R.string.options_sequential_desc) },
            )
        }
        // Phase 3.11 (FR-3.11-05, T079): the one-line speed cost.
        Text(
            text = stringResource(R.string.options_sequential_note),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        // Phase 3.14 (T095): per-download conflict policy — the row
        // carries the choice; Default means the global setting.
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = state.conflictPolicy == null,
                onClick = { onStateChange(state.copy(conflictPolicy = null)) },
                label = { Text(stringResource(R.string.options_conflict_default)) },
            )
            for (policy in listOf("RENAME", "OVERWRITE", "SKIP")) {
                FilterChip(
                    selected = state.conflictPolicy == policy,
                    onClick = {
                        onStateChange(state.copy(conflictPolicy = policy))
                    },
                    label = { Text(policy.lowercase().replaceFirstChar { it.uppercase() }) },
                )
            }
        }
    }
}
