package com.dreamsofts.neodm.downloads.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.dreamsofts.neodm.data.EngineSettings
import com.dreamsofts.neodm.downloads.SettingsRates
import kotlinx.coroutines.launch
import com.dreamsofts.neodm.downloads.R
import androidx.compose.ui.platform.LocalContext

/**
 * Settings labels (Phase 3.6, FR-3.6-04, contracts §6.1): minimal
 * professional English, no extra labels, no long explanations. The
 * copy rule is verified by review in
 * `specs/009-phase-3-ui/logs/settings-copy-review.md` (T049) and by
 * [com.dreamsofts.neodm.downloads.SettingsTest].
 */
/**
 * Settings screen (Phase 3.6, FR-3.6-01/02/03, contracts §6.1).
 *
 * Every 2.5/2.10/2.11 hook surfaced, all writes through
 * [EngineSettings] setters; the engine reacts live (it observes the
 * same Flows). State is collected from the settings Flows, so the
 * screen never holds a stale copy.
 *
 * Proxy kind (FR-3.6-02, spec 008 T056 gap): HTTP/SOCKS selector,
 * default HTTP; an incomplete config (host without port, or neither)
 * means no proxy — the engine enforces the all-or-nothing rule at
 * enqueue, and this screen never writes a half-configured proxy.
 */
