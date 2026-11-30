package com.dreamsofts.neodm.downloads.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.dreamsofts.neodm.data.HealLogEntity
import com.dreamsofts.neodm.downloads.Diagnostics
import com.dreamsofts.neodm.downloads.R
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.flow.Flow

/**
 * Settings → Diagnostics (Phase 3.9, FR-3.9-06, contracts §9.5, T068a).
 *
 * The latest rebuild state from the Doctor/HealLog, the HealLog
 * summary newest first, and a diagnostics-export action. The debug
 * `SelfHealActivityScreen` is reused as the screen body — passed in
 * as the [body] slot by the `:app` caller, because that screen lives
 * in `:app` and this module cannot import it. The diagnostics screen
 * itself lives under Settings and stays out of the release bottom nav
 * (it is a destination, never a nav item).
 *
 * The export text is built by [Diagnostics.buildExport] (redacted);
 * the caller writes/shares it via [onExport]. The heal-log entries
 * arrive as a flow from the caller (the `:app` host wires
 * `healLogDao.observeRecent(100)`) — this screen never imports a DAO
 * (architecture test, contracts §8.2; gate fix 2026-11-28: the screen
 * used to take the HealLogDao directly).
 */
@Composable
fun DiagnosticsScreen(
    healEntries: Flow<List<HealLogEntity>>,
    appVersion: String,
    onExport: (String) -> Unit,
    body: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val entries by healEntries.collectAsState(initial = emptyList())
    Column(
        modifier = modifier.fillMaxSize().padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = stringResource(R.string.diagnostics_title),
            style = MaterialTheme.typography.headlineSmall,
        )
        Text(
            text = when (val line = Diagnostics.latestRebuildLine(entries)) {
                is com.dreamsofts.neodm.downloads.RebuildLine.Rebuilt ->
                    stringResource(R.string.diagnostics_rebuilt_n, line.restored)
                com.dreamsofts.neodm.downloads.RebuildLine.None ->
                    stringResource(R.string.diagnostics_no_rebuilds)
            },
            style = MaterialTheme.typography.bodyLarge,
        )
        Button(
            onClick = { onExport(Diagnostics.buildExport(appVersion, entries)) },
            modifier = Modifier.fillMaxWidth().semantics {
                contentDescription = context.getString(R.string.diagnostics_export)
            },
        ) { Text(stringResource(R.string.diagnostics_export)) }
        body()
    }
}
