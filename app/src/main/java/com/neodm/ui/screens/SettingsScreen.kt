package com.neodm.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dreamsofts.neodm.BuildConfig
import com.dreamsofts.neodm.neo.GestureEdge
import com.dreamsofts.neodm.neo.downloadFolderPath
import com.dreamsofts.neodm.neo.formatSpeedLimitBps
import com.dreamsofts.neodm.neo.isValidGestureHeightInput
import com.dreamsofts.neodm.neo.isValidSpeedLimitInput
import com.dreamsofts.neodm.neo.parseGestureHeightDp
import com.dreamsofts.neodm.neo.parseSpeedLimitKiBps
import com.neodm.ui.components.*
import com.neodm.ui.model.NeoState
import com.neodm.ui.model.SubPage
import com.neodm.ui.theme.Neo
import com.neodm.ui.theme.ThemeMode

/** Connect the rows to the app's screens through [onItemClick].
 *
 * Real values arrive through the optional params, all driven by
 * [com.dreamsofts.neodm.neo.collectNeoSettingsSync] (see
 * NeoSettingsSync.kt): [connectionsPerFile] is the real per-file
 * count from the device tier, [speedLimitBps]/[speedLimitKnown] the
 * real global cap (null = Off, unknown until loaded), [healthSummary]
 * the real HealthBus summary. The dialogs write through
 * [onManyConnectionsChange] / [onSpeedLimitChange] (the coordinator
 * calls EngineSettings.setManyConnections /
 * setGlobalSpeedLimitBps). All params default to "unknown" so the
 * preview still compiles; the coordinator must pass the real ones.
 */
