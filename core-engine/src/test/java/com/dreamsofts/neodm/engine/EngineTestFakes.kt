package com.dreamsofts.neodm.engine

import com.dreamsofts.neodm.data.BranchQueryBuilder
import com.dreamsofts.neodm.data.DataStoreEngineSettings
import com.dreamsofts.neodm.data.DownloadEntity
import com.dreamsofts.neodm.data.DownloadRepository
import com.dreamsofts.neodm.data.DownloadScheduleEntity
import com.dreamsofts.neodm.data.DownloadSort
import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.data.PromotionSnapshot
import com.dreamsofts.neodm.data.EngineSettings
import com.dreamsofts.neodm.data.ResumeRecord
import com.dreamsofts.neodm.data.SegmentEntity
import com.dreamsofts.neodm.data.SegmentState
import com.dreamsofts.neodm.network.ProbeClient
import com.dreamsofts.neodm.network.ProbeResult
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlin.reflect.KClass
import okhttp3.Call
import okhttp3.Callback
import okhttp3.EventListener
import okhttp3.MediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.Timeout
import com.dreamsofts.neodm.runtime.BufferPool

/** In-memory [EngineSettings] for engine tests (T006): the toggle defaults off and is set directly. */
class FakeEngineSettings(
    initial: Boolean = false,
) : EngineSettings {
    private val state = MutableStateFlow(initial)
    override val manyConnections: Flow<Boolean> = state
    override suspend fun setManyConnections(enabled: Boolean) {
        state.value = enabled
    }

    // Phase 2.5–2.13 keys (spec 008 T015): same defaults and clamp rule as
    // DataStoreEngineSettings, so tests observe the same behaviour.
    private val globalSpeedLimitBpsState = MutableStateFlow<Long?>(null)
    override val globalSpeedLimitBps: Flow<Long?> = globalSpeedLimitBpsState
    override suspend fun setGlobalSpeedLimitBps(bps: Long?) {
        globalSpeedLimitBpsState.value = when {
            bps == null || bps == 0L -> null
            bps < DataStoreEngineSettings.MIN_SPEED_LIMIT_BPS -> DataStoreEngineSettings.MIN_SPEED_LIMIT_BPS
            else -> bps
        }
    }

    private val fullSpeedWhenAwayState = MutableStateFlow(false)
    override val fullSpeedWhenAway: Flow<Boolean> = fullSpeedWhenAwayState
    override suspend fun setFullSpeedWhenAway(enabled: Boolean) {
        fullSpeedWhenAwayState.value = enabled
    }

    private val proxyHostState = MutableStateFlow<String?>(null)
    override val proxyHost: Flow<String?> = proxyHostState
    override suspend fun setProxyHost(host: String?) {
        proxyHostState.value = host
    }

    private val proxyPortState = MutableStateFlow<Int?>(null)
    override val proxyPort: Flow<Int?> = proxyPortState
    override suspend fun setProxyPort(port: Int?) {
        proxyPortState.value = port
    }

    private val proxyCredentialRefState = MutableStateFlow<String?>(null)
    override val proxyCredentialRef: Flow<String?> = proxyCredentialRefState
    override suspend fun setProxyCredentialRef(ref: String?) {
        proxyCredentialRefState.value = ref
    }

    private val proxyTypeState = MutableStateFlow<String?>(null)
    override val proxyType: Flow<String?> = proxyTypeState
    override suspend fun setProxyType(type: String?) {
        require(type == null || type == "http" || type == "socks") {
            "proxyType must be null, \"http\" or \"socks\", got '$type'"
        }
        proxyTypeState.value = type
    }

    private val wifiOnlyGlobalState = MutableStateFlow(false)
    override val wifiOnlyGlobal: Flow<Boolean> = wifiOnlyGlobalState
    override suspend fun setWifiOnlyGlobal(enabled: Boolean) {
        wifiOnlyGlobalState.value = enabled
    }

    private val allowMeteredGlobalState = MutableStateFlow(true)
    override val allowMeteredGlobal: Flow<Boolean> = allowMeteredGlobalState
    override suspend fun setAllowMeteredGlobal(enabled: Boolean) {
        allowMeteredGlobalState.value = enabled
    }

    // Phase 2.13 (T104): charging-only downloads, default off.
    private val chargingOnlyDownloadsState = MutableStateFlow(false)
    override val chargingOnlyDownloads: Flow<Boolean> = chargingOnlyDownloadsState
    override suspend fun setChargingOnlyDownloads(enabled: Boolean) {
        chargingOnlyDownloadsState.value = enabled
    }

    // Spec 025 G2 (§11): same defaults as DataStoreEngineSettings
    // (smart download ON, battery-saver pause OFF, clipboard OFF).
    private val smartDownloadState = MutableStateFlow(true)
    override val smartDownload: Flow<Boolean> = smartDownloadState
    override suspend fun setSmartDownload(enabled: Boolean) {
        smartDownloadState.value = enabled
    }

    private val pauseOnBatterySaverState = MutableStateFlow(false)
    override val pauseOnBatterySaver: Flow<Boolean> = pauseOnBatterySaverState
    override suspend fun setPauseOnBatterySaver(enabled: Boolean) {
        pauseOnBatterySaverState.value = enabled
    }

    private val clipboardCaptureState = MutableStateFlow(false)
    override val clipboardCapture: Flow<Boolean> = clipboardCaptureState
    override suspend fun setClipboardCapture(enabled: Boolean) {
        clipboardCaptureState.value = enabled
    }

    // Phase 2.8 (T079): ids of the last WorkManager chunk, for the boot
    // re-schedule. Same null-means-none rule as DataStoreEngineSettings.
    private val lastChunkDownloadIdsState = MutableStateFlow<String?>(null)
    override val lastChunkDownloadIds: Flow<String?> = lastChunkDownloadIdsState
    override suspend fun setLastChunkDownloadIds(ids: String?) {
        lastChunkDownloadIdsState.value = ids
    }

    // Phase 3 keys (spec 009 T008): same defaults and validation as
    // DataStoreEngineSettings, so tests observe the same behaviour.
    private val themeModeState = MutableStateFlow<String?>(null)
    override val themeMode: Flow<String?> = themeModeState
    override suspend fun setThemeMode(mode: String?) {
        require(mode == null || mode in setOf("light", "dark", "amoled", "material_you")) {
            "themeMode must be null, \"light\", \"dark\", \"amoled\" or \"material_you\", got '$mode'"
        }
        themeModeState.value = mode
    }

    private val liteModeState = MutableStateFlow(false)
    override val liteMode: Flow<Boolean> = liteModeState
    override suspend fun setLiteMode(enabled: Boolean) {
        liteModeState.value = enabled
    }

    private val analyticsOptInState = MutableStateFlow(false)
    override val analyticsOptIn: Flow<Boolean> = analyticsOptInState
    override suspend fun setAnalyticsOptIn(enabled: Boolean) {
        analyticsOptInState.value = enabled
    }

    private val crashReportingOptInState = MutableStateFlow(false)
    override val crashReportingOptIn: Flow<Boolean> = crashReportingOptInState
    override suspend fun setCrashReportingOptIn(enabled: Boolean) {
        crashReportingOptInState.value = enabled
    }

    private val appLockEnabledState = MutableStateFlow(false)
    override val appLockEnabled: Flow<Boolean> = appLockEnabledState
    override suspend fun setAppLockEnabled(enabled: Boolean) {
        appLockEnabledState.value = enabled
    }

    private val hideFilenamesOnLockscreenState = MutableStateFlow(false)
    override val hideFilenamesOnLockscreen: Flow<Boolean> = hideFilenamesOnLockscreenState
    override suspend fun setHideFilenamesOnLockscreen(enabled: Boolean) {
        hideFilenamesOnLockscreenState.value = enabled
    }

    private val autoDeleteEnabledState = MutableStateFlow(false)
    override val autoDeleteEnabled: Flow<Boolean> = autoDeleteEnabledState
    override suspend fun setAutoDeleteEnabled(enabled: Boolean) {
        autoDeleteEnabledState.value = enabled
    }

    private val autoDeleteDaysState = MutableStateFlow(30)
    override val autoDeleteDays: Flow<Int> = autoDeleteDaysState
    override suspend fun setAutoDeleteDays(days: Int) {
        require(days > 0) { "autoDeleteDays must be > 0, got $days" }
        autoDeleteDaysState.value = days
    }

    private val autoDeleteFilesOnlyState = MutableStateFlow(true)
    override val autoDeleteFilesOnly: Flow<Boolean> = autoDeleteFilesOnlyState
    override suspend fun setAutoDeleteFilesOnly(filesOnly: Boolean) {
        autoDeleteFilesOnlyState.value = filesOnly
    }

    private val conflictPolicyState = MutableStateFlow("RENAME")
    override val conflictPolicy: Flow<String> = conflictPolicyState
    override suspend fun setConflictPolicy(policy: String) {
        require(policy in setOf("RENAME", "OVERWRITE", "SKIP")) {
            "conflictPolicy must be RENAME, OVERWRITE or SKIP, got '$policy'"
        }
        conflictPolicyState.value = policy
    }

    private val bandwidthProfilesEnabledState = MutableStateFlow(false)
    override val bandwidthProfilesEnabled: Flow<Boolean> = bandwidthProfilesEnabledState
    override suspend fun setBandwidthProfilesEnabled(enabled: Boolean) {
        bandwidthProfilesEnabledState.value = enabled
    }

    private val daySpeedLimitBpsState = MutableStateFlow<Long?>(null)
    override val daySpeedLimitBps: Flow<Long?> = daySpeedLimitBpsState
    override suspend fun setDaySpeedLimitBps(bps: Long?) {
        daySpeedLimitBpsState.value = when {
            bps == null || bps == 0L -> null
            bps < DataStoreEngineSettings.MIN_SPEED_LIMIT_BPS -> DataStoreEngineSettings.MIN_SPEED_LIMIT_BPS
            else -> bps
        }
    }

    private val nightSpeedLimitBpsState = MutableStateFlow<Long?>(null)
    override val nightSpeedLimitBps: Flow<Long?> = nightSpeedLimitBpsState
    override suspend fun setNightSpeedLimitBps(bps: Long?) {
        nightSpeedLimitBpsState.value = when {
            bps == null || bps == 0L -> null
            bps < DataStoreEngineSettings.MIN_SPEED_LIMIT_BPS -> DataStoreEngineSettings.MIN_SPEED_LIMIT_BPS
            else -> bps
        }
    }

    private val nightStartHourState = MutableStateFlow(0)
    override val nightStartHour: Flow<Int> = nightStartHourState
    override suspend fun setNightStartHour(hour: Int) {
        require(hour in 0..23) { "nightStartHour must be 0..23, got $hour" }
        nightStartHourState.value = hour
    }

    private val nightEndHourState = MutableStateFlow(6)
    override val nightEndHour: Flow<Int> = nightEndHourState
    override suspend fun setNightEndHour(hour: Int) {
        require(hour in 0..23) { "nightEndHour must be 0..23, got $hour" }
        nightEndHourState.value = hour
    }

    private val dohEnabledState = MutableStateFlow(false)
    override val dohEnabled: Flow<Boolean> = dohEnabledState
    override suspend fun setDohEnabled(enabled: Boolean) {
        dohEnabledState.value = enabled
    }

    private val dohEndpointState = MutableStateFlow<String?>(null)
    override val dohEndpoint: Flow<String?> = dohEndpointState
    override suspend fun setDohEndpoint(endpoint: String?) {
        dohEndpointState.value = endpoint
    }

    // Phase 4 browser keys (spec 010): the interface gained them but
    // this fake did not — without them :core-engine test compilation
    // fails. Same defaults as DataStoreEngineSettings.
    private val browserEnabledState = MutableStateFlow(false)
    override val browserEnabled: Flow<Boolean> = browserEnabledState
    override suspend fun setBrowserEnabled(enabled: Boolean) {
        browserEnabledState.value = enabled
    }

    private val adBlockerEnabledState = MutableStateFlow(true)
    override val adBlockerEnabled: Flow<Boolean> = adBlockerEnabledState
    override suspend fun setAdBlockerEnabled(enabled: Boolean) {
        adBlockerEnabledState.value = enabled
    }

    private val searchEngineState = MutableStateFlow("google")
    override val searchEngine: Flow<String> = searchEngineState
    override suspend fun setSearchEngine(engine: String) {
        searchEngineState.value = engine
    }

    private val searchSuggestEnabledState = MutableStateFlow(false)
    override val searchSuggestEnabled: Flow<Boolean> = searchSuggestEnabledState
    override suspend fun setSearchSuggestEnabled(enabled: Boolean) {
        searchSuggestEnabledState.value = enabled
    }

    // B20 (CP-BRW-4, P1-BRW-7): Most Visited — default ON, Chrome
    // parity, same as DataStoreEngineSettings.
    private val mostVisitedEnabledState = MutableStateFlow(true)
    override val mostVisitedEnabled: Flow<Boolean> = mostVisitedEnabledState
    override suspend fun setMostVisitedEnabled(enabled: Boolean) {
        mostVisitedEnabledState.value = enabled
    }

    private val httpsOnlyModeState = MutableStateFlow(false)
    override val httpsOnlyMode: Flow<Boolean> = httpsOnlyModeState
    override suspend fun setHttpsOnlyMode(enabled: Boolean) {
        httpsOnlyModeState.value = enabled
    }

    private val dataSaverEnabledState = MutableStateFlow(false)
    override val dataSaverEnabled: Flow<Boolean> = dataSaverEnabledState
    override suspend fun setDataSaverEnabled(enabled: Boolean) {
        dataSaverEnabledState.value = enabled
    }

    // Spec 021 B-06 keys: same defaults and clamp rules as
    // DataStoreEngineSettings (dnt/gpc false, safe browsing true,
    // text size 50 clamped 0–150, homepage null when blank).
    private val dntEnabledState = MutableStateFlow(false)
    override val dntEnabled: Flow<Boolean> = dntEnabledState
    override suspend fun setDntEnabled(enabled: Boolean) {
        dntEnabledState.value = enabled
    }

    private val restoreTabsOnStartupState = MutableStateFlow(true)
    override val restoreTabsOnStartup: Flow<Boolean> = restoreTabsOnStartupState
    override suspend fun setRestoreTabsOnStartup(enabled: Boolean) {
        restoreTabsOnStartupState.value = enabled
    }

    // Spec 025 UX-11: the gesture override — same defaults as
    // DataStoreEngineSettings (on, 200 dp per edge).
    private val gestureLeftTopToBottomState = MutableStateFlow(true)
    override val gestureLeftTopToBottom: Flow<Boolean> = gestureLeftTopToBottomState
    override suspend fun setGestureLeftTopToBottom(enabled: Boolean) {
        gestureLeftTopToBottomState.value = enabled
    }

    private val gestureLeftHeightDpState = MutableStateFlow(200)
    override val gestureLeftHeightDp: Flow<Int> = gestureLeftHeightDpState
    override suspend fun setGestureLeftHeightDp(dp: Int) {
        gestureLeftHeightDpState.value = dp.coerceIn(0, 999)
    }

    private val gestureRightTopToBottomState = MutableStateFlow(true)
    override val gestureRightTopToBottom: Flow<Boolean> = gestureRightTopToBottomState
    override suspend fun setGestureRightTopToBottom(enabled: Boolean) {
        gestureRightTopToBottomState.value = enabled
    }

    private val gestureRightHeightDpState = MutableStateFlow(200)
    override val gestureRightHeightDp: Flow<Int> = gestureRightHeightDpState
    override suspend fun setGestureRightHeightDp(dp: Int) {
        gestureRightHeightDpState.value = dp.coerceIn(0, 999)
    }

    private val gpcEnabledState = MutableStateFlow(false)
    override val gpcEnabled: Flow<Boolean> = gpcEnabledState
    override suspend fun setGpcEnabled(enabled: Boolean) {
        gpcEnabledState.value = enabled
    }

    private val safeBrowsingEnabledState = MutableStateFlow(true)
    override val safeBrowsingEnabled: Flow<Boolean> = safeBrowsingEnabledState
    override suspend fun setSafeBrowsingEnabled(enabled: Boolean) {
        safeBrowsingEnabledState.value = enabled
    }

    private val browserTextSizeState = MutableStateFlow(50)
    override val browserTextSize: Flow<Int> = browserTextSizeState
    override suspend fun setBrowserTextSize(offset: Int) {
        browserTextSizeState.value = offset.coerceIn(0, 150)
    }

    private val homepageUrlState = MutableStateFlow<String?>(null)
    override val homepageUrl: Flow<String?> = homepageUrlState
    override suspend fun setHomepageUrl(url: String?) {
        homepageUrlState.value = url?.trim()?.takeIf { it.isNotBlank() }
    }

    private val defaultUaProfileState = MutableStateFlow<String?>(null)
    override val defaultUaProfile: Flow<String?> = defaultUaProfileState
    override suspend fun setDefaultUaProfile(profile: String?) {
        defaultUaProfileState.value = profile
    }

    // Beta keys (spec 014, Settings lane): same defaults and clamp
    // rules as DataStoreEngineSettings.
    private val warnBeforeDataState = MutableStateFlow(true)
    override val warnBeforeData: Flow<Boolean> = warnBeforeDataState
    override suspend fun setWarnBeforeData(enabled: Boolean) {
        warnBeforeDataState.value = enabled
    }

    private val stopOnRoamingState = MutableStateFlow(true)
    override val stopOnRoaming: Flow<Boolean> = stopOnRoamingState
    override suspend fun setStopOnRoaming(enabled: Boolean) {
        stopOnRoamingState.value = enabled
    }

    private val askBeforeRemoveState = MutableStateFlow(true)
    override val askBeforeRemove: Flow<Boolean> = askBeforeRemoveState
    override suspend fun setAskBeforeRemove(enabled: Boolean) {
        askBeforeRemoveState.value = enabled
    }

    private val dailyMobileDataCapBytesState = MutableStateFlow<Long?>(null)
    override val dailyMobileDataCapBytes: Flow<Long?> = dailyMobileDataCapBytesState
    override suspend fun setDailyMobileDataCapBytes(bytes: Long?) {
        dailyMobileDataCapBytesState.value = if (bytes == null || bytes <= 0L) null else bytes
    }

    private val dailyMobileBytesUsedState = MutableStateFlow(0L)
    override val dailyMobileBytesUsed: Flow<Long> = dailyMobileBytesUsedState
    override suspend fun setDailyMobileBytesUsed(bytes: Long) {
        require(bytes >= 0L) { "dailyMobileBytesUsed must be >= 0, got $bytes" }
        dailyMobileBytesUsedState.value = bytes
    }

    private val dailyMobileBytesDateState = MutableStateFlow<String?>(null)
    override val dailyMobileBytesDate: Flow<String?> = dailyMobileBytesDateState
    override suspend fun setDailyMobileBytesDate(date: String?) {
        dailyMobileBytesDateState.value = date
    }

    // Spec 025 Batch G1 (§9 + UX-10/21/22/27): same defaults as
    // DataStoreEngineSettings (skip-editor OFF, bottom progress OFF,
    // floating button OFF, battery prompt not dismissed, no SAF
    // folder, no saved folders, empty folder history, no token).
    private val skipDownloadEditorGlobalState = MutableStateFlow(false)
    override val skipDownloadEditorGlobal: Flow<Boolean> = skipDownloadEditorGlobalState
    override suspend fun setSkipDownloadEditorGlobal(enabled: Boolean) {
        skipDownloadEditorGlobalState.value = enabled
    }

    // Spec 025 §4/§9 (gap fix 2026-12-03, Gap 14): same default as
    // DataStoreEngineSettings (blocked-download notice ON).
    private val showBlockedDownloadNoticeState = MutableStateFlow(true)
    override val showBlockedDownloadNotice: Flow<Boolean> = showBlockedDownloadNoticeState
    override suspend fun setShowBlockedDownloadNotice(enabled: Boolean) {
        showBlockedDownloadNoticeState.value = enabled
    }

    private val showDownloadProgressAtBottomState = MutableStateFlow(false)
    override val showDownloadProgressAtBottom: Flow<Boolean> = showDownloadProgressAtBottomState
    override suspend fun setShowDownloadProgressAtBottom(enabled: Boolean) {
        showDownloadProgressAtBottomState.value = enabled
    }

    private val showFloatingDownloadButtonState = MutableStateFlow(false)
    override val showFloatingDownloadButton: Flow<Boolean> = showFloatingDownloadButtonState
    override suspend fun setShowFloatingDownloadButton(enabled: Boolean) {
        showFloatingDownloadButtonState.value = enabled
    }

    private val batteryPromptDismissedState = MutableStateFlow(false)
    override val batteryPromptDismissed: Flow<Boolean> = batteryPromptDismissedState
    override suspend fun setBatteryPromptDismissed(dismissed: Boolean) {
        batteryPromptDismissedState.value = dismissed
    }

    private val safDownloadFolderUriState = MutableStateFlow<String?>(null)
    override val safDownloadFolderUri: Flow<String?> = safDownloadFolderUriState
    override suspend fun setSafDownloadFolderUri(uri: String?) {
        safDownloadFolderUriState.value = uri
    }

    private val downloadFolderPrimaryState = MutableStateFlow<String?>(null)
    override val downloadFolderPrimary: Flow<String?> = downloadFolderPrimaryState
    override suspend fun setDownloadFolderPrimary(folder: String?) {
        downloadFolderPrimaryState.value = folder
    }

    private val downloadFolderSecondaryState = MutableStateFlow<String?>(null)
    override val downloadFolderSecondary: Flow<String?> = downloadFolderSecondaryState
    override suspend fun setDownloadFolderSecondary(folder: String?) {
        downloadFolderSecondaryState.value = folder
    }

    private val folderHistoryState = MutableStateFlow<List<String>>(emptyList())
    override val folderHistory: Flow<List<String>> = folderHistoryState
    override suspend fun recordFolderUsed(folder: String) {
        folderHistoryState.value = (listOf(folder) + folderHistoryState.value)
            .distinct().take(10)
    }

    private val megaTokenState = MutableStateFlow<String?>(null)
    override val megaToken: Flow<String?> = megaTokenState
    override suspend fun setMegaToken(token: String?) {
        megaTokenState.value = token
    }
}

