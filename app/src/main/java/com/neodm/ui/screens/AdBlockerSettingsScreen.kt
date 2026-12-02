package com.neodm.ui.screens

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dreamsofts.neodm.browser.adblock.FilterSourceEntity
import com.neodm.ui.components.Group
import com.neodm.ui.components.SectionTitle
import com.neodm.ui.components.SettingRow
import com.neodm.ui.components.ValueChevron
import com.neodm.ui.model.NeoState
import com.neodm.ui.theme.Neo
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Settings → Ad-blocker (spec 025 Batch C, §7 + UX-32/UX-33): the
 * one Compose screen that is the function of 1DM's eight
 * ad-blocker activities (`AdblockerSourceManagementActivity`,
 * `ManualFilterSourceActivity`, `HideElementFilterSourceActivity`,
 * `BadFiltersManagement`, `HostsManagement`, `HostsSourceManagement`,
 * `HostsWhitelistManagement`, `AdblockWhitelistActivity`).
 *
 * Sections: filter lists (each with its verified licence — a
 * copyleft/unverified list asks before it is enabled, because
 * enabling it is the user's own subscription choice), manual rules,
 * tracker list (UX-32 — the manual hosts), whitelist, bad filters,
 * maintenance (UX-33 — update now, delete filter cache, reset to
 * defaults, auto-rebuild hosts, use-hosts-to-block).
 */
@Composable
fun AdBlockerSettingsScreen(state: NeoState, onBack: () -> Unit) {
    val c = Neo.colors
    val controller = state.adBlockController
    SubScaffold("Ad-blocker", onBack) {
        if (controller == null) {
            Text(
                "The ad-blocker is starting…",
                color = c.mute, fontSize = 13.5.sp,
                modifier = Modifier.padding(top = 12.dp),
            )
            return@SubScaffold
        }
        val uiState by controller.uiState.collectAsState()
        var confirmEnable by remember { mutableStateOf<FilterSourceEntity?>(null) }
        var newRule by remember { mutableStateOf("") }
        var newHost by remember { mutableStateOf("") }
        var newWhitelistHost by remember { mutableStateOf("") }
        var newHideDomain by remember { mutableStateOf("") }
        var newHideSelector by remember { mutableStateOf("") }

        SectionTitle("FILTER LISTS")
        Group {
            if (uiState.lists.isEmpty()) {
                Text(
                    "No lists yet — they seed on first start.",
                    color = c.mute, fontSize = 13.5.sp,
                    modifier = Modifier.padding(16.dp),
                )
            }
            for ((index, source) in uiState.lists.withIndex()) {
                val last = index == uiState.lists.lastIndex
                ToggleRow(
                    title = source.name,
                    checked = source.enabled,
                    subtitle = source.licence,
                    divider = !last,
                ) { wanted ->
                    if (wanted && isRestrictedLicence(source.licence)) {
                        confirmEnable = source
                    } else {
                        controller.setListEnabled(source.uuid, wanted)
                    }
                }
            }
        }
        Text(
            "Lists whose licence is copyleft (GPL / CC BY-SA) or unverified ship disabled and are never downloaded — enabling one is your own subscription choice.",
            color = c.mute, fontSize = 12.sp, fontWeight = FontWeight.Normal,
            modifier = Modifier.fillMaxWidth().padding(start = 4.dp, top = 8.dp),
        )

        SectionTitle("MANUAL RULES")
        Group {
            for (filter in uiState.manualFilters.filter { it.kind == "rule" || it.kind == "badfilter" }) {
                SettingRow(
                    title = filter.text,
                    subtitle = if (filter.kind == "badfilter") "Bad filter — disables its twin" else null,
                    onClick = { controller.deleteManualRule(filter.id) },
                ) { ValueChevron("Remove") }
            }
            OutlinedTextField(
                value = newRule,
                onValueChange = { newRule = it },
                label = { Text("Add a rule (e.g. ||ads.example.com^)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(12.dp),
            )
            SettingRow(
                "Add rule", divider = false,
                onClick = {
                    if (newRule.isNotBlank()) {
                        controller.addManualRule(newRule)
                        newRule = ""
                    }
                },
            ) { ValueChevron("Add") }
        }

        // Spec 025 Batch C (§7) + Batch D (§19): the hide-element
        // picker (`HideElementFilterSourceActivity`'s function, OUR
        // Compose). "Pick on page" starts Batch D's on-page picker
        // on the current tab — tap an element to hide it; the
        // confirm dialog adds the rule. The composer below writes
        // a rule directly — site + CSS selector →
        // `domain##selector` — and stores it as a manual rule,
        // where it can be removed.
        SectionTitle("HIDE ELEMENT")
        Group {
            // Pick on page — only when a real page is open (the
            // picker runs on the current tab; on the NTP there is
            // nothing to hide). Starts the picker, then goes back
            // to the browser so the user sees the page + banner.
            if (state.pageUrl != null) {
                SettingRow(
                    "Pick on page", divider = true,
                    onClick = {
                        state.startHideElementPicker()
                        onBack()
                    },
                ) { ValueChevron("Pick") }
            }
            OutlinedTextField(
                value = newHideDomain,
                onValueChange = { newHideDomain = it },
                label = { Text("Site (e.g. example.com)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(12.dp),
            )
            OutlinedTextField(
                value = newHideSelector,
                onValueChange = { newHideSelector = it },
                label = { Text("CSS selector (e.g. .ad-banner)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(12.dp),
            )
            SettingRow(
                "Hide element", divider = false,
                onClick = {
                    if (newHideDomain.isNotBlank() && newHideSelector.isNotBlank()) {
                        controller.addManualRule("${newHideDomain.trim()}##${newHideSelector.trim()}")
                        newHideDomain = ""
                        newHideSelector = ""
                    }
                },
            ) { ValueChevron("Add") }
        }
        Text(
            "Hides the matching element on the site. The rule is added to Manual rules as domain##selector and can be removed there.",
            color = c.mute, fontSize = 12.sp, fontWeight = FontWeight.Normal,
            modifier = Modifier.fillMaxWidth().padding(start = 4.dp, top = 8.dp),
        )

        SectionTitle("TRACKER LIST")
        Group {
            for (filter in uiState.manualFilters.filter { it.kind == "host" }) {
                SettingRow(
                    title = filter.text,
                    onClick = { controller.removeManualHost(filter.text) },
                ) { ValueChevron("Remove") }
            }
            OutlinedTextField(
                value = newHost,
                onValueChange = { newHost = it },
                label = { Text("Add a host to block (e.g. tracker.example.com)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(12.dp),
            )
            SettingRow(
                "Add host", divider = false,
                onClick = {
                    if (newHost.isNotBlank()) {
                        controller.addManualHost(newHost)
                        newHost = ""
                    }
                },
            ) { ValueChevron("Add") }
        }

        SectionTitle("WHITELIST")
        Group {
            for (host in uiState.whitelist) {
                SettingRow(
                    title = host,
                    onClick = { controller.removeWhitelistHost(host) },
                ) { ValueChevron("Remove") }
            }
            OutlinedTextField(
                value = newWhitelistHost,
                onValueChange = { newWhitelistHost = it },
                label = { Text("Add a site to never block (e.g. example.com)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(12.dp),
            )
            SettingRow(
                "Add site", divider = false,
                onClick = {
                    if (newWhitelistHost.isNotBlank()) {
                        controller.addWhitelistHost(newWhitelistHost)
                        newWhitelistHost = ""
                    }
                },
            ) { ValueChevron("Add") }
        }

        if (uiState.badFilters.isNotEmpty()) {
            SectionTitle("BAD FILTERS")
            Group {
                for (bad in uiState.badFilters) {
                    Text(
                        bad,
                        color = c.mute, fontSize = 12.5.sp,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }
            }
            Text(
                "These rules are disabled by their twin — they never block.",
                color = c.mute, fontSize = 12.sp,
                modifier = Modifier.fillMaxWidth().padding(start = 4.dp, top = 8.dp),
            )
        }

        SectionTitle("MAINTENANCE")
        Group {
            SettingRow(
                "Update lists now",
                onClick = { controller.updateListsNow() },
            ) {
                ValueChevron(if (uiState.isUpdating) "Updating…" else "Update")
            }
            if (uiState.lastUpdateFailures.isNotEmpty()) {
                Text(
                    "Failed to update: ${uiState.lastUpdateFailures.joinToString(", ")}",
                    color = c.mute, fontSize = 12.5.sp,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
            if (uiState.lastUpdateAt > 0) {
                Text(
                    "Last updated ${formatTime(uiState.lastUpdateAt)}",
                    color = c.mute, fontSize = 12.5.sp,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
            SettingRow(
                "Delete filter cache",
                onClick = { controller.deleteFilterCache() },
            ) { ValueChevron("Delete") }
            SettingRow(
                "Reset lists to defaults",
                onClick = { controller.resetToDefaults() },
            ) { ValueChevron("Reset") }
            ToggleRow(
                "Auto-rebuild hosts file", uiState.autoRebuildHosts,
                subtitle = "Rebuild hosts.txt from the compiled lists after each update",
            ) { controller.setAutoRebuildHosts(it) }
            ToggleRow(
                "Use hosts to block", uiState.useHostsToBlock, divider = false,
                subtitle = "Bare hostnames block too — off means only full filter rules block",
            ) { controller.setUseHostsToBlock(it) }
        }

        confirmEnable?.let { source ->
            AlertDialog(
                onDismissRequest = { confirmEnable = null },
                title = { Text("Enable “${source.name}”?") },
                text = {
                    Text(
                        "This list's licence is ${source.licence}. " +
                            "It is not shipped by default. Enabling it downloads it " +
                            "from ${source.sourceUrl} — your own subscription choice.",
                    )
                },
                confirmButton = {
                    TextButton(onClick = {
                        controller.setListEnabled(source.uuid, true)
                        confirmEnable = null
                    }) { Text("Enable") }
                },
                dismissButton = {
                    TextButton(onClick = { confirmEnable = null }) { Text("Cancel") }
                },
            )
        }
    }
}

/** True when the licence verdict marks the list as restricted (copyleft or unverified). */
private fun isRestrictedLicence(licence: String): Boolean =
    licence.contains("copyleft", ignoreCase = true) ||
        licence.contains("unverified", ignoreCase = true) ||
        licence.contains("share-alike", ignoreCase = true)

private fun formatTime(epochMs: Long): String =
    SimpleDateFormat("d MMM yyyy, HH:mm", Locale.getDefault()).format(Date(epochMs))