@Composable
fun SettingsScreen(
    state: NeoState,
    modifier: Modifier = Modifier,
    onItemClick: (String) -> Unit = {},
    connectionsPerFile: Int? = null,
    connectionsCeiling: Int? = null,
    deviceTierName: String? = null,
    manyConnections: Boolean = false,
    onManyConnectionsChange: ((Boolean) -> Unit)? = null,
    speedLimitBps: Long? = null,
    speedLimitKnown: Boolean = false,
    onSpeedLimitChange: ((Long?) -> Unit)? = null,
    healthSummary: String? = null,
) {
    val c = Neo.colors
    var showConnectionsDialog by remember { mutableStateOf(false) }
    var showSpeedDialog by remember { mutableStateOf(false) }
    // Spec 015 (§4): the search-engine picker dialog.
    var showSearchEngineDialog by remember { mutableStateOf(false) }
    var showHomepageDialog by remember { mutableStateOf(false) }
    var showTextSizeDialog by remember { mutableStateOf(false) }
    // Spec 025 UX-11: the gesture-height dialog — which edge it edits (null = closed).
    var gestureHeightEdge by remember { mutableStateOf<GestureEdge?>(null) }
    // The real publish folder (MediaStore Downloads, relative path
    // "Download/"): the public Downloads directory.
    val folderPath = remember { downloadFolderPath() }

    // Sim run 2 (S12 layout nit): the bottom padding clears the
    // BottomBar (71 dp + the centred Downloads button, which rises
    // 12 dp above the bar) — 92 dp is the clearance the snackbars
    // in NeoDmApp use for the same bar — so the last rows can be
    // scrolled fully above the bar instead of sitting under it,
    // untappable in the covered region. (It does not fix the S12
    // tap itself: that row was never scrolled into view — the flow
    // fix. This only guarantees the scroll-end state clears the bar.)
    Column(
        modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(start = 20.dp, end = 20.dp, top = 14.dp, bottom = 92.dp),
    ) {
        ScreenTitle("Settings", Modifier.padding(top = 2.dp, bottom = 20.dp))

        ExclusiveCard(
            title = "Mobile data",
            body = "Daily cap, warnings and roaming rules for downloads on mobile data.",
            footer = if (state.pauseOnMobile) "Wi‑Fi only" else "Mobile data allowed",
            onClick = { state.subPage = SubPage.MobileData },
        ) {
            NeoSwitch(
                !state.pauseOnMobile,
                Modifier.clip(CircleShape).clickable { state.flipPauseOnMobile(!state.pauseOnMobile) },
            )
        }

        SectionTitle("DOWNLOADS")
        Group {
            // Real per-file count from the device tier (LOW 4, MID/HIGH
            // 8); the dialog shows the derivation and the one real knob
            // (Many connections, which raises the ceiling).
            SettingRow(
                "Connections per file", NeoIcon.Bolt,
                onClick = { showConnectionsDialog = true },
            ) { ValueChevron(connectionsPerFile?.toString() ?: "—") }
            // Real global cap (null = Off); the dialog writes it back.
            SettingRow(
                "Speed limit", NeoIcon.Gauge,
                onClick = { showSpeedDialog = true },
            ) {
                ValueChevron(if (!speedLimitKnown) "—" else formatSpeedLimitBps(speedLimitBps))
            }
            // B17 (CP-BRW-3, P2-BRW-4): the label names the rule —
            // the old "Pause on mobile data" never said "Wi-Fi
            // only", so the rule was discoverable only from a row's
            // "Waiting for Wi-Fi" text. The flip confirms what
            // happened to the rows (see flipPauseOnMobile).
            ToggleRow("Wi-Fi only", state.pauseOnMobile, NeoIcon.Wifi, "Downloads wait on mobile data") {
                state.flipPauseOnMobile(it)
            }
            // Spec 025 G2 (§11): the smart-download resume, the
            // clipboard capture, and the battery-saver pause.
            ToggleRow("Resume after reboot", state.smartDownload, NeoIcon.Refresh, "Interrupted downloads resume automatically") {
                state.applySmartDownload(it)
            }
            ToggleRow("Clipboard capture", state.clipboardCapture, NeoIcon.Clip, "Offer a download when you copy a link") {
                state.applyClipboardCapture(it)
            }
            ToggleRow("Pause on battery saver", state.pauseOnBatterySaver, NeoIcon.Battery, "Downloads pause when power saving turns on") {
                state.applyPauseOnBatterySaver(it)
            }
            // Spec 025 §4/§9 (gap fix 2026-12-03, Gap 14): the
            // blocked-download notice — off means a blocked download
            // stays silent (1DM's m9176(2) gate).
            ToggleRow("Blocked download notice", state.showBlockedDownloadNotice, NeoIcon.Shield) {
                state.showBlockedDownloadNotice = it
            }
            LinkRow("Queues & schedule", NeoIcon.Clock, onItemClick = onItemClick)
            LinkRow(
                "Download folder", NeoIcon.Folder, "Downloads", subtitle = folderPath,
                divider = false, onItemClick = onItemClick,
            )
        }

        SectionTitle("BROWSER")
        Group {
            // Spec 021 (B-04): the default browser — the row shows
            // whether NeoDM is the default and opens the system
            // picker (RoleManager request, or the default-apps page).
            SettingRow(
                "Default browser", NeoIcon.Globe,
                onClick = { state.requestDefaultBrowser() },
            ) {
                ValueChevron(
                    when (state.isDefaultBrowser) {
                        true -> "NeoDM is your default browser"
                        false -> "Not set as default"
                        null -> "—"
                    },
                )
            }
            // Spec 015 (§4): the search engine (Chrome's choice) —
            // the omnibox + voice search use it. Persisted in the
            // browser prefs store (the host's onSearchEngineChange).
            SettingRow(
                "Search engine", NeoIcon.Search,
                onClick = { showSearchEngineDialog = true },
            ) {
                ValueChevron(
                    state.searchEngineOptions.firstOrNull { it.first == state.searchEngineId }?.second
                        ?: state.searchEngineId,
                )
            }
            ToggleRow("Ad & tracker blocker", state.adBlock, NeoIcon.Shield) { state.applyAdBlock(it) }
            // Spec 025 Batch C (§7): the ad-blocker screen — lists,
            // manual rules/hosts, whitelist, bad filters, maintenance
            // (UX-32 tracker list editor, UX-33 maintenance actions).
            SettingRow(
                "Ad-blocker", NeoIcon.Shield,
                onClick = { state.subPage = SubPage.AdBlocker },
            ) { ValueChevron(null) }
            ToggleRow("HTTPS-only mode", state.httpsOnly, NeoIcon.Lock) { state.httpsOnly = it }
            // Spec 021 (B-06): the missing Browser rows, each wired.
            // Homepage — the Home button's page (the New Tab page, or
            // a custom URL); Data saver / DNT / GPC send their headers
            // on every request; Safe Browsing is the WebView check;
            // Text size is the global default (per-site values win).
            SettingRow(
                "Homepage", NeoIcon.Home,
                onClick = { showHomepageDialog = true },
            ) {
                ValueChevron(state.homepageUrl ?: "New Tab page")
            }
            SettingRow(
                "Text size", NeoIcon.Sliders,
                onClick = { showTextSizeDialog = true },
            ) {
                ValueChevron("${state.textScale + 50}%")
            }
            ToggleRow("Data saver", state.dataSaver, NeoIcon.Bolt) { state.applyDataSaver(it) }
            ToggleRow("Do Not Track", state.dntEnabled, NeoIcon.Eye) { state.applyDnt(it) }
            ToggleRow("Global Privacy Control", state.gpcEnabled, NeoIcon.Shield) { state.applyGpc(it) }
            ToggleRow("Safe Browsing", state.safeBrowsing, NeoIcon.Lock) { state.applySafeBrowsing(it) }
            // Spec 025 H (§12): restore open tabs on startup (1DM's restoreLostTabs) — default ON.
            ToggleRow("Restore tabs", state.restoreTabsOnStartup, NeoIcon.Refresh) { state.applyRestoreTabsOnStartup(it) }
            // Spec 022 (B-06): search suggestions — OFF by default, so
            // a keystroke never leaves the device unless opted in.
            ToggleRow("Search suggestions", state.searchSuggestEnabled, NeoIcon.Search) { state.applySearchSuggest(it) }
            // Spec 021 (B-05): the global site-permissions list — every
            // site with a stored grant, editable per site. (The
            // per-site grants are still managed in the browser's
            // site-info sheet too.)
            SettingRow(
                "Site permissions", NeoIcon.Ghost, divider = false,
                onClick = { state.sitePermissionsOpen = true },
            ) { ValueChevron(null) }
        }

        SectionTitle("APPEARANCE")
        Group {
            SettingRow("Theme", NeoIcon.Moon) {
                Segmented(ThemeMode.values().toList(), state.themeMode, { it.name }) { state.themeMode = it }
            }
            ToggleRow("Lite mode", state.liteMode, NeoIcon.Leaf, "Fewer animations", divider = false) {
                state.liteMode = it
            }
        }

        SectionTitle("RELIABILITY")
        Group {
            LinkRow("Keep downloads running", NeoIcon.Battery, onItemClick = onItemClick)
            LinkRow(
                "Self-heal activity", NeoIcon.Heart,
                // Real HealthBus summary; never a guessed "All modules
                // healthy" — "Health not loaded yet" until it arrives.
                subtitle = healthSummary ?: "Health not loaded yet",
                onItemClick = onItemClick,
            )
            // Beta: About used to be only a footer line. It now has a
            // screen (version, developer, honest notes) — no links to
            // pages that do not exist yet.
            SettingRow("About NeoDM", NeoIcon.Globe, onClick = { state.subPage = SubPage.About }) {
                ValueChevron(BuildConfig.VERSION_NAME)
            }
            // Spec 017 (§2): the Debug logs screen — the single place
            // for debugging (copy / save / clear + level and tag filters).
            SettingRow("Debug logs", NeoIcon.Terminal, divider = false, onClick = { state.subPage = SubPage.DebugLogs }) {
                ValueChevron(null)
            }
        }

        SectionTitle("ADVANCED")
        Group {
            // Spec 025 UX-11: the navigation-gesture override (1DM's
            // per-edge dialog, as Settings rows). A top-to-bottom
            // swipe from the left edge goes back, from the right edge
            // goes forward; the height is the gesture's top-anchored
            // strip in dp (0 = off for that edge). The note is 1DM's
            // own caveat, restated: the override depends on the
            // device, so it may not work as expected.
            Text(
                "Override system navigation gesture — it depends on your device, so it may not work as expected.",
                color = c.mute, fontSize = 13.5.sp, lineHeight = 20.sp,
                modifier = Modifier.padding(bottom = 8.dp),
            )
            ToggleRow("Left edge swipe", state.gestureLeftTopToBottom, NeoIcon.Back, "Top to bottom goes back") {
                state.applyGestureLeft(it, state.gestureLeftHeightDp)
            }
            SettingRow(
                "Left edge height", NeoIcon.Sliders,
                onClick = { gestureHeightEdge = GestureEdge.LEFT },
            ) {
                ValueChevron("${state.gestureLeftHeightDp} dp")
            }
            ToggleRow("Right edge swipe", state.gestureRightTopToBottom, NeoIcon.Forward, "Top to bottom goes forward") {
                state.applyGestureRight(it, state.gestureRightHeightDp)
            }
            SettingRow(
                "Right edge height", NeoIcon.Sliders, divider = false,
                onClick = { gestureHeightEdge = GestureEdge.RIGHT },
            ) {
                ValueChevron("${state.gestureRightHeightDp} dp")
            }
        }

        if (showConnectionsDialog) {
            ConnectionsDialog(
                connectionsPerFile = connectionsPerFile,
                connectionsCeiling = connectionsCeiling,
                deviceTierName = deviceTierName,
                manyConnections = manyConnections,
                onManyConnectionsChange = onManyConnectionsChange,
                onDismiss = { showConnectionsDialog = false },
            )
        }
        if (showSpeedDialog) {
            SpeedLimitDialog(
                speedLimitBps = speedLimitBps,
                speedLimitKnown = speedLimitKnown,
                onSpeedLimitChange = onSpeedLimitChange,
                onDismiss = { showSpeedDialog = false },
            )
        }
        if (showSearchEngineDialog) {
            SearchEngineDialog(
                currentEngineId = state.searchEngineId,
                options = state.searchEngineOptions,
                onPick = { state.setSearchEngine(it) },
                onDismiss = { showSearchEngineDialog = false },
            )
        }
        if (showHomepageDialog) {
            HomepageDialog(
                currentUrl = state.homepageUrl,
                onSave = { state.setHomepageUrl(it) },
                onDismiss = { showHomepageDialog = false },
            )
        }
        if (showTextSizeDialog) {
            TextSizeDialog(
                currentOffset = state.textScale,
                onSave = { state.applyTextScale(it) },
                onDismiss = { showTextSizeDialog = false },
            )
        }
        // Spec 025 UX-11: the gesture-height editor for one edge.
        gestureHeightEdge?.let { edge ->
            GestureHeightDialog(
                edge = edge,
                currentDp = if (edge == GestureEdge.LEFT) state.gestureLeftHeightDp else state.gestureRightHeightDp,
                onSave = { dp ->
                    if (edge == GestureEdge.LEFT) state.applyGestureLeft(state.gestureLeftTopToBottom, dp)
                    else state.applyGestureRight(state.gestureRightTopToBottom, dp)
                },
                onDismiss = { gestureHeightEdge = null },
            )
        }

        Text(
            "NeoDM ${BuildConfig.VERSION_NAME}\nSave only content you have the right to download.",
            style = mono(11.5f, c.mute).copy(lineHeight = 19.sp, textAlign = TextAlign.Center),
            modifier = Modifier.fillMaxWidth().padding(top = 24.dp),
        )
    }
}

