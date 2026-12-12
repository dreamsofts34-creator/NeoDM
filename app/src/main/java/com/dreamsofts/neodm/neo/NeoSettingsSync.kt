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
 * - smartDownload -> EngineSettings.smartDownload (resume the
 *   downloads killed mid-flight on boot / engine restart; spec 025
 *   G2 §11, default ON)
 * - clipboardCapture -> EngineSettings.clipboardCapture (offer a
 *   download for a copied URL while foregrounded; spec 025 G2 §11,
 *   default OFF)
 * - pauseOnBatterySaver -> EngineSettings.pauseOnBatterySaver
 *   (pause running downloads when power-save turns on; spec 025 G2
 *   §11, default OFF)
 * - warnBeforeData -> EngineSettings.warnBeforeData (the start gate
 *   in NeoState asks before a mobile-data download)
 * - stopOnRoaming -> EngineSettings.stopOnRoaming (the start gate
 *   refuses roaming starts; the roaming watcher pauses running ones)
 * - askBeforeRemove -> EngineSettings.askBeforeRemove (the remove
 *   flow asks first)
 * - mostVisitedEnabled -> EngineSettings.mostVisitedEnabled (NTP
 *   Most Visited toggle; default ON; B20 CP-BRW-4)
 * - dailyCapBytes -> EngineSettings.dailyMobileDataCapBytes (null =
 *   no cap); dailyCapUsedBytes is sampled by the tracker below and
 *   persisted in EngineSettings.dailyMobileBytesUsed (+ date)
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
 * - "Use mobile data for" (a preview invention on the old Dual
 *   screen): no such setting exists; the row was removed, not wired.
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
 * Spec 025 UX-11: the gesture-height field (0–999 dp, 0 = off for
 * that edge). Pure — unit-tested.
 */
fun isValidGestureHeightInput(text: String): Boolean {
    val value = text.trim().toIntOrNull() ?: return false
    return value in 0..999
}

