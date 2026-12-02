package com.dreamsofts.neodm.neo

import android.os.Environment
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import com.dreamsofts.neodm.data.EngineSettings
import com.dreamsofts.neodm.engine.ConnectionPolicy
import com.dreamsofts.neodm.runtime.DeviceProfile
import com.dreamsofts.neodm.runtime.DeviceProfileProvider
import com.dreamsofts.neodm.runtime.Health
import com.dreamsofts.neodm.runtime.HealthBus
import com.dreamsofts.neodm.runtime.HealthReport
import com.dreamsofts.neodm.runtime.ModuleRegistry
import com.neodm.ui.model.NeoState
import com.neodm.ui.model.isDailyCapReached
import com.neodm.ui.model.newMobileBytes
import com.neodm.ui.theme.ThemeMode as UiThemeMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.time.LocalDate

/**
 * Wires the Compose UI v2 settings ([NeoState]) to the real settings.
 *
 * One entry point: [collectNeoSettingsSync]. It loads every wired field
 * from [EngineSettings] on start and writes UI changes back through the
 * real setters via [snapshotFlow]. The app's own theme
 * (`MainActivity` -> `NeoDMTheme`) already follows the same
 * `engineSettings.themeMode` Flow, so the UI theme and the app theme
 * are the same source, two-way.
 *
 * Wired fields (UI -> real backend):
 * - themeMode -> EngineSettings.themeMode ("light"/"dark"/null=Auto)
 * - liteMode -> EngineSettings.liteMode
 * - adBlock -> EngineSettings.adBlockerEnabled
 * - httpsOnly -> EngineSettings.httpsOnlyMode
 * - pauseOnMobile -> EngineSettings.wifiOnlyGlobal (pause on mobile
 *   data IS the Wi-Fi-only rule: true means downloads wait on mobile)
 * - dualPreference -> EngineSettings.dualEnabled (the user's Dual
 *   choice). The EFFECTIVE dual state is preference AND Wi-Fi AND
 *   cellular available (Bug 2 Phase A); dual ON also clears
 *   wifiOnlyGlobal, dual OFF sets it — Dual and pause-on-mobile are
 *   two views of one rule, kept consistent both ways.
 * - warnBeforeData -> EngineSettings.warnBeforeData (the start gate
 *   in NeoState asks before a mobile-data download)
 * - stopOnRoaming -> EngineSettings.stopOnRoaming (the start gate
 *   refuses roaming starts; the roaming watcher pauses running ones)
 * - askBeforeRemove -> EngineSettings.askBeforeRemove (the remove
 *   flow asks first)
 * - dailyCapBytes -> EngineSettings.dailyMobileDataCapBytes (null =
 *   no cap); dailyCapUsedBytes is sampled by the tracker below and
 *   persisted in EngineSettings.dailyMobileBytesUsed (+ date)
 * - niaEnabled -> EngineSettings.niaEnabled (the NIA toggle)
 * - speed limit (read) -> EngineSettings.globalSpeedLimitBps
 *   (null = Off); written by the coordinator through
 *   `EngineSettings.setGlobalSpeedLimitBps`, not from here
 * - connections per file (read) -> [ConnectionPolicy]
 *   .effectiveConnections(null, manyConnections, profile): the tier
 *   default (LOW 4, MID/HIGH 8), capped by the many-connections
 *   ceiling. Written only through EngineSettings.manyConnections
 *   (the one real knob that affects it).
 *
 * Deliberately NOT synced — no real backend exists anywhere in the
 * tree, and no DataStore key is invented for them:
 * - aiEnabled / aiAutoOff: owned by the AI lane (MCP:
 *   EngineSettings.mcpEnabled / mcpAutoOffMinutes); this lane does
 *   not touch them.
 * - "Use mobile data for" (a preview invention on the Dual screen):
 *   no such setting exists; the row was removed, not wired.
 *
 * Echo guard: every write-back collector skips until its load has
 * arrived, and skips writes that equal the last-known backend value,
 * so loading can never clobber the stored value with a UI default
 * (notably httpsOnly, whose UI default true differs from the stored
 * default false). Theme has one extra guard: the stored value may be
 * "amoled" or "material_you", which the 3-option UI cannot express;
 * loading one shows Dark/Auto but never writes it back — only an
 * explicit user pick of Light/Auto/Dark overwrites it.
 */