@Composable
private fun LinkRow(
    title: String, icon: NeoIcon, value: String? = null, subtitle: String? = null,
    divider: Boolean = true, onItemClick: (String) -> Unit,
) {
    SettingRow(title, icon, subtitle, divider, onClick = { onItemClick(title) }) { ValueChevron(value) }
}

@Composable
fun ToggleRow(
    title: String, checked: Boolean, icon: NeoIcon? = null, subtitle: String? = null,
    divider: Boolean = true, enabled: Boolean = true, onChange: (Boolean) -> Unit,
) {
    // Disabled: no click, and the switch reads muted (Beta, Dual rule
    // — the Dual toggle is disabled when both transports are not
    // available, with the reason as its subtitle).
    SettingRow(
        title, icon, subtitle, divider,
        onClick = if (enabled) ({ onChange(!checked) }) else null,
    ) { NeoSwitch(checked, enabled = enabled) }
}

@Composable
private fun ExclusiveCard(
    title: String, body: String, footer: String, onClick: () -> Unit, trailing: @Composable () -> Unit,
) {
    val c = Neo.colors
    val shape = RoundedCornerShape(22.dp)
    Column(
        Modifier.padding(bottom = 12.dp).fillMaxWidth().clip(shape).background(c.card)
            .border(1.5.dp, c.ink, shape).clickable(onClick = onClick).padding(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 9.dp)) {
            Box(Modifier.size(6.dp).background(c.pri, CircleShape))
            Text("  ONLY IN NEODM", style = mono(10f, c.pri, FontWeight.Bold))
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                title, fontSize = 20.sp, fontWeight = FontWeight.Bold, letterSpacing = (-.5).sp,
                modifier = Modifier.weight(1f),
            )
            trailing()
        }
        Text(
            body, color = c.mute, fontSize = 13.5.sp, lineHeight = 20.sp,
            modifier = Modifier.padding(top = 6.dp, bottom = 12.dp),
        )
        Divider1()
        Row(Modifier.padding(top = 11.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(footer, style = mono(11.5f, c.ink), modifier = Modifier.weight(1f))
            Ico(NeoIcon.Chevron, size = 18.dp)
        }
    }
}