/** Probe that always returns [result] (T027 fakes). */
class FakeProbeClient(
    private val result: ProbeResult,
) : ProbeClient {
    /** The headers of the last probe call (Phase 3.14, T096: proves Referer reaches the probe). */
    var lastHeaders: Map<String, String> = emptyMap()
        private set

    override suspend fun probe(url: String, headers: Map<String, String>): ProbeResult {
        lastHeaders = headers
        return result
    }
}

/**
 * Fake connectivity source for the 2.11 network-policy tests (spec 008
 * T062/T064/T066/T068): the test drives [snapshot] directly — loss,
 * Wi-Fi → mobile, metered/unmetered, captive portal — and the engine's
 * re-evaluation loop reacts exactly as it would to the real
 * `ConnectivityManager` observer. Starts connected on unmetered Wi-Fi
 * with no portal (the permissive default: every rule allows).
 */
class FakeNetworkPolicy(
    initial: ConnectivitySnapshot = ConnectivitySnapshot(
        isConnected = true,
        isWifi = true,
        isMetered = false,
        isCaptivePortal = false,
    ),
) : NetworkPolicy {
    private val state = MutableStateFlow(initial)
    override val snapshot: StateFlow<ConnectivitySnapshot> = state

    /** Replaces the whole snapshot (one emission, one re-evaluation). */
    fun setSnapshot(snapshot: ConnectivitySnapshot) {
        state.value = snapshot
    }

    /** Drives one field, keeping the others (the common test flips). */
    fun setConnected(connected: Boolean) {
        state.value = state.value.copy(isConnected = connected)
    }

    fun setWifi(wifi: Boolean) {
        state.value = state.value.copy(isWifi = wifi)
    }

    fun setMetered(metered: Boolean) {
        state.value = state.value.copy(isMetered = metered)
    }

    fun setCaptivePortal(portal: Boolean) {
        state.value = state.value.copy(isCaptivePortal = portal)
    }

    /** Beta (roaming policy): drives the roaming signal (the active network is roaming). */
    fun setRoaming(roaming: Boolean) {
        state.value = state.value.copy(isRoaming = roaming)
    }
}