/** UI-visible values the sync derives (not stored in [NeoState]). */
class NeoSettingsSyncState {
    /** Real per-file connection count, or null until the profile loads. */
    var connectionsPerFile by mutableStateOf<Int?>(null)
        private set

    /** Real per-file ceiling for the current tier / many-connections state. */
    var connectionsCeiling by mutableStateOf<Int?>(null)
        private set

    /** Device tier name ("LOW" / "MID" / "HIGH"), or null until loaded. */
    var deviceTierName by mutableStateOf<String?>(null)
        private set

    /** The real many-connections toggle (EngineSettings.manyConnections). */
    var manyConnections by mutableStateOf(false)
        private set

    /** Real global speed cap, bytes/sec; null = Off. */
    var speedLimitBps by mutableStateOf<Long?>(null)
        private set

    /** True once the speed-limit Flow has emitted (null then means Off). */
    var speedLimitKnown by mutableStateOf(false)
        private set

    /** Real health summary, or null until the HealthBus has emitted. */
    var healthSummary by mutableStateOf<String?>(null)
        private set

    internal fun updateConnections(profile: DeviceProfile?, many: Boolean) {
        if (profile == null) return
        deviceTierName = profile.tier.name
        manyConnections = many
        connectionsPerFile = ConnectionPolicy.effectiveConnections(null, many, profile)
        connectionsCeiling = if (many) profile.connectionsAdvancedMax else profile.connectionsMax
    }

    internal fun updateSpeedLimit(bps: Long?) {
        speedLimitBps = bps
        speedLimitKnown = true
    }

    internal fun updateHealth(summary: String) {
        healthSummary = summary
    }
}

/** Stored theme string -> the UI's 3-option [UiThemeMode]. */
fun settingToUiTheme(mode: String?): UiThemeMode = when (mode) {
    "light" -> UiThemeMode.Light
    "dark", "amoled" -> UiThemeMode.Dark
    // "material_you" follows the system, like Auto, in the 3-option UI.
    else -> UiThemeMode.Auto
}

/** UI's 3-option [UiThemeMode] -> stored theme string (null = Auto). */
fun uiThemeToSetting(mode: UiThemeMode): String? = when (mode) {
    UiThemeMode.Light -> "light"
    UiThemeMode.Dark -> "dark"
    UiThemeMode.Auto -> null
}

/** Real per-file connection count for [profile] and [manyConnections]. */
fun effectiveConnectionsPerFile(manyConnections: Boolean, profile: DeviceProfile): Int =
    ConnectionPolicy.effectiveConnections(null, manyConnections, profile)

/** Today's date for the daily mobile-data cap usage, "yyyy-MM-dd" in the device timezone. */
fun todayDateString(): String = LocalDate.now().toString()

/** Display text for a global speed cap: null = "Off". */
fun formatSpeedLimitBps(bps: Long?): String {
    if (bps == null) return "Off"
    return if (bps < 1024L * 1024L) "${bps / 1024} KiB/s"
    else "%.1f MiB/s".format(bps.toDouble() / (1024.0 * 1024.0))
}

/** True when [text] is a usable speed-limit input: blank (Off) or a whole number. */
fun isValidSpeedLimitInput(text: String): Boolean =
    text.isBlank() || text.trim().toLongOrNull() != null

/**
 * Parses a speed-limit field in KiB/s. Blank (or 0) = null (Off).
 * Returns null for unparseable input too — check [isValidSpeedLimitInput] first.
 */
fun parseSpeedLimitKiBps(text: String): Long? {
    val kib = text.trim().toLongOrNull() ?: return null
    if (kib <= 0L) return null
    return kib * 1024L
}

/**
 * The real download directory: files are published through MediaStore
 * into the public Downloads collection (`MediaStore.Downloads`,
 * relative path `Download/` — see Publisher), i.e. this directory.
 */