/** Parses a gesture-height field; null when the text is not 0–999 dp. */
fun parseGestureHeightDp(text: String): Int? {
    val value = text.trim().toIntOrNull() ?: return null
    return if (value in 0..999) value else null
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
 *
 * THREAD CONFINEMENT (CI-fix 2026-12-12, CI run 48917836822): the
 * scope MUST be single-threaded (production: the composition's
 * Dispatchers.Main via LaunchedEffect). Every collector launched
 * here shares plain-var echo-guard state (`lastX` / `xLoaded`)
 * with no visibility guarantee across threads; on a multi-threaded
 * dispatcher a write-back collector can read a stale guard, skip a
 * flip's only snapshotFlow emission, and silently never persist it.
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
    // Spec 025 H (§12): restore open tabs on startup (default ON).
    var lastRestoreTabs = true
    var restoreTabsLoaded = false
    // Spec 025 UX-11: the gesture override — on, 200 dp per edge.
    var lastGestureLeftTopToBottom = true
    var gestureLeftTopToBottomLoaded = false
    var lastGestureLeftHeightDp = 200
    var gestureLeftHeightDpLoaded = false
    var lastGestureRightTopToBottom = true
    var gestureRightTopToBottomLoaded = false
    var lastGestureRightHeightDp = 200
    var gestureRightHeightDpLoaded = false
    var lastGpc = false
    var gpcLoaded = false
    var lastSafeBrowsing = true
    var safeBrowsingLoaded = false
    // Spec 022 (B-06): search suggestions — default OFF.
    var lastSearchSuggest = false
    var searchSuggestLoaded = false
    // B20 (CP-BRW-4, P1-BRW-7): Most Visited — default ON.
    var lastMostVisited = true
    var mostVisitedLoaded = false
    var lastTextScale = 50
    var textScaleLoaded = false
    var lastHomepageUrl: String? = null
    var homepageUrlLoaded = false
    var lastWifiOnly = false
    var wifiOnlyLoaded = false
    // Spec 025 G2 (§11): smart download + clipboard capture +
    // pause on battery saver.
    var lastSmartDownload = true
    var smartDownloadLoaded = false
    var lastClipboardCapture = false
    var clipboardCaptureLoaded = false
    var lastPauseOnBatterySaver = false
    var pauseOnBatterySaverLoaded = false
    // Beta (spec 014): the formerly-fake settings + daily cap.
    var lastWarnBeforeData = true
    var warnBeforeDataLoaded = false
    var lastStopOnRoaming = true
    var stopOnRoamingLoaded = false
    var lastAskBeforeRemove = true
    var askBeforeRemoveLoaded = false
    var lastDailyCapBytes: Long? = null
    var dailyCapLoaded = false
    var lastDailyUsedBytes = 0L
    var dailyUsedLoaded = false
    // Spec 025 Batch G1: the hand-off / UX settings.
    var lastSkipDownloadEditorGlobal = false
    var skipDownloadEditorGlobalLoaded = false
    // Spec 025 §4/§9 (gap fix 2026-12-03, Gap 14): the
    // blocked-download notice preference.
    var lastShowBlockedDownloadNotice = true
    var showBlockedDownloadNoticeLoaded = false
    var lastShowDownloadProgressAtBottom = false
    var showDownloadProgressAtBottomLoaded = false
    var lastShowFloatingDownloadButton = false
    var showFloatingDownloadButtonLoaded = false
    var lastBatteryPromptDismissed = false
    var batteryPromptDismissedLoaded = false
    var lastSafDownloadFolderUri: String? = null
    var safDownloadFolderUriLoaded = false
    var lastDownloadFolderPrimary: String? = null
    var downloadFolderPrimaryLoaded = false
    var lastDownloadFolderSecondary: String? = null
    var downloadFolderSecondaryLoaded = false
    var lastFolderHistory: List<String> = emptyList()
    var folderHistoryLoaded = false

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
        settings.restoreTabsOnStartup.collect { enabled ->
            state.restoreTabsOnStartup = enabled
            lastRestoreTabs = enabled
            restoreTabsLoaded = true
        }
    }
    // Spec 025 UX-11: the gesture override loads the same way (the
    // host re-applies the rects + detector when the values land).
    launch {
        settings.gestureLeftTopToBottom.collect { enabled ->
            state.gestureLeftTopToBottom = enabled
            lastGestureLeftTopToBottom = enabled
            gestureLeftTopToBottomLoaded = true
        }
    }
    launch {
        settings.gestureLeftHeightDp.collect { dp ->
            state.gestureLeftHeightDp = dp
            lastGestureLeftHeightDp = dp
            gestureLeftHeightDpLoaded = true
        }
    }
    launch {
        settings.gestureRightTopToBottom.collect { enabled ->
            state.gestureRightTopToBottom = enabled
            lastGestureRightTopToBottom = enabled
            gestureRightTopToBottomLoaded = true
        }
    }
    launch {
        settings.gestureRightHeightDp.collect { dp ->
            state.gestureRightHeightDp = dp
            lastGestureRightHeightDp = dp
            gestureRightHeightDpLoaded = true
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
        // B20 gate (2026-12-12): two guards the other toggles do
        // not need yet. (1) The DataStore flow can deliver the
        // same store value twice for one edit; without the
        // dedupe the second delivery overwrites a UI flip the
        // user made after the first delivery, and snapshotFlow's
        // conflation drops the flip entirely. A value equal to
        // the last-applied one is already in the state, so it is
        // safe to skip. (2) `lastMostVisited` is recorded before
        // the state write, so a write-back processing this
        // change never reads a stale `last` and spuriously
        // writes the old value back. `mostVisitedLoaded` is set
        // even on a skipped duplicate — the load has arrived,
        // the state already matches it.
        settings.mostVisitedEnabled.collect { enabled ->
            mostVisitedLoaded = true
            if (enabled == lastMostVisited) return@collect
            lastMostVisited = enabled
            state.mostVisitedEnabled = enabled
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
            // Wi-Fi-only IS pause-on-mobile: the stored rule wins.
            state.applyPauseOnMobile(enabled)
            lastWifiOnly = enabled
            wifiOnlyLoaded = true
        }
    }
    // Spec 025 G2 (§11): the smart-download / clipboard / battery
    // settings load from DataStore the same way.
    launch {
        settings.smartDownload.collect { enabled ->
            state.applySmartDownload(enabled)
            lastSmartDownload = enabled
            smartDownloadLoaded = true
        }
    }
    launch {
        settings.clipboardCapture.collect { enabled ->
            state.applyClipboardCapture(enabled)
            lastClipboardCapture = enabled
            clipboardCaptureLoaded = true
        }
    }
    launch {
        settings.pauseOnBatterySaver.collect { enabled ->
            state.applyPauseOnBatterySaver(enabled)
            lastPauseOnBatterySaver = enabled
            pauseOnBatterySaverLoaded = true
        }
    }
    // Beta (spec 014): the formerly-fake settings now load from DataStore.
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
    // Spec 025 Batch G1: the hand-off / UX settings load from DataStore the same way.
    launch {
        settings.skipDownloadEditorGlobal.collect { enabled ->
            state.skipDownloadEditorGlobal = enabled
            lastSkipDownloadEditorGlobal = enabled
            skipDownloadEditorGlobalLoaded = true
        }
    }
    // Spec 025 §4/§9 (gap fix 2026-12-03, Gap 14): the
    // blocked-download notice preference loads the same way.
    launch {
        settings.showBlockedDownloadNotice.collect { enabled ->
            state.showBlockedDownloadNotice = enabled
            lastShowBlockedDownloadNotice = enabled
            showBlockedDownloadNoticeLoaded = true
        }
    }
    launch {
        settings.showDownloadProgressAtBottom.collect { enabled ->
            state.showDownloadProgressAtBottom = enabled
            lastShowDownloadProgressAtBottom = enabled
            showDownloadProgressAtBottomLoaded = true
        }
    }
    launch {
        settings.showFloatingDownloadButton.collect { enabled ->
            state.showFloatingDownloadButton = enabled
            lastShowFloatingDownloadButton = enabled
            showFloatingDownloadButtonLoaded = true
        }
    }
    launch {
        settings.batteryPromptDismissed.collect { dismissed ->
            state.batteryPromptDismissed = dismissed
            lastBatteryPromptDismissed = dismissed
            batteryPromptDismissedLoaded = true
        }
    }
    launch {
        settings.safDownloadFolderUri.collect { uri ->
            state.safDownloadFolderUri = uri
            lastSafDownloadFolderUri = uri
            safDownloadFolderUriLoaded = true
        }
    }
    launch {
        settings.downloadFolderPrimary.collect { folder ->
            state.downloadFolderPrimary = folder
            lastDownloadFolderPrimary = folder
            downloadFolderPrimaryLoaded = true
        }
    }
    launch {
        settings.downloadFolderSecondary.collect { folder ->
            state.downloadFolderSecondary = folder
            lastDownloadFolderSecondary = folder
            downloadFolderSecondaryLoaded = true
        }
    }
    launch {
        settings.folderHistory.collect { history ->
            // The history is append-only from the editor (recordFolderUsed
            // writes through DataStore); the UI state mirrors it.
            state.folderHistory = history.take(10)
            lastFolderHistory = history
            folderHistoryLoaded = true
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
        snapshotFlow { state.restoreTabsOnStartup }.collect { enabled ->
            if (!restoreTabsLoaded || enabled == lastRestoreTabs) return@collect
            lastRestoreTabs = enabled
            settings.setRestoreTabsOnStartup(enabled)
        }
    }
    // Spec 025 UX-11: the gesture override writes back the same
    // way (each field separately, so a toggle and a height edit
    // never clobber each other).
    launch {
        snapshotFlow { state.gestureLeftTopToBottom }.collect { enabled ->
            if (!gestureLeftTopToBottomLoaded || enabled == lastGestureLeftTopToBottom) return@collect
            lastGestureLeftTopToBottom = enabled
            settings.setGestureLeftTopToBottom(enabled)
        }
    }
    launch {
        snapshotFlow { state.gestureLeftHeightDp }.collect { dp ->
            if (!gestureLeftHeightDpLoaded || dp == lastGestureLeftHeightDp) return@collect
            lastGestureLeftHeightDp = dp
            settings.setGestureLeftHeightDp(dp)
        }
    }
    launch {
        snapshotFlow { state.gestureRightTopToBottom }.collect { enabled ->
            if (!gestureRightTopToBottomLoaded || enabled == lastGestureRightTopToBottom) return@collect
            lastGestureRightTopToBottom = enabled
            settings.setGestureRightTopToBottom(enabled)
        }
    }
    launch {
        snapshotFlow { state.gestureRightHeightDp }.collect { dp ->
            if (!gestureRightHeightDpLoaded || dp == lastGestureRightHeightDp) return@collect
            lastGestureRightHeightDp = dp
            settings.setGestureRightHeightDp(dp)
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
        snapshotFlow { state.mostVisitedEnabled }.collect { enabled ->
            if (!mostVisitedLoaded || enabled == lastMostVisited) return@collect
            lastMostVisited = enabled
            settings.setMostVisitedEnabled(enabled)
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
    // ---- Write-back: spec 025 G2 (§11) ----
    launch {
        snapshotFlow { state.smartDownload }.collect { enabled ->
            if (!smartDownloadLoaded || enabled == lastSmartDownload) return@collect
            lastSmartDownload = enabled
            settings.setSmartDownload(enabled)
        }
    }
    launch {
        snapshotFlow { state.clipboardCapture }.collect { enabled ->
            if (!clipboardCaptureLoaded || enabled == lastClipboardCapture) return@collect
            lastClipboardCapture = enabled
            settings.setClipboardCapture(enabled)
        }
    }
    launch {
        snapshotFlow { state.pauseOnBatterySaver }.collect { enabled ->
            if (!pauseOnBatterySaverLoaded || enabled == lastPauseOnBatterySaver) return@collect
            lastPauseOnBatterySaver = enabled
            settings.setPauseOnBatterySaver(enabled)
        }
    }
    // ---- Write-back: Beta settings (spec 014) ----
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
        snapshotFlow { state.dailyCapBytes }.collect { cap ->
            if (!dailyCapLoaded || cap == lastDailyCapBytes) return@collect
            lastDailyCapBytes = cap
            settings.setDailyMobileDataCapBytes(cap)
            state.dailyCapReached = isDailyCapReached(state.dailyCapUsedBytes, cap)
        }
    }
    // ---- Write-back: Batch G1 settings ----
    launch {
        snapshotFlow { state.skipDownloadEditorGlobal }.collect { enabled ->
            if (!skipDownloadEditorGlobalLoaded || enabled == lastSkipDownloadEditorGlobal) return@collect
            lastSkipDownloadEditorGlobal = enabled
            settings.setSkipDownloadEditorGlobal(enabled)
        }
    }
    launch {
        snapshotFlow { state.showBlockedDownloadNotice }.collect { enabled ->
            if (!showBlockedDownloadNoticeLoaded || enabled == lastShowBlockedDownloadNotice) return@collect
            lastShowBlockedDownloadNotice = enabled
            settings.setShowBlockedDownloadNotice(enabled)
        }
    }
    launch {
        snapshotFlow { state.showDownloadProgressAtBottom }.collect { enabled ->
            if (!showDownloadProgressAtBottomLoaded || enabled == lastShowDownloadProgressAtBottom) return@collect
            lastShowDownloadProgressAtBottom = enabled
            settings.setShowDownloadProgressAtBottom(enabled)
        }
    }
    launch {
        snapshotFlow { state.showFloatingDownloadButton }.collect { enabled ->
            if (!showFloatingDownloadButtonLoaded || enabled == lastShowFloatingDownloadButton) return@collect
            lastShowFloatingDownloadButton = enabled
            settings.setShowFloatingDownloadButton(enabled)
        }
    }
    launch {
        snapshotFlow { state.batteryPromptDismissed }.collect { dismissed ->
            if (!batteryPromptDismissedLoaded || dismissed == lastBatteryPromptDismissed) return@collect
            lastBatteryPromptDismissed = dismissed
            settings.setBatteryPromptDismissed(dismissed)
        }
    }
    launch {
        snapshotFlow { state.safDownloadFolderUri }.collect { uri ->
            if (!safDownloadFolderUriLoaded || uri == lastSafDownloadFolderUri) return@collect
            lastSafDownloadFolderUri = uri
            settings.setSafDownloadFolderUri(uri)
        }
    }
    launch {
        snapshotFlow { state.downloadFolderPrimary }.collect { folder ->
            if (!downloadFolderPrimaryLoaded || folder == lastDownloadFolderPrimary) return@collect
            lastDownloadFolderPrimary = folder
            settings.setDownloadFolderPrimary(folder)
        }
    }
    launch {
        snapshotFlow { state.downloadFolderSecondary }.collect { folder ->
            if (!downloadFolderSecondaryLoaded || folder == lastDownloadFolderSecondary) return@collect
            lastDownloadFolderSecondary = folder
            settings.setDownloadFolderSecondary(folder)
        }
    }
    launch {
        // The folder history is append-only: when the editor records a
        // folder (recordFolderUsed), the new head is persisted; the
        // load collector mirrors it back (the echo guard stops the loop).
        snapshotFlow { state.folderHistory }.collect { history ->
            if (!folderHistoryLoaded) return@collect
            val head = history.firstOrNull() ?: return@collect
            if (head == lastFolderHistory.firstOrNull()) return@collect
            lastFolderHistory = history
            settings.recordFolderUsed(head)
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