/**
 * Fake [Call.Factory] serving deterministic bytes (T027, T032a).
 *
 * Parses the request's `Range: bytes=A-B` (open-ended `bytes=A-` means to
 * the end of the file) and answers 206 with that slice of the
 * deterministic stream (byte at offset `i` is `(i + generation - 1) mod
 * 256`, as in [FakeHarness]). No Range header → 200 with the whole file.
 *
 * Concurrency tracking: [inFlight] counts calls inside [execute];
 * [maxObserved] is the high-water mark; each call holds its worker
 * thread for [holdMs] so overlapping starts are observable. With a
 * cached (unbounded) worker dispatcher all N workers overlap; with a
 * 64-thread dispatcher the mark caps at 64 — that is what T027 proves.
 */
class DeterministicCallFactory(
    private val totalBytes: Long,
    private val generation: Int = 1,
    private val holdMs: Long = 200,
) : Call.Factory {
    val inFlight = AtomicInteger(0)
    val maxObserved = AtomicInteger(0)
    val started = AtomicInteger(0)

    override fun newCall(request: Request): Call {
        val rangeHeader = request.header("Range")
        val (start, end) = parseRange(rangeHeader)
        val status = if (rangeHeader == null) 200 else 206
        return FakeCall(request) {
            val current = inFlight.incrementAndGet()
            maxObserved.updateAndGet { maxOf(it, current) }
            started.incrementAndGet()
            try {
                // Hold the worker thread so concurrently-launched workers
                // overlap; check cancellation in slices, never sleep past it.
                var remaining = holdMs
                while (remaining > 0) {
                    val slice = minOf(remaining, 25)
                    Thread.sleep(slice)
                    remaining -= slice
                }
                val length = (end - start + 1).toInt()
                val bytes = ByteArray(length) { i ->
                    FakeHarness.deterministicByte(start + i, generation)
                }
                val body = object : ResponseBody() {
                    override fun contentType(): MediaType? = null
                    override fun contentLength(): Long = bytes.size.toLong()
                    override fun source(): BufferedSource = Buffer().write(bytes)
                }
                val builder = Response.Builder()
                    .request(request)
                    .protocol(Protocol.HTTP_1_1)
                    .code(status)
                    .message(if (status == 206) "Partial Content" else "OK")
                    .header("Content-Length", length.toString())
                    .body(body)
                if (status == 206) {
                    builder.header("Content-Range", "bytes $start-$end/$totalBytes")
                }
                builder.build()
            } finally {
                inFlight.decrementAndGet()
            }
        }
    }

    private fun parseRange(header: String?): Pair<Long, Long> {
        if (header == null) return 0L to (totalBytes - 1)
        val spec = header.trim().removePrefix("bytes=").trim()
        val dash = spec.indexOf('-')
        val start = spec.substring(0, dash).trim().toLong()
        val endText = spec.substring(dash + 1).trim()
        val end = if (endText.isEmpty()) totalBytes - 1 else endText.toLong()
        return start to minOf(end, totalBytes - 1)
    }
}