@Suppress("DEPRECATION")
fun downloadFolderPath(): String =
    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS).absolutePath

/**
 * Honest one-line health summary. "All modules healthy" is returned
 * only when every registered module has reported OK; anything else
 * names the real state (failed / degraded / still reporting).
 */
fun healthSummary(
    reports: Map<String, HealthReport>,
    registeredIds: List<String>,
): String {
    if (registeredIds.isEmpty()) return "No modules registered"
    if (reports.isEmpty()) return "No health reports yet"
    val failed = registeredIds.count { reports[it]?.health == Health.FAILED }
    if (failed > 0) return if (failed == 1) "1 module failed" else "$failed modules failed"
    val degraded = registeredIds.count { reports[it]?.health == Health.DEGRADED }
    if (degraded > 0) return if (degraded == 1) "1 module degraded" else "$degraded modules degraded"
    val reported = registeredIds.count { reports[it] != null }
    if (reported < registeredIds.size) return "$reported of ${registeredIds.size} modules reporting"
    return "All modules healthy"
}

/**
 * Single entry point. Loads the real settings into [state], keeps the
 * derived values in [syncState] current, and writes UI changes back
 * to [settings]. The returned [Job] cancels every collector; the
 * caller (MainActivity / NeoDmApp host) should launch this once in a
 * [CoroutineScope] tied to the UI lifetime and cancel it with that
 * lifetime. [deviceProfileProvider], [healthBus] and [moduleRegistry]
 * are optional only so the preview UI can run without them — pass all
 * three in the real app or the connections/health values stay unknown.
 */