/**
 * Connections editor. There is no per-file count setting to write:
 * the count follows the device tier (LOW 4, MID/HIGH 8) and the
 * many-connections toggle only raises the ceiling — so the dialog
 * shows the real derivation and offers that one real toggle.
 */
@Composable
private fun ConnectionsDialog(
    connectionsPerFile: Int?,
    connectionsCeiling: Int?,
    deviceTierName: String?,
    manyConnections: Boolean,
    onManyConnectionsChange: ((Boolean) -> Unit)?,
    onDismiss: () -> Unit,
) {
    val c = Neo.colors
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Connections per file", fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "Connections follow the device tier — there is no per-file count setting.",
                    color = c.mute, fontSize = 13.5.sp, lineHeight = 20.sp,
                )
                Text("Device tier: ${deviceTierName ?: "—"}", style = mono(12.5f, c.ink))
                Text("Connections per file: ${connectionsPerFile?.toString() ?: "—"}", style = mono(12.5f, c.ink))
                Text("Ceiling: ${connectionsCeiling?.toString() ?: "—"}", style = mono(12.5f, c.ink))
                if (onManyConnectionsChange != null) {
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                            .clickable { onManyConnectionsChange(!manyConnections) }
                            .padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "Many connections", fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f),
                        )
                        NeoSwitch(manyConnections)
                    }
                    Text(
                        "Raises the ceiling (MID 32, HIGH 128). The per-file count stays at the tier default.",
                        color = c.mute, fontSize = 12.5.sp, lineHeight = 18.sp,
                    )
                } else {
                    Text("Changes are unavailable until Settings is connected.", color = c.mute, fontSize = 12.5.sp)
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } },
    )
}