/** Minimal [Call] whose [execute] runs [executeBlock]; [enqueue] is unsupported. */
class FakeCall(
    private val request: Request,
    private val executeBlock: () -> Response,
) : Call {
    @Volatile
    private var executed = false

    @Volatile
    private var canceled = false

    override fun request(): Request = request

    override fun execute(): Response {
        check(!executed) { "call already executed" }
        executed = true
        if (canceled) throw java.io.IOException("Canceled")
        return executeBlock()
    }

    override fun enqueue(responseCallback: Callback): Unit =
        throw UnsupportedOperationException("FakeCall does not support enqueue")

    override fun cancel() {
        canceled = true
    }

    override fun isExecuted(): Boolean = executed
    override fun isCanceled(): Boolean = canceled
    override fun timeout(): Timeout = Timeout.NONE
    override fun clone(): Call = FakeCall(request, executeBlock)

    // OkHttp 5.x Call members (no tags/listeners are stored by this fake).
    override fun addEventListener(eventListener: EventListener) = Unit

    override fun <T : Any> tag(type: KClass<T>): T? = null

    override fun <T> tag(type: Class<out T>): T? = null

    override fun <T : Any> tag(type: KClass<T>, computeIfAbsent: () -> T): T = computeIfAbsent()

    override fun <T : Any> tag(type: Class<T>, computeIfAbsent: () -> T): T = computeIfAbsent()
}