fun CoroutineScope.collectNeoSettingsSync(
    state: NeoState,
    settings: EngineSettings,
    syncState: NeoSettingsSyncState,
    deviceProfileProvider: DeviceProfileProvider? = null,
    healthBus: HealthBus? = null,
    moduleRegistry: ModuleRegistry? = null,
): Job = launch {
    var lastThemeRaw: String? = null
    var themeExtendedRaw: String? = null
    var themeLoaded = false
    var lastLite = false
    var liteLoaded = false
    var lastAdBlock = true
    var adBlockLoaded = false
    var lastHttpsOnly = false
    var httpsOnlyLoaded = false
    // Spec 021 (B-06): the browser privacy settings.
    var lastDataSaver = false
    var dataSaverLoaded = false
    var lastDnt = false
    var dntLoaded = false
    var lastGpc = false
    var gpcLoaded = false
    var lastSafeBrowsing = true
    var safeBrowsingLoaded = false
    // Spec 022 (B-06): search suggestions — default OFF.
    var lastSearchSuggest = false
    var searchSuggestLoaded = false
    var lastTextScale = 50
    var textScaleLoaded = false
    var lastHomepageUrl: String? = null
    var homepageUrlLoaded = false
    var lastWifiOnly = false
    var wifiOnlyLoaded = false
    // Beta (spec 014): the five formerly-fake settings + NIA + daily cap.
    var lastDualPreference = true
    var dualLoaded = false
    var lastWarnBeforeData = true
    var warnBeforeDataLoaded = false
    var lastStopOnRoaming = true
    var stopOnRoamingLoaded = false
    var lastAskBeforeRemove = true
    var askBeforeRemoveLoaded = false
    var lastNiaEnabled = false
    var niaLoaded = false
    var lastDailyCapBytes: Long? = null
    var dailyCapLoaded = false
    var lastDailyUsedBytes = 0L
    var dailyUsedLoaded = false

    var currentProfile: DeviceProfile? = null
    var lastManyConnections = false

    // ---- Load: real settings -> UI state ----
    launch {
        settings.themeMode.collect { raw ->
            state.themeMode = settingToUiTheme(raw)
            lastThemeRaw = raw
            themeExtendedRaw = raw.takeIf { it == "amoled" || it == "material_you" }
            themeLoaded = true
        }
    }
    launch {
        settings.liteMode.collect { enabled ->
            state.liteMode = enabled
            lastLite = enabled
            liteLoaded = true
        }
    }
    launch {
        settings.adBlockerEnabled.collect { enabled ->
            state.adBlock = enabled
            lastAdBlock = enabled
            adBlockLoaded = true
        }
    }
    launch {
        settings.httpsOnlyMode.collect { enabled ->
            state.httpsOnly = enabled
            lastHttpsOnly = enabled
            httpsOnlyLoaded = true
        }
    }
    // Spec 021 (B-06): the browser privacy settings load the same way.
    launch {
        settings.dataSaverEnabled.collect { enabled ->
            state.dataSaver = enabled
            lastDataSaver = enabled
            dataSaverLoaded = true
        }
    }
    launch {
        settings.dntEnabled.collect { enabled ->
            state.dntEnabled = enabled
            lastDnt = enabled
            dntLoaded = true
        }
    }
    launch {
        settings.gpcEnabled.collect { enabled ->
            state.gpcEnabled = enabled
            lastGpc = enabled
            gpcLoaded = true
        }
    }
    launch {
        settings.safeBrowsingEnabled.collect { enabled ->
            state.safeBrowsing = enabled
            lastSafeBrowsing = enabled
            safeBrowsingLoaded = true
        }
    }
    // Spec 022 (B-06): search suggestions — the opt-in the omnibox
    // gate reads. Default ON in EngineSettings too (spec 023 B-05,
    // Chrome parity); the Settings toggle turns it off.
    launch {
        settings.searchSuggestEnabled.collect { enabled ->
            state.searchSuggestEnabled = enabled
            lastSearchSuggest = enabled
            searchSuggestLoaded = true
        }
    }
    launch {
        settings.browserTextSize.collect { offset ->
            state.textScale = offset
            lastTextScale = offset
            textScaleLoaded = true
        }
    }
    launch {
        settings.homepageUrl.collect { url ->
            state.setHomepageUrl(url)
            lastHomepageUrl = state.homepageUrl
            homepageUrlLoaded = true
        }
    }
    launch {
        settings.wifiOnlyGlobal.collect { enabled ->
            // Reconcile the two views of one rule: Wi-Fi-only IS
            // pause-on-mobile, and the Dual preference is its inverse.
            // applyPauseOnMobile updates both, so a stored wifiOnly that
            // disagrees with a stored dual preference resolves to the
            // engine-enforced rule (wifiOnly wins).
            state.applyPauseOnMobile(enabled)
            lastWifiOnly = enabled
            wifiOnlyLoaded = true
        }
    }
    // Beta (spec 014): the formerly-fake settings now load from DataStore.
    launch {
        settings.dualEnabled.collect { pref ->
            if (pref == lastDualPreference && dualLoaded) return@collect
            lastDualPreference = pref
            dualLoaded = true
            state.applyDualPreference(pref)
            // Dual ON permits mobile data; Dual OFF restricts to Wi-Fi.
            // Write it directly (not via the write-backs, which may not
            // have loaded yet); the wifiOnly collector echoes it back.
            if (!wifiOnlyLoaded || lastWifiOnly != !pref) {
                lastWifiOnly = !pref
                settings.setWifiOnlyGlobal(!pref)
            }
        }
    }
    launch {
        settings.warnBeforeData.collect { enabled ->
            state.warnBeforeData = enabled
            lastWarnBeforeData = enabled
            warnBeforeDataLoaded = true
        }
    }
    launch {
        settings.stopOnRoaming.collect { enabled ->
            state.stopOnRoaming = enabled
            lastStopOnRoaming = enabled
            stopOnRoamingLoaded = true
        }
    }
    launch {
        settings.askBeforeRemove.collect { enabled ->
            state.askBeforeRemove = enabled
            lastAskBeforeRemove = enabled
            askBeforeRemoveLoaded = true
        }
    }
    launch {
        settings.niaEnabled.collect { enabled ->
            state.niaEnabled = enabled
            lastNiaEnabled = enabled
            niaLoaded = true
        }
    }
    launch {
        settings.dailyMobileDataCapBytes.collect { cap ->
            state.dailyCapBytes = cap
            lastDailyCapBytes = cap
            dailyCapLoaded = true
            state.dailyCapReached = isDailyCapReached(state.dailyCapUsedBytes, cap)
        }
    }
    launch {
        settings.dailyMobileBytesUsed.collect { used ->
            state.dailyCapUsedBytes = used
            lastDailyUsedBytes = used
            dailyUsedLoaded = true
            state.dailyCapReached = isDailyCapReached(used, state.dailyCapBytes)
        }
    }
    launch {
        settings.manyConnections.collect { enabled ->
            lastManyConnections = enabled
            syncState.updateConnections(currentProfile, enabled)
        }
    }
    launch {
        settings.globalSpeedLimitBps.collect { bps -> syncState.updateSpeedLimit(bps) }
    }
    if (deviceProfileProvider != null) {
        launch {
            deviceProfileProvider.current().collect { profile ->
                currentProfile = profile
                syncState.updateConnections(profile, lastManyConnections)
            }
        }
    }
    if (healthBus != null && moduleRegistry != null) {
        launch {
            healthBus.observe().collect { reports ->
                syncState.updateHealth(healthSummary(reports, moduleRegistry.all().map { it.id }))
            }
        }
    }

    // ---- Write-back: UI state -> real settings (echo-guarded) ----
    launch {
        snapshotFlow { state.themeMode }.collect { uiMode ->
            if (!themeLoaded) return@collect
            // Never clobber an extended mode the UI cannot express.
            if (themeExtendedRaw != null && uiMode == UiThemeMode.Dark) return@collect
            val raw = uiThemeToSetting(uiMode)
            if (raw != lastThemeRaw) {
                lastThemeRaw = raw
                themeExtendedRaw = null
                settings.setThemeMode(raw)
            }
        }
    }
    launch {
        snapshotFlow { state.liteMode }.collect { enabled ->
            if (!liteLoaded || enabled == lastLite) return@collect
            lastLite = enabled
            settings.setLiteMode(enabled)
        }
    }
    launch {
        snapshotFlow { state.adBlock }.collect { enabled ->
            if (!adBlockLoaded || enabled == lastAdBlock) return@collect
            lastAdBlock = enabled
            settings.setAdBlockerEnabled(enabled)
        }
    }
    launch {
        snapshotFlow { state.httpsOnly }.collect { enabled ->
            if (!httpsOnlyLoaded || enabled == lastHttpsOnly) return@collect
            lastHttpsOnly = enabled
            settings.setHttpsOnlyMode(enabled)
        }
    }
    // Spec 021 (B-06): the browser privacy settings save the same way.
    launch {
        snapshotFlow { state.dataSaver }.collect { enabled ->
            if (!dataSaverLoaded || enabled == lastDataSaver) return@collect
            lastDataSaver = enabled
            settings.setDataSaverEnabled(enabled)
        }
    }
    launch {
        snapshotFlow { state.dntEnabled }.collect { enabled ->
            if (!dntLoaded || enabled == lastDnt) return@collect
            lastDnt = enabled
            settings.setDntEnabled(enabled)
        }
    }
    launch {
        snapshotFlow { state.gpcEnabled }.collect { enabled ->
            if (!gpcLoaded || enabled == lastGpc) return@collect
            lastGpc = enabled
            settings.setGpcEnabled(enabled)
        }
    }
    launch {
        snapshotFlow { state.safeBrowsing }.collect { enabled ->
            if (!safeBrowsingLoaded || enabled == lastSafeBrowsing) return@collect
            lastSafeBrowsing = enabled
            settings.setSafeBrowsingEnabled(enabled)
        }
    }
    launch {
        snapshotFlow { state.searchSuggestEnabled }.collect { enabled ->
            if (!searchSuggestLoaded || enabled == lastSearchSuggest) return@collect
            lastSearchSuggest = enabled
            settings.setSearchSuggestEnabled(enabled)
        }
    }
    launch {
        snapshotFlow { state.textScale }.collect { offset ->
            if (!textScaleLoaded || offset == lastTextScale) return@collect
            lastTextScale = offset
            settings.setBrowserTextSize(offset)
        }
    }
    launch {
        snapshotFlow { state.homepageUrl }.collect { url ->
            if (!homepageUrlLoaded || url == lastHomepageUrl) return@collect
            lastHomepageUrl = url
            settings.setHomepageUrl(url)
        }
    }
    launch {
        snapshotFlow { state.pauseOnMobile }.collect { enabled ->
            if (!wifiOnlyLoaded || enabled == lastWifiOnly) return@collect
            lastWifiOnly = enabled
            settings.setWifiOnlyGlobal(enabled)
        }
    }
    // ---- Write-back: Beta settings (spec 014) ----
    launch {
        snapshotFlow { state.dualPreference }.collect { pref ->
            if (!dualLoaded || pref == lastDualPreference) return@collect
            lastDualPreference = pref
            settings.setDualEnabled(pref)
            // Dual ON permits mobile data; Dual OFF restricts to Wi-Fi.
            if (lastWifiOnly != !pref) {
                lastWifiOnly = !pref
                settings.setWifiOnlyGlobal(!pref)
            }
        }
    }
    launch {
        snapshotFlow { state.warnBeforeData }.collect { enabled ->
            if (!warnBeforeDataLoaded || enabled == lastWarnBeforeData) return@collect
            lastWarnBeforeData = enabled
            settings.setWarnBeforeData(enabled)
        }
    }
    launch {
        snapshotFlow { state.stopOnRoaming }.collect { enabled ->
            if (!stopOnRoamingLoaded || enabled == lastStopOnRoaming) return@collect
            lastStopOnRoaming = enabled
            settings.setStopOnRoaming(enabled)
        }
    }
    launch {
        snapshotFlow { state.askBeforeRemove }.collect { enabled ->
            if (!askBeforeRemoveLoaded || enabled == lastAskBeforeRemove) return@collect
            lastAskBeforeRemove = enabled
            settings.setAskBeforeRemove(enabled)
        }
    }
    launch {
        snapshotFlow { state.niaEnabled }.collect { enabled ->
            if (!niaLoaded || enabled == lastNiaEnabled) return@collect
            lastNiaEnabled = enabled
            settings.setNiaEnabled(enabled)
        }
    }
    launch {
        snapshotFlow { state.dailyCapBytes }.collect { cap ->
            if (!dailyCapLoaded || cap == lastDailyCapBytes) return@collect
            lastDailyCapBytes = cap
            settings.setDailyMobileDataCapBytes(cap)
            state.dailyCapReached = isDailyCapReached(state.dailyCapUsedBytes, cap)
        }
    }

    // ---- Daily mobile-data cap usage tracker (Beta) ----
    // Samples the total downloaded bytes on every list change; the
    // bytes that arrived while the active transport was cellular are
    // added to today's usage (persisted in EngineSettings). The usage
    // resets when the date changes. The first sample only sets the
    // baseline (bytes downloaded before the UI opened are not counted
    // twice). Honest limitation: sampling only happens while the UI is
    // alive — bytes downloaded while the UI is destroyed (foreground
    // service running) are not counted; an engine-side byte counter is
    // the accurate follow-up.
    launch {
        var lastTotalBytes: Long? = null
        var todayUsed = settings.dailyMobileBytesUsed.first()
        val storedDate = settings.dailyMobileBytesDate.first()
        var todayDate = storedDate ?: todayDateString()
        if (storedDate == null) settings.setDailyMobileBytesDate(todayDate)
        snapshotFlow { state.downloads.sumOf { it.downloadedBytes } }.collect { total ->
            val date = todayDateString()
            if (date != todayDate) {
                todayDate = date
                todayUsed = 0L
                settings.setDailyMobileBytesDate(date)
                settings.setDailyMobileBytesUsed(0L)
            }
            val last = lastTotalBytes
            lastTotalBytes = total
            if (last == null) return@collect
            val added = newMobileBytes(last, total, state.activeIsWifi)
            if (added > 0L) {
                todayUsed += added
                settings.setDailyMobileBytesUsed(todayUsed)
            }
        }
    }
}