@Composable
fun SettingsScreen(
    settings: EngineSettings,
    modifier: Modifier = Modifier,
    // Phase 7.5 (T065): "Connect to Muse" row — this screen cannot
    // see :mcp (module direction), so MainActivity passes the
    // connected state down and the row navigates up.
    museConnected: Boolean = false,
    museClientName: String? = null,
    onMuseConnectClick: () -> Unit = {},
    // Phase 7.8 (T074): the audit-log screen.
    onAuditLogClick: () -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val globalCap by settings.globalSpeedLimitBps.collectAsState(initial = null)
    val fullSpeedAway by settings.fullSpeedWhenAway.collectAsState(initial = false)
    val proxyHost by settings.proxyHost.collectAsState(initial = null)
    val proxyPort by settings.proxyPort.collectAsState(initial = null)
    val proxyType by settings.proxyType.collectAsState(initial = null)
    val proxyCredentialRef by settings.proxyCredentialRef.collectAsState(initial = null)
    val wifiOnly by settings.wifiOnlyGlobal.collectAsState(initial = false)
    val allowMetered by settings.allowMeteredGlobal.collectAsState(initial = false)
    val chargingOnly by settings.chargingOnlyDownloads.collectAsState(initial = false)
    val manyConnections by settings.manyConnections.collectAsState(initial = false)
    val themeMode by settings.themeMode.collectAsState(initial = null)
    val appLockEnabled by settings.appLockEnabled.collectAsState(initial = false)
    val hideFilenames by settings.hideFilenamesOnLockscreen.collectAsState(initial = false)
    val profilesEnabled by settings.bandwidthProfilesEnabled.collectAsState(initial = false)
    val nightCap by settings.nightSpeedLimitBps.collectAsState(initial = null)
    val nightStart by settings.nightStartHour.collectAsState(initial = 0)
    val nightEnd by settings.nightEndHour.collectAsState(initial = 6)
    val dohEnabled by settings.dohEnabled.collectAsState(initial = false)
    val dohEndpoint by settings.dohEndpoint.collectAsState(initial = null)

    var capText by remember(globalCap) {
        mutableStateOf(globalCap?.let { (it / 1024).toString() } ?: "")
    }
    var hostText by remember(proxyHost) { mutableStateOf(proxyHost ?: "") }
    var portText by remember(proxyPort) { mutableStateOf(proxyPort?.toString() ?: "") }
    var credentialText by remember(proxyCredentialRef) {
        mutableStateOf(proxyCredentialRef ?: "")
    }
    var nightCapText by remember(nightCap) {
        mutableStateOf(nightCap?.let { (it / 1024).toString() } ?: "")
    }
    var dohEndpointText by remember(dohEndpoint) { mutableStateOf(dohEndpoint ?: "") }

    LazyColumn(
        modifier = modifier.fillMaxSize().padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item {
            // Phase 3.13 (T086): the theme choice — applies without a
            // restart (MainActivity passes the setting into NeoDMTheme).
            SettingsGroup(title = stringResource(R.string.settings_theme)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for ((label, mode) in listOf(
                        "Auto" to null,
                        "Light" to "light",
                        "Dark" to "dark",
                        "AMOLED" to "amoled",
                        "Material You" to "material_you",
                    )) {
                        FilterChip(
                            selected = themeMode == mode,
                            onClick = { scope.launch { settings.setThemeMode(mode) } },
                            label = { Text(label) },
                        )
                    }
                }
            }
        }
        item {
            SettingsGroup(title = stringResource(R.string.settings_speed_limit)) {
                OutlinedTextField(
                    value = capText,
                    onValueChange = { value ->
                        capText = value
                        val kib = value.toLongOrNull()
                        scope.launch {
                            settings.setGlobalSpeedLimitBps(
                                kib?.let { it * 1024 },
                            )
                        }
                    },
                    label = { Text(stringResource(R.string.settings_speed_hint)) },
                    modifier = Modifier.fillMaxWidth().semantics {
                        contentDescription = context.getString(R.string.settings_speed_limit)
                    },
                    singleLine = true,
                )
                val effective = SettingsRates.effectiveRate(null, globalCap)
                Text(
                    text = if (effective == null) "Unlimited" else "Limit: ${effective / 1024} KiB/s",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                SwitchRow(
                    label = stringResource(R.string.settings_full_speed_when_away),
                    checked = fullSpeedAway,
                    onCheckedChange = { scope.launch { settings.setFullSpeedWhenAway(it) } },
                )
                // Phase 3.7 (T057, FR-3.7-03): the honest line — the
                // bypass takes effect 1 minute after the user steps
                // away (screen off, or 1 minute without interaction),
                // not instantly; caps apply again when they return.
                Text(
                    text = stringResource(R.string.settings_away_note),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        item {
            SettingsGroup(title = stringResource(R.string.settings_proxy)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = (proxyType ?: "HTTP") == "HTTP",
                        onClick = { scope.launch { settings.setProxyType("HTTP") } },
                        label = { Text(stringResource(R.string.settings_proxy_http)) },
                    )
                    FilterChip(
                        selected = proxyType == "SOCKS",
                        onClick = { scope.launch { settings.setProxyType("SOCKS") } },
                        label = { Text(stringResource(R.string.settings_proxy_socks)) },
                    )
                }
                OutlinedTextField(
                    value = hostText,
                    onValueChange = { value ->
                        hostText = value
                        scope.launch { settings.setProxyHost(value.ifBlank { null }) }
                    },
                    label = { Text(stringResource(R.string.settings_proxy_host)) },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                )
                OutlinedTextField(
                    value = portText,
                    onValueChange = { value ->
                        portText = value
                        scope.launch { settings.setProxyPort(value.toIntOrNull()) }
                    },
                    label = { Text(stringResource(R.string.settings_proxy_port)) },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                )
                OutlinedTextField(
                    value = credentialText,
                    onValueChange = { value ->
                        credentialText = value
                        scope.launch {
                            settings.setProxyCredentialRef(value.ifBlank { null })
                        }
                    },
                    label = { Text(stringResource(R.string.settings_credential_ref)) },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                )
            }
        }
        item {
            SettingsGroup(title = "Network") {
                SwitchRow(
                    label = stringResource(R.string.settings_wifi_only),
                    checked = wifiOnly,
                    onCheckedChange = { scope.launch { settings.setWifiOnlyGlobal(it) } },
                )
                SwitchRow(
                    label = stringResource(R.string.settings_allow_metered),
                    checked = allowMetered,
                    onCheckedChange = { scope.launch { settings.setAllowMeteredGlobal(it) } },
                )
                SwitchRow(
                    label = stringResource(R.string.settings_charging_only),
                    checked = chargingOnly,
                    onCheckedChange = { scope.launch { settings.setChargingOnlyDownloads(it) } },
                )
                SwitchRow(
                    label = stringResource(R.string.settings_many_connections),
                    checked = manyConnections,
                    onCheckedChange = { scope.launch { settings.setManyConnections(it) } },
                )
            }
        }
        item {
            // Phase 3.14 (T105): day/night bandwidth profiles — the
            // night cap applies 00:00–06:00 by default (the window is
            // editable); off means the day cap all day.
            SettingsGroup(title = stringResource(R.string.settings_bandwidth_profiles)) {
                SwitchRow(
                    label = stringResource(R.string.settings_bandwidth_profiles),
                    checked = profilesEnabled,
                    onCheckedChange = { scope.launch { settings.setBandwidthProfilesEnabled(it) } },
                )
                OutlinedTextField(
                    value = nightCapText,
                    onValueChange = { value ->
                        nightCapText = value
                        val kib = value.toLongOrNull()
                        scope.launch {
                            settings.setNightSpeedLimitBps(kib?.let { it * 1024 })
                        }
                    },
                    label = { Text(stringResource(R.string.settings_night_cap)) },
                    modifier = Modifier.fillMaxWidth().semantics {
                        contentDescription = context.getString(R.string.settings_night_cap)
                    },
                    singleLine = true,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = nightStart.toString(),
                        onValueChange = { value ->
                            value.toIntOrNull()?.takeIf { it in 0..23 }?.let { hour ->
                                scope.launch { settings.setNightStartHour(hour) }
                            }
                        },
                        label = { Text(stringResource(R.string.settings_night_window)) },
                        modifier = Modifier.weight(1f).semantics {
                            contentDescription = "Night starts at hour"
                        },
                        singleLine = true,
                    )
                    OutlinedTextField(
                        value = nightEnd.toString(),
                        onValueChange = { value ->
                            value.toIntOrNull()?.takeIf { it in 0..23 }?.let { hour ->
                                scope.launch { settings.setNightEndHour(hour) }
                            }
                        },
                        label = { Text(stringResource(R.string.settings_night_window)) },
                        modifier = Modifier.weight(1f).semantics {
                            contentDescription = "Night ends at hour"
                        },
                        singleLine = true,
                    )
                }
            }
        }
        item {
            // Phase 3.14 (T105): DNS-over-HTTPS — the resolver the
            // download client uses when enabled; off means system DNS.
            SettingsGroup(title = stringResource(R.string.settings_doh)) {
                SwitchRow(
                    label = stringResource(R.string.settings_doh),
                    checked = dohEnabled,
                    onCheckedChange = { scope.launch { settings.setDohEnabled(it) } },
                )
                OutlinedTextField(
                    value = dohEndpointText,
                    onValueChange = { value ->
                        dohEndpointText = value
                        scope.launch {
                            settings.setDohEndpoint(value.ifBlank { null })
                        }
                    },
                    label = { Text(stringResource(R.string.settings_doh_endpoint)) },
                    modifier = Modifier.fillMaxWidth().semantics {
                        contentDescription = context.getString(R.string.settings_doh_endpoint)
                    },
                    singleLine = true,
                )
            }
        }
        item {
            // Phase 3.13 (T092): the app lock (opt-in, biometric /
            // device credential) + the lock-screen filename toggle.
            SettingsGroup(title = stringResource(R.string.settings_privacy)) {
                SwitchRow(
                    label = stringResource(R.string.settings_app_lock),
                    checked = appLockEnabled,
                    onCheckedChange = { scope.launch { settings.setAppLockEnabled(it) } },
                )
                SwitchRow(
                    label = stringResource(R.string.settings_hide_filenames),
                    checked = hideFilenames,
                    onCheckedChange = { scope.launch { settings.setHideFilenamesOnLockscreen(it) } },
                )
            }
        }
        item {
            // Phase 6.0 (T019): the NIA toggle — its own section file
            // (NiaSettings.kt) so Lane 7B's T072 appends the AI-access
            // section to the same file.
            NiaSettingsSection(settings = settings)
        }
        item {
            // Phase 7.7 (T072): the AI-access toggles.
            AiAccessSettingsSection(settings = settings)
        }
        item {
            // Phase 7.5 (T065): "Connect to Muse" — pairing lives on
            // its own screen (MuseConnectScreen in :app); this row is
            // the entry point and shows the connected client, if any.
            SettingsGroup(title = stringResource(R.string.settings_muse_connect)) {
                Row(
                    modifier = Modifier.fillMaxWidth()
                        .clickable { onMuseConnectClick() }
                        .semantics { contentDescription = context.getString(R.string.settings_muse_connect) },
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column {
                        Text(
                            text = stringResource(R.string.settings_muse_connect),
                            style = MaterialTheme.typography.bodyLarge,
                        )
                        Text(
                            text = if (museConnected && museClientName != null) {
                                context.getString(R.string.settings_muse_connected_name, museClientName)
                            } else {
                                stringResource(R.string.settings_muse_not_connected)
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Icon(
                        imageVector = Icons.Filled.KeyboardArrowRight,
                        contentDescription = null,
                    )
                }
            }
        }
        item {
            // Phase 7.8 (T074): the audit log — every AI action,
            // newest first; the screen carries the privacy note.
            SettingsGroup(title = stringResource(R.string.settings_audit_log)) {
                Row(
                    modifier = Modifier.fillMaxWidth()
                        .clickable { onAuditLogClick() }
                        .semantics { contentDescription = context.getString(R.string.settings_audit_log) },
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column {
                        Text(
                            text = stringResource(R.string.settings_audit_log),
                            style = MaterialTheme.typography.bodyLarge,
                        )
                        Text(
                            text = stringResource(R.string.settings_audit_log_note),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Icon(
                        imageVector = Icons.Filled.KeyboardArrowRight,
                        contentDescription = null,
                    )
                }
            }
        }
    }
}

/**
 * Shared by the sections in this package (NiaSettings.kt): widened
 * from private in Phase 6.0 (T019) so the NIA section file can use
 * the same group/row as the rest of Settings.
 */
@Composable
internal fun SettingsGroup(
    title: String,
    content: @Composable () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(text = title, style = MaterialTheme.typography.titleMedium)
            content()
        }
    }
}

@Composable
internal fun SwitchRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text = label, style = MaterialTheme.typography.bodyLarge)
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.semantics { contentDescription = label },
        )
    }
}