/**
 * In-memory [DownloadRepository] for engine unit tests (Room cannot run
 * in a JVM unit test). Behaves like the Room implementation: validation
 * on write, checkpoint updates download + segment together, `observe`
 * flows update on every write.
 *
 * [events] records write operations in order (`"commit:<id>:<bytes>"`)
 * so the durability-ordering test can prove fsync precedes the commit.
 *
 * Thread-safety: Phase 2.1 runs N segment workers that checkpoint
 * concurrently, so every mutating method is guarded by [lock] (the Room
 * implementation serializes the same way inside its transactions).
 */
class InMemoryRepository(
    val events: MutableList<String> = mutableListOf(),
) : DownloadRepository {
    private val lock = Any()
    private val downloads = mutableMapOf<Long, DownloadEntity>()
    private val segments = mutableMapOf<Long, SegmentEntity>()
    private val nextDownloadId = AtomicLong(1)
    private val nextSegmentId = AtomicLong(1)
    private val allFlow = MutableStateFlow<List<DownloadEntity>>(emptyList())

    private fun refresh() {
        allFlow.value = downloads.values.sortedByDescending { it.createdAt }
    }

    override fun observe(id: Long): Flow<DownloadEntity?> =
        allFlow.map { list -> list.firstOrNull { it.id == id } }

    override suspend fun get(id: Long): DownloadEntity? = synchronized(lock) { downloads[id] }

    override fun observeAll(): Flow<List<DownloadEntity>> = allFlow

    override fun observeBranch(
        statuses: Set<DownloadStatus>?,
        sort: DownloadSort,
        groupByQueue: Boolean,
            reversed: Boolean,
    ): Flow<List<DownloadEntity>> =
        allFlow.map { BranchQueryBuilder.applyInMemory(it, statuses, sort, groupByQueue, reversed) }

    override suspend fun getBranch(
        statuses: Set<DownloadStatus>?,
        sort: DownloadSort,
        groupByQueue: Boolean,
            reversed: Boolean,
    ): List<DownloadEntity> = synchronized(lock) {
        BranchQueryBuilder.applyInMemory(downloads.values.toList(), statuses, sort, groupByQueue, reversed)
    }

    override suspend fun getByStatus(status: DownloadStatus): List<DownloadEntity> =
        synchronized(lock) { downloads.values.filter { it.status == status } }

    override suspend fun getByStatuses(statuses: List<DownloadStatus>): List<DownloadEntity> =
        synchronized(lock) { downloads.values.filter { it.status in statuses } }

    override suspend fun getPartPaths(): Set<String> =
        synchronized(lock) { downloads.values.map { it.partPath }.toSet() }

    // Phase 3.2 (History): same filter as getByStatuses — the fake has
    // no separate history table; the row set IS the history.
    override suspend fun getHistoryByStatuses(statuses: List<DownloadStatus>): List<DownloadEntity> =
        synchronized(lock) { downloads.values.filter { it.status in statuses } }

    override suspend fun getByQueueAndStatuses(
        queueId: Long?,
        statuses: List<DownloadStatus>,
    ): List<DownloadEntity> =
        synchronized(lock) {
            downloads.values.filter { it.queueId == queueId && it.status in statuses }
        }

    override suspend fun getPromotionSnapshot(queueId: Long?): PromotionSnapshot =
        synchronized(lock) {
            val queued = downloads.values
                .filter { it.status == DownloadStatus.QUEUED && it.queueId == queueId }
                .sortedWith(
                    compareByDescending<DownloadEntity> { it.priority }.thenBy { it.createdAt },
                )
            val running = downloads.values.count {
                it.status == DownloadStatus.RUNNING && it.queueId == queueId
            }
            PromotionSnapshot(queued, running)
        }

    override suspend fun insert(download: DownloadEntity): Long = synchronized(lock) {
        com.dreamsofts.neodm.data.DownloadValidation.validate(download)
        val id = nextDownloadId.getAndIncrement()
        downloads[id] = download.copy(id = id)
        refresh()
        id
    }

    override suspend fun update(download: DownloadEntity) {
        synchronized(lock) {
            com.dreamsofts.neodm.data.DownloadValidation.validate(download)
            downloads[download.id] = download
            refresh()
        }
    }

    override suspend fun clearRetriedInSession() {
        synchronized(lock) {
            for ((id, row) in downloads) {
                if (row.retriedInSession) downloads[id] = row.copy(retriedInSession = false)
            }
            refresh()
        }
    }

    // Spec 025 G2 (§26): the in-memory resume record store — same
    // contract as the Room table (one record per download id).
    private val resumeRecords = mutableMapOf<Long, ResumeRecord>()

    override suspend fun getResumeRecord(downloadId: Long): ResumeRecord? =
        synchronized(lock) { resumeRecords[downloadId] }

    override suspend fun getBySystemDownloadId(systemDownloadId: Long): DownloadEntity? =
        synchronized(lock) { downloads.values.firstOrNull { it.systemDownloadId == systemDownloadId } }

    override suspend fun upsertResumeRecord(record: ResumeRecord) {
        synchronized(lock) { resumeRecords[record.downloadId] = record }
    }

    override suspend fun deleteResumeRecord(downloadId: Long) {
        synchronized(lock) { resumeRecords.remove(downloadId) }
    }

    // Spec 025 UX-15: the in-memory schedule store — same contract as
    // the Room table (one row per download id; id 0 = the global
    // default). The flow replays on every write, like [allFlow].
    private val schedules = mutableMapOf<Long, DownloadScheduleEntity>()
    private val schedulesFlow = MutableStateFlow<List<DownloadScheduleEntity>>(emptyList())

    private fun refreshSchedules() {
        schedulesFlow.value = schedules.values.toList()
    }

    override suspend fun getSchedule(downloadId: Long): DownloadScheduleEntity? =
        synchronized(lock) { schedules[downloadId] }

    override suspend fun upsertSchedule(entity: DownloadScheduleEntity) {
        synchronized(lock) { schedules[entity.downloadId] = entity }
        refreshSchedules()
    }

    override suspend fun deleteSchedule(downloadId: Long) {
        synchronized(lock) { schedules.remove(downloadId) }
        refreshSchedules()
    }

    override fun observeSchedules(): Flow<List<DownloadScheduleEntity>> = schedulesFlow

    override suspend fun setSpeedLimitBytesPerSec(id: Long, bytesPerSec: Long?, nowMs: Long) {
        synchronized(lock) {
            val row = downloads[id] ?: return
            downloads[id] = row.copy(speedLimitBytesPerSec = bytesPerSec, updatedAt = nowMs)
            refresh()
        }
    }

    override suspend fun setDownloadedBytes(id: Long, downloadedBytes: Long, nowMs: Long) {
        synchronized(lock) {
            val row = downloads[id] ?: return
            downloads[id] = row.copy(downloadedBytes = downloadedBytes, updatedAt = nowMs)
            refresh()
        }
    }

    override suspend fun setStatus(id: Long, status: DownloadStatus, nowMs: Long) {
        synchronized(lock) {
            val row = downloads[id] ?: return
            downloads[id] = row.copy(status = status, updatedAt = nowMs)
            refresh()
        }
    }

    override suspend fun setPriority(id: Long, priority: Int, nowMs: Long) {
        synchronized(lock) {
            val row = downloads[id] ?: return
            downloads[id] = row.copy(priority = priority, updatedAt = nowMs)
        }
    }

    override suspend fun setNextRetryAt(id: Long, nextRetryAt: Long?, nowMs: Long) {
        synchronized(lock) {
            val row = downloads[id] ?: return
            downloads[id] = row.copy(nextRetryAt = nextRetryAt, updatedAt = nowMs)
        }
    }

    override suspend fun insertSegment(segment: SegmentEntity): Long = synchronized(lock) {
        val id = nextSegmentId.getAndIncrement()
        segments[id] = segment.copy(id = id)
        id
    }

    override suspend fun getSegments(downloadId: Long): List<SegmentEntity> =
        synchronized(lock) { segments.values.filter { it.downloadId == downloadId } }

    override suspend fun updateSegment(segment: SegmentEntity) {
        synchronized(lock) { segments[segment.id] = segment }
    }

    override suspend fun checkpoint(
        downloadId: Long,
        segmentId: Long,
        downloadedBytes: Long,
        now: Long,
    ) {
        // One-segment case of checkpointSegments: the batched sum equals
        // the single segment's value, so Phase 1 semantics are unchanged.
        checkpointSegments(downloadId, mapOf(segmentId to downloadedBytes), now)
    }

    /**
     * Same batched-sum semantics as the Room implementation: every listed
     * segment is updated, then the download total is the sum of ALL its
     * segments. One `"commit:<id>:<total>"` event per call — identical to
     * the old single-segment behaviour for one-segment downloads.
     */
    override suspend fun checkpointSegments(
        downloadId: Long,
        checkpoints: Map<Long, Long>,
        now: Long,
    ) {
        synchronized(lock) {
            for ((segmentId, downloadedBytes) in checkpoints) {
                segments[segmentId]?.let {
                    segments[segmentId] = it.copy(downloadedBytes = downloadedBytes)
                }
            }
            val total = segments.values
                .filter { it.downloadId == downloadId }
                .sumOf { it.downloadedBytes }
            events.add("commit:$downloadId:$total")
            downloads[downloadId]?.let {
                downloads[downloadId] = it.copy(downloadedBytes = total, updatedAt = now)
            }
            refresh()
        }
    }

    /**
     * Phase 2.3: same completion semantics as the Room implementation —
     * the segment row is DONE with its final bytes and the download total
     * is the segment sum, in one `synchronized` block (no partial state).
     */
    override suspend fun completeSegment(
        downloadId: Long,
        segmentId: Long,
        downloadedBytes: Long,
        now: Long,
    ) {
        synchronized(lock) {
            segments[segmentId]?.let {
                segments[segmentId] = it.copy(downloadedBytes = downloadedBytes, state = SegmentState.DONE)
            }
            val total = segments.values
                .filter { it.downloadId == downloadId }
                .sumOf { it.downloadedBytes }
            // A completion commit is a commit: record it like
            // checkpointSegments does, so the durability-ordering test
            // (ResumeTest, FR-035) still sees the commit the engine's
            // completion path now routes through completeSegment (T016).
            events.add("commit:$downloadId:$total")
            downloads[downloadId]?.let {
                downloads[downloadId] = it.copy(downloadedBytes = total, updatedAt = now)
            }
            refresh()
        }
    }

    /**
     * Phase 2.2: same split semantics as the Room implementation
     * (data-model.md split operation) — DONE victim aborts with null,
     * otherwise the victim is shortened, the stolen half is inserted with
     * the fresh index, and the download total is the segment sum. The
     * in-memory map is one `synchronized` block, so there is no partial
     * state to roll back; the [splitSegmentFailure] hook throws BEFORE
     * any write (T032: this proves the supervisor's throw-handling and
     * relaunch only — transaction atomicity itself is proven by T006a
     * against the real Room database).
     */
    var splitSegmentFailure: (() -> Unit)? = null

    override suspend fun splitSegment(
        downloadId: Long,
        victimId: Long,
        splitPoint: Long,
        newSegmentIndex: Int,
        now: Long,
    ): Long? {
        synchronized(lock) {
            splitSegmentFailure?.invoke()
            val victim = segments.values.firstOrNull {
                it.downloadId == downloadId && it.id == victimId
            } ?: return null
            if (victim.state == SegmentState.DONE) return null
            val oldEnd = victim.endByte ?: return null
            val newVictimLength = splitPoint - victim.startByte
            segments[victim.id] = victim.copy(
                endByte = splitPoint - 1,
                state = if (victim.downloadedBytes == newVictimLength) {
                    SegmentState.DONE
                } else {
                    SegmentState.RUNNING
                },
            )
            val id = nextSegmentId.getAndIncrement()
            segments[id] = SegmentEntity(
                downloadId = downloadId,
                segmentIndex = newSegmentIndex,
                startByte = splitPoint,
                endByte = oldEnd,
                downloadedBytes = 0,
                state = SegmentState.PENDING,
            ).copy(id = id)
            val total = segments.values
                .filter { it.downloadId == downloadId }
                .sumOf { it.downloadedBytes }
            downloads[downloadId]?.let {
                downloads[downloadId] = it.copy(downloadedBytes = total, updatedAt = now)
            }
            refresh()
            return id
        }
    }

    override suspend fun delete(id: Long) {
        synchronized(lock) {
            downloads.remove(id)
            // Spec 025 G2 (§26): the resume record dies with its row.
            resumeRecords.remove(id)
            refresh()
        }
    }

    override suspend fun replaceSegments(
        downloadId: Long,
        segments: List<SegmentEntity>,
        now: Long,
    ) {
        synchronized(lock) {
            this.segments.entries.removeAll { it.value.downloadId == downloadId }
            for (segment in segments) {
                val id = nextSegmentId.getAndIncrement()
                this.segments[id] = segment.copy(id = id)
            }
            downloads[downloadId]?.let {
                downloads[downloadId] = it.copy(downloadedBytes = 0, updatedAt = now)
            }
            refresh()
        }
    }
}

