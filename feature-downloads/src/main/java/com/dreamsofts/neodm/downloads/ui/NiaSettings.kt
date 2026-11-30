package com.dreamsofts.neodm.downloads.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.res.stringResource
import com.dreamsofts.neodm.data.EngineSettings
import com.dreamsofts.neodm.downloads.R
import kotlinx.coroutines.launch

/**
 * Phase 6.0 (T019, FR-600/FR-606): the NIA toggle section of
 * Settings — "Neo Intelligence Algorithm (NIA)", default OFF, takes
 * effect without restart (the engine observes the same Flow live).
 * One explanatory line, no superlative wording (FR-604 — the gate
 * greps for it, quickstart.md §4).
 *
 * Deviation from the task text, owner-delegated: the task names
 * `app/.../ui/settings/NiaSettings.kt`, but the Settings screen
 * lives in `:feature-downloads` and `:app` has no settings UI — a
 * file in `:app` cannot be reached from the settings screen
 * (module direction: `:feature-downloads` cannot import `:app`).
 * This file is the same section in the module that owns Settings;
 * Lane 7B's T072 appends the AI-access section to this same file,
 * as the plan intended.
 */
@Composable
fun NiaSettingsSection(
    settings: EngineSettings,
) {
    val scope = rememberCoroutineScope()
    val niaEnabled by settings.niaEnabled.collectAsState(initial = false)
    SettingsGroup(
        title = stringResource(R.string.settings_nia),
    ) {
        // The DoH group precedent: a single-toggle group repeats the
        // group title as the switch label.
        SwitchRow(
            label = stringResource(R.string.settings_nia),
            checked = niaEnabled,
            onCheckedChange = { scope.launch { settings.setNiaEnabled(it) } },
        )
        Text(
            text = stringResource(R.string.settings_nia_note),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * Phase 7.7 (T072, FR-761, contracts §12.1): the AI-access section
 * of Settings — exactly three toggles (Downloads / Queue / Browser),
 * all default OFF. Only the user, in-app, can change them: there is
 * no MCP path to these settings (the registry exposes no settings
 * tool — asserted by McpPermissionsTest), and the AI can never
 * change its own permissions.
 */
@Composable
fun AiAccessSettingsSection(
    settings: EngineSettings,
) {
    val scope = rememberCoroutineScope()
    val downloads by settings.aiPermDownloads.collectAsState(initial = false)
    val queue by settings.aiPermQueue.collectAsState(initial = false)
    val browser by settings.aiPermBrowser.collectAsState(initial = false)
    SettingsGroup(
        title = stringResource(R.string.settings_ai_access),
    ) {
        SwitchRow(
            label = stringResource(R.string.settings_ai_downloads),
            checked = downloads,
            onCheckedChange = { scope.launch { settings.setAiPermDownloads(it) } },
        )
        SwitchRow(
            label = stringResource(R.string.settings_ai_queue),
            checked = queue,
            onCheckedChange = { scope.launch { settings.setAiPermQueue(it) } },
        )
        SwitchRow(
            label = stringResource(R.string.settings_ai_browser),
            checked = browser,
            onCheckedChange = { scope.launch { settings.setAiPermBrowser(it) } },
        )
        Text(
            text = stringResource(R.string.settings_ai_access_note),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