/** Speed-limit editor: KiB/s, empty means Off (unlimited). Writes the real global cap. */
@Composable
private fun SpeedLimitDialog(
    speedLimitBps: Long?,
    speedLimitKnown: Boolean,
    onSpeedLimitChange: ((Long?) -> Unit)?,
    onDismiss: () -> Unit,
) {
    var text by remember(speedLimitBps, speedLimitKnown) {
        mutableStateOf(if (!speedLimitKnown || speedLimitBps == null) "" else (speedLimitBps / 1024).toString())
    }
    val valid = isValidSpeedLimitInput(text)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Speed limit", fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    label = { Text("KiB/s — empty means Off") },
                    singleLine = true,
                    isError = !valid,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (!valid) Text("Enter a whole number, or leave empty for Off.", color = Neo.colors.pri, fontSize = 12.5.sp)
                if (onSpeedLimitChange == null) {
                    Text(
                        "Changes are unavailable until Settings is connected.",
                        color = Neo.colors.mute, fontSize = 12.5.sp,
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onSpeedLimitChange?.invoke(parseSpeedLimitKiBps(text))
                    onDismiss()
                },
                enabled = valid && onSpeedLimitChange != null,
            ) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** The gesture-height editor (spec 025 UX-11): 0–999 dp, 0 = off for that edge. */
@Composable
private fun GestureHeightDialog(
    edge: GestureEdge,
    currentDp: Int,
    onSave: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    var text by remember(edge, currentDp) { mutableStateOf(currentDp.toString()) }
    val valid = isValidGestureHeightInput(text)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (edge == GestureEdge.LEFT) "Left edge height" else "Right edge height", fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    label = { Text("Height (dp) — 0 means off") },
                    singleLine = true,
                    isError = !valid,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (!valid) Text("Enter a whole number from 0 to 999.", color = Neo.colors.pri, fontSize = 12.5.sp)
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    parseGestureHeightDp(text)?.let { onSave(it) }
                    onDismiss()
                },
                enabled = valid,
            ) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** The search-engine picker (spec 015, §4 — Chrome's choice): the omnibox + voice search use the picked engine. */
@Composable
private fun SearchEngineDialog(
    currentEngineId: String,
    options: List<Pair<String, String>>,
    onPick: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Search engine", fontWeight = FontWeight.Bold) },
        text = {
            Column {
                for ((id, name) in options) {
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                            .clickable { onPick(id); onDismiss() }
                            .padding(horizontal = 10.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(name, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                        if (id == currentEngineId) {
                            Ico(NeoIcon.Check, size = 20.dp, tint = Neo.colors.pri, description = "Current search engine")
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Homepage picker (spec 021 B-06): the New Tab page, or a custom URL the Home button loads. */
@Composable
private fun HomepageDialog(
    currentUrl: String?,
    onSave: (String?) -> Unit,
    onDismiss: () -> Unit,
) {
    var useCustom by remember { mutableStateOf(currentUrl != null) }
    var urlText by remember { mutableStateOf(currentUrl ?: "") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Homepage", fontWeight = FontWeight.Bold) },
        text = {
            Column {
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                        .clickable { useCustom = false }
                        .padding(horizontal = 10.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = !useCustom, onClick = { useCustom = false })
                    Text("New Tab page", fontWeight = FontWeight.Medium, modifier = Modifier.padding(start = 8.dp))
                }
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                        .clickable { useCustom = true }
                        .padding(horizontal = 10.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = useCustom, onClick = { useCustom = true })
                    Text("Custom URL", fontWeight = FontWeight.Medium, modifier = Modifier.padding(start = 8.dp))
                }
                if (useCustom) {
                    OutlinedTextField(
                        value = urlText,
                        onValueChange = { urlText = it },
                        label = { Text("Homepage URL") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                onSave(if (useCustom) urlText else null)
                onDismiss()
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Global text-size picker (spec 021 B-06): 50%–200% in 10% steps; per-site sizes override it. */
@Composable
private fun TextSizeDialog(
    currentOffset: Int,
    onSave: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    var percent by remember { mutableStateOf((currentOffset + 50).toFloat()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Text size", fontWeight = FontWeight.Bold) },
        text = {
            Column {
                Text(
                    "${percent.toInt()}%",
                    fontSize = 22.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.fillMaxWidth(),
                    textAlign = TextAlign.Center,
                )
                Slider(
                    value = percent,
                    onValueChange = { percent = it },
                    valueRange = 50f..200f,
                    steps = 14,
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                )
                Text(
                    "Per-site text sizes still override this.",
                    fontSize = 13.sp, color = Neo.colors.mute,
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    textAlign = TextAlign.Center,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = {
                onSave(percent.toInt() - 50)
                onDismiss()
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