/** Fake publisher: copies the `.part` to a plain file and SHA-256s it (no MediaStore on the JVM). */
class FakePublisher(
    private val publishedDir: File,
    /**
     * Phase 2.13 (T101): the pool the copy reads through — the kit
     * passes its pool, so the publish path is pooled in tests too.
     * Null keeps the plain-allocation fallback (direct constructions).
     */
    private val bufferPool: BufferPool? = null,
) : Publisher {
    /** When set, publish throws this reason instead of succeeding. */
    var failWith: String? = null

    override suspend fun publish(
        partFile: File,
        fileName: String,
        mimeType: String?,
        totalBytes: Long?,
        expectedHash: String?,
        onPendingEntry: (suspend (String) -> Unit)?,
        relativePath: String,
        onProgress: ((copiedBytes: Long, totalBytes: Long?) -> Unit)?,
    ): PublishResult {
        // Phase 3.2 (T024): the fake's root IS the `Download/` folder,
        // so the default path stays flat (every pre-3.2 assertion that
        // reads `File(publishedDir, name)` keeps passing) and only the
        // part below `Download/` nests — `Download/Documents` →
        // `publishedDir/Documents`, `Music` → `publishedDir/Music`.
        // That mirrors the real publisher's layout exactly.
        val folder = fakeFolderFor(relativePath).apply { mkdirs() }
        val finalName = resolveCollision(fileName, relativePath)
        val outFile = File(folder, finalName)
        val uri = outFile.toURI().toString()
        onPendingEntry?.invoke(uri)
        try {
            val hashes = outFile.outputStream().use { out ->
                partFile.inputStream().use { input ->
                    // B16 (CP-ENG-3, P2-ENG-2): the publish progress
                    // hook rides the same single pass as the real
                    // publisher (see PublishStream.copyWithHashes).
                    PublishStream.copyWithHashes(
                        input, out, totalBytes, expectedHash, bufferPool,
                        onProgress = onProgress?.let { progress ->
                            { copied: Long -> progress(copied, totalBytes) }
                        },
                    )
                }
            }
            failWith?.let { throw PublishException(it) }
            return PublishResult(uri, hashes.actualHash, finalName, hashes.partialHash)
        } catch (e: PublishException) {
            outFile.delete()
            throw e
        } catch (_: Exception) {
            // Phase 2.7 (T040 audit): the output file is deleted on ANY
            // publish failure, not only PublishException — an IOException
            // mid-copy used to leave a half-written file behind. (The
            // real MediaStorePublisher already had both catch arms.)
            outFile.delete()
            throw PublishException("PUBLISH_FAILED")
        }
    }

    override suspend fun deletePending(uri: String) {
        try {
            File(java.net.URI(uri)).delete()
        } catch (_: Exception) {
        }
    }

    override suspend fun deleteByDisplayName(fileName: String, relativePath: String) {
        try {
            File(fakeFolderFor(relativePath), fileName).delete()
        } catch (_: Exception) {
        }
    }

    /**
     * Phase 3.2 (T024): maps a MediaStore relative path onto the fake
     * tree. The fake root IS `Download/`, so the default path is the
     * root itself and only the part below `Download/` (or a different
     * top-level folder like `Music`/`Movies`) becomes a subfolder.
     */
    private fun fakeFolderFor(relativePath: String): File {
        val normalized = normalizeRelativePath(relativePath)
        val sub = normalized.removePrefix("Download/").trimEnd('/')
        return if (sub.isEmpty()) publishedDir else File(publishedDir, sub)
    }

    override suspend fun resolveCollision(fileName: String, relativePath: String): String {
        val folder = fakeFolderFor(relativePath)
        if (!File(folder, fileName).exists()) return fileName
        val dot = fileName.lastIndexOf('.')
        val (base, ext) = if (dot <= 0) fileName to "" else fileName.substring(0, dot) to fileName.substring(dot + 1)
        var n = 1
        while (true) {
            val candidate = if (ext.isEmpty()) "$base ($n)" else "$base ($n).$ext"
            if (!File(folder, candidate).exists()) return candidate
            n++
        }
    }
}

/** Fake preflight: plenty of space unless [availableBytes] is set low. */
class FakeSpacePreflight(
    var availableBytes: Long = Long.MAX_VALUE,
) : SpacePreflight {
    override fun check(partDir: File, totalBytes: Long?): PreflightResult {
        if (totalBytes == null) return PreflightResult.UnknownLength
        val required = if (totalBytes > Long.MAX_VALUE / 2) Long.MAX_VALUE else totalBytes * 2
        return if (availableBytes >= required) PreflightResult.Ok
        else PreflightResult.Insufficient(required, availableBytes)
    }

    override fun availableBytes(partDir: File): Long = availableBytes
}

/** SegmentWriter that records every force() into [events] (durability-ordering test). */
class RecordingSegmentWriter(
    file: File,
    private val events: MutableList<String>,
    fsyncEnabled: Boolean = true,
) : SegmentWriter(file, fsyncEnabled) {
    override fun force() {
        events.add("force")
        super.force()
    }
}
