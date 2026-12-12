package com.dreamsofts.neodm.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * Engine settings (FR-020): persistent engine toggles read by the engine.
 * The engine reads the [Flow] and reacts to changes; only the UI (Settings)
 * writes through the setters.
 *
 * Phase 2.5–2.13 keys (data-model.md §1.5): the global speed cap, the
 * full-speed-when-away bypass, the global proxy, and the global network
 * rules. The per-download counterparts live on the row.
 */
interface EngineSettings {
    /** "Many connections" advanced toggle (FR-020): true lifts the per-file connection cap to 128. */
    val manyConnections: Flow<Boolean>

    suspend fun setManyConnections(enabled: Boolean)

    /** Global speed cap, bytes/sec (Phase 2.5, FR-506). Null = unlimited. */
    val globalSpeedLimitBps: Flow<Long?>

    /**
     * Sets the global cap. Values below 1024 clamp to 1024; 0 is stored as
     * null (unlimited) — a stored cap always equals the enforced cap.
     */
    suspend fun setGlobalSpeedLimitBps(bps: Long?)

    /** Full-speed-when-away bypass (Phase 2.5, FR-512). Default false: a cap the user set is a promise, and lifting it at screen-off must be opt-in. */
    val fullSpeedWhenAway: Flow<Boolean>

    suspend fun setFullSpeedWhenAway(enabled: Boolean)

    /** Global proxy host (Phase 2.10, FR-1003). Null = no global proxy. */
    val proxyHost: Flow<String?>

    suspend fun setProxyHost(host: String?)

    /** Global proxy port. Null = no global proxy. */
    val proxyPort: Flow<Int?>

    suspend fun setProxyPort(port: Int?)

    /** Opaque credential reference for the global proxy (Phase 2.10, FR-1004). Never a credential value. */
    val proxyCredentialRef: Flow<String?>

    suspend fun setProxyCredentialRef(ref: String?)

    /**
     * Global proxy kind (Phase 2.10, FR-1001): `"http"` or `"socks"`.
     * Null = `"http"` (the default). This key exists because the
     * artifacts define host/port/ref for the proxy but no kind — yet
     * both kinds must be provable (T055): the kind is a property of
     * the configured proxy server, and a per-download override
     * (host/port/ref only, FR-1003) inherits it. Only the UI (Phase 3)
     * writes it; the engine reads it live per download.
     */
    val proxyType: Flow<String?>

    suspend fun setProxyType(type: String?)

    /**
     * Global Wi-Fi-only rule (Phase 2.11, FR-1103). Default true
     * (sim run 1, S12: the owner's standing decision keeps the
     * Wi-Fi-only rule — a fresh install pauses on mobile data,
     * matching `NeoState.pauseOnMobile`'s default and the Settings
     * footer "Wi-Fi only").
     */
    val wifiOnlyGlobal: Flow<Boolean>

    suspend fun setWifiOnlyGlobal(enabled: Boolean)

    /** Global metered permission (Phase 2.11, FR-1104). Default true. */
    val allowMeteredGlobal: Flow<Boolean>

    suspend fun setAllowMeteredGlobal(enabled: Boolean)

    /**
     * Charging-only downloads (Phase 2.13, FR-1305): when on, new
     * downloads start only while the device is charging; a running
     * download is never stopped by it (only new starts are gated).
     * Default false. Only the UI (Phase 3 Settings) writes it; the
     * engine reads it live.
     */
    val chargingOnlyDownloads: Flow<Boolean>

    suspend fun setChargingOnlyDownloads(enabled: Boolean)

    /**
     * Spec 025 G2 (§11): "smart download" — resume interrupted
     * downloads after a boot/kill (1DM's `idm_pref_smart_download`).
     * Default true: the boot receiver re-queues interrupted rows and
     * the service reconciles on start. Off = boot never touches the
     * queue (the rows rest PAUSED until the user resumes them).
     */
    val smartDownload: Flow<Boolean>

    suspend fun setSmartDownload(enabled: Boolean)

    /**
     * Spec 025 G2 (§11): pause running downloads when the battery
     * saver turns on. Default false — off unless the user opts in.
     */
    val pauseOnBatterySaver: Flow<Boolean>

    suspend fun setPauseOnBatterySaver(enabled: Boolean)

    /**
     * Spec 025 G2 (§11): clipboard capture — offer a download when
     * a URL is copied (foreground only; Android 10+ forbids
     * background clipboard reads, so the listener only ever fires
     * while the app is foregrounded). Default false.
     */
    val clipboardCapture: Flow<Boolean>

    suspend fun setClipboardCapture(enabled: Boolean)

    /**
     * Ids of the last WorkManager chunk (Phase 2.8, FR-806/T079),
     * comma-separated. The boot receiver re-schedules exactly this
     * chunk — work the user previously scheduled — and nothing else;
     * null (or empty) means no chunk was ever scheduled. Only the
     * chunk host writes it; the UI never touches it.
     */
    val lastChunkDownloadIds: Flow<String?>

    suspend fun setLastChunkDownloadIds(ids: String?)

    // ---- Phase 3 keys (data-model.md §1.3) ----

    /**
     * Theme mode (3.13, FR-3.13-01): null = system; `light` / `dark` /
     * `amoled` / `material_you`. Only Settings writes it; the theme
     * applies the choice without a restart.
     */
    val themeMode: Flow<String?>

    suspend fun setThemeMode(mode: String?)

    /** Lite mode (3.13): no decorative motion when on. Default false. */
    val liteMode: Flow<Boolean>

    suspend fun setLiteMode(enabled: Boolean)

    /** Analytics opt-in (3.9/3.13). Default false; no SDK is added. */
    val analyticsOptIn: Flow<Boolean>

    suspend fun setAnalyticsOptIn(enabled: Boolean)

    /** Crash-reporting opt-in (3.9, Play vitals only). Default false. */
    val crashReportingOptIn: Flow<Boolean>

    suspend fun setCrashReportingOptIn(enabled: Boolean)

    /** Biometric app-lock (3.13, FR-3.13-07). Default false. */
    val appLockEnabled: Flow<Boolean>

    suspend fun setAppLockEnabled(enabled: Boolean)

    /** Lock-screen privacy (3.13, FR-3.13-08): hide filenames. Default false. */
    val hideFilenamesOnLockscreen: Flow<Boolean>

    suspend fun setHideFilenamesOnLockscreen(enabled: Boolean)

    /** Auto-delete (3.10, FR-3.10-04/05): opt-in, OFF by default. */
    val autoDeleteEnabled: Flow<Boolean>

    suspend fun setAutoDeleteEnabled(enabled: Boolean)

    /** Auto-delete age in days. Default 30. */
    val autoDeleteDays: Flow<Int>

    suspend fun setAutoDeleteDays(days: Int)

    /** Auto-delete removes files only (true) or files + records (false). Default true. */
    val autoDeleteFilesOnly: Flow<Boolean>

    suspend fun setAutoDeleteFilesOnly(filesOnly: Boolean)

    /** Global file-conflict policy (3.14, FR-3.14-03). Default RENAME. */
    val conflictPolicy: Flow<String>

    suspend fun setConflictPolicy(policy: String)

    /** Bandwidth profiles (3.14, FR-3.14-13). Default false. */
    val bandwidthProfilesEnabled: Flow<Boolean>

    suspend fun setBandwidthProfilesEnabled(enabled: Boolean)

    /** Day-profile speed cap, bytes/sec (3.14). Null = unlimited. */
    val daySpeedLimitBps: Flow<Long?>

    suspend fun setDaySpeedLimitBps(bps: Long?)

    /** Night-profile speed cap, bytes/sec (3.14). Null = unlimited. */
    val nightSpeedLimitBps: Flow<Long?>

    suspend fun setNightSpeedLimitBps(bps: Long?)

    /** Night-profile start hour (3.14). Default 0 (midnight). */
    val nightStartHour: Flow<Int>

    suspend fun setNightStartHour(hour: Int)

    /** Night-profile end hour (3.14). Default 6. */
    val nightEndHour: Flow<Int>

    suspend fun setNightEndHour(hour: Int)

    /** DNS-over-HTTPS (3.14, FR-3.14-14). Opt-in, default OFF. */
    val dohEnabled: Flow<Boolean>

    suspend fun setDohEnabled(enabled: Boolean)

    /** DoH endpoint (3.14). Null = none configured; no hard-coded endpoint. */
    val dohEndpoint: Flow<String?>

    suspend fun setDohEndpoint(endpoint: String?)

    /**
     * Browser feature flag (Phase 4.11, FR-479, data-model §1.5).
     * Default false. Flips to true only when the browser release gate
     * passes; any gate failure keeps it OFF. Only the release-gate
     * decision writes it; the browser destination reads it.
     */
    val browserEnabled: Flow<Boolean>

    suspend fun setBrowserEnabled(enabled: Boolean)

    /** Ad/tracker blocker on/off (Phase 4.5, FR-433). Default true. */
    val adBlockerEnabled: Flow<Boolean>

    suspend fun setAdBlockerEnabled(enabled: Boolean)

    /**
     * Choosable search engine id (Phase 4.6, FR-435). Default
     * `"google"`. The engine list is data, not code.
     */
    val searchEngine: Flow<String>

    suspend fun setSearchEngine(engine: String)

    /**
     * Search-engine suggest opt-in (Phase 4.6, FR-435). Default false
     * — no keystroke leaves the device unless the user opts in.
     */
    val searchSuggestEnabled: Flow<Boolean>

    suspend fun setSearchSuggestEnabled(enabled: Boolean)

    /**
     * B20 (CP-BRW-4, P1-BRW-7): the NTP Most Visited toggle
     * (Customize Chrome sheet). Default true — Chrome parity, Most
     * Visited shows unless the user turns it off. Before this the
     * toggle was a plain in-memory `var` with no sync entry, so it
     * silently came back on at every launch.
     */
    val mostVisitedEnabled: Flow<Boolean>

    suspend fun setMostVisitedEnabled(enabled: Boolean)

    /** HTTPS-only mode (Phase 4.7, FR-453). Default false. */
    val httpsOnlyMode: Flow<Boolean>

    suspend fun setHttpsOnlyMode(enabled: Boolean)

    /** Lite / data-saver mode (Phase 4.9, FR-470). Default false. */
    val dataSaverEnabled: Flow<Boolean>

    suspend fun setDataSaverEnabled(enabled: Boolean)

    /** Do-Not-Track header (spec 021 B-06). Default false. */
    val dntEnabled: Flow<Boolean>

    suspend fun setDntEnabled(enabled: Boolean)

    /** Restore open tabs on startup (spec 025 H §12 — 1DM's `restoreLostTabs`). Default true. */
    val restoreTabsOnStartup: Flow<Boolean>

    suspend fun setRestoreTabsOnStartup(enabled: Boolean)

    /**
     * Spec 025 UX-11: the navigation-gesture override, per
     * edge — whether a top-to-bottom swipe from that edge goes back
     * (left) / forward (right), and the gesture height in dp (0 =
     * off for that edge). Defaults: on, 200 dp (1DM's dialog
     * defaults: the switch checked, height hint 200).
     */
    val gestureLeftTopToBottom: Flow<Boolean>

    suspend fun setGestureLeftTopToBottom(enabled: Boolean)

    val gestureLeftHeightDp: Flow<Int>

    suspend fun setGestureLeftHeightDp(dp: Int)

    val gestureRightTopToBottom: Flow<Boolean>

    suspend fun setGestureRightTopToBottom(enabled: Boolean)

    val gestureRightHeightDp: Flow<Int>

    suspend fun setGestureRightHeightDp(dp: Int)

    /** Global Privacy Control header (spec 021 B-06). Default false. */
    val gpcEnabled: Flow<Boolean>

    suspend fun setGpcEnabled(enabled: Boolean)

    /** Safe Browsing (spec 021 B-06). Default true. */
    val safeBrowsingEnabled: Flow<Boolean>

    suspend fun setSafeBrowsingEnabled(enabled: Boolean)

    /**
     * Global text-size offset (spec 021 B-06): textZoom =
     * browserTextSize + 50. Default 50 (100%). Range 0–150
     * (50%–200%). Per-site textZoom (spec 021 A-16) overrides it.
     */
    val browserTextSize: Flow<Int>

    suspend fun setBrowserTextSize(offset: Int)

    /** Homepage URL (spec 021 B-06). Null = the New Tab page. */
    val homepageUrl: Flow<String?>

    suspend fun setHomepageUrl(url: String?)

    /**
     * Default UA profile (Phase 4.7/4.9). Null = system default.
     */
    val defaultUaProfile: Flow<String?>

    suspend fun setDefaultUaProfile(profile: String?)

    // ---- Beta keys (spec 014, Settings lane) ----
    //
    // These were local-only UI state in the v2 UI (NeoState) with no
    // backend; each now has a real DataStore key, a real UI sync
    // (NeoSettingsSync) and a real enforcement point. Defaults match
    // the v2 UI defaults so existing installs keep their behaviour.

    /**
     * Warn before using mobile data (Beta). Default true: starting a
     * download while the active transport is cellular shows a
     * confirmation first. Enforced in NeoState.startDownload.
     */
    val warnBeforeData: Flow<Boolean>

    suspend fun setWarnBeforeData(enabled: Boolean)

    /**
     * Stop downloads on roaming (Beta). Default true: a download
     * must not start while the active network is roaming, and running
     * downloads are paused when roaming starts. The roaming signal
     * comes from the network (NET_CAPABILITY_NOT_ROAMING absent =
     * roaming); enforced by the app (start gate + roaming watcher).
     */
    val stopOnRoaming: Flow<Boolean>

    suspend fun setStopOnRoaming(enabled: Boolean)

    /**
     * Ask before removing a download (Beta). Default true: removing
     * a download from the UI asks first. Enforced in the UI remove
     * flow (NeoState.requestRemove + confirmation dialog).
     */
    val askBeforeRemove: Flow<Boolean>

    suspend fun setAskBeforeRemove(enabled: Boolean)

    /**
     * Spec 025 Batch G1 (§9): the global skip-editor preference —
     * when true, a browser download starts directly without the
     * editor (unless the per-site flag says show, or the download
     * is a blob / data-URI / service-worker one, which always show
     * the dialog). Default false: the editor shows.
     */
    val skipDownloadEditorGlobal: Flow<Boolean>

    suspend fun setSkipDownloadEditorGlobal(enabled: Boolean)

    /**
     * Spec 025 §4/§9 (gap fix 2026-12-03, Gap 14): the
     * blocked-download notice preference — when true, the
     * ad-blocker's 3000 ms snackbar shows for a blocked download
     * (1DM's `m9176(2)` gate). When false the block is silent.
     * Default true: the notice shows.
     */
    val showBlockedDownloadNotice: Flow<Boolean>

    suspend fun setShowBlockedDownloadNotice(enabled: Boolean)

    /**
     * Spec 025 Batch G1 (UX-10): show the aggregate download
     * progress at the bottom of the Downloads list. Default false.
     */
    val showDownloadProgressAtBottom: Flow<Boolean>

    suspend fun setShowDownloadProgressAtBottom(enabled: Boolean)

    /**
     * Spec 025 Batch G1 (UX-10): show the floating download button
     * on the Downloads list (opens the batch-add screen). Default
     * false.
     */
    val showFloatingDownloadButton: Flow<Boolean>

    suspend fun setShowFloatingDownloadButton(enabled: Boolean)

    /**
     * Spec 025 Batch G1 (UX-21): the battery-optimization prompt
     * was dismissed with "Don't show again" — the prompt never
     * shows again. Default false (the prompt shows once).
     */
    val batteryPromptDismissed: Flow<Boolean>

    suspend fun setBatteryPromptDismissed(dismissed: Boolean)

    /**
     * Spec 025 Batch G1 (UX-22): the SAF download folder's tree
     * URI (the user picked it with the folder picker and granted
     * persistable access). Null = no SAF folder granted.
     */
    val safDownloadFolderUri: Flow<String?>

    suspend fun setSafDownloadFolderUri(uri: String?)

    /**
     * Spec 025 Batch G1 (§9 editor): the two saved download
     * folders the editor's folder toggle switches between (MediaStore
     * relative paths, e.g. `Download/` and `Download/Video/`).
     * Null = not set yet (the editor's default folder applies).
     */
    val downloadFolderPrimary: Flow<String?>

    suspend fun setDownloadFolderPrimary(folder: String?)

    val downloadFolderSecondary: Flow<String?>

    suspend fun setDownloadFolderSecondary(folder: String?)

    /**
     * Spec 025 Batch G1 (§9 editor): the folder history — the last
     * 10 folders the editor saved a download into, most recent
     * first (the editor's folder dropdown). Empty = no history.
     */
    val folderHistory: Flow<List<String>>

    suspend fun recordFolderUsed(folder: String)

    /**
     * Spec 025 Batch G1 (UX-27): the MEGA login token the user
     * entered (for the future MEGA API client). A bearer token —
     * never logged, never put in a row, never sent anywhere except
     * the MEGA API. Null = no token entered.
     */
    val megaToken: Flow<String?>

    suspend fun setMegaToken(token: String?)

    /**
     * Daily mobile-data cap, bytes (Beta). Null = no cap. Enforced
     * by the app: new mobile-data starts are refused and running
     * mobile downloads are paused once today's mobile usage reaches
     * the cap. The usage is sampled from download progress while the
     * UI is alive (see dailyMobileBytesUsed); an engine-side byte
     * counter is the accurate follow-up.
     */
    val dailyMobileDataCapBytes: Flow<Long?>

    suspend fun setDailyMobileDataCapBytes(bytes: Long?)

    /**
     * Mobile-data bytes used today (Beta). Reset to 0 when
     * [dailyMobileBytesDate] changes. Written by the app's usage
     * tracker (NeoSettingsSync), never by the UI directly.
     */
    val dailyMobileBytesUsed: Flow<Long>

    suspend fun setDailyMobileBytesUsed(bytes: Long)

    /**
     * The date [dailyMobileBytesUsed] belongs to, "yyyy-MM-dd" in
     * the device timezone. Null = never tracked. Written by the
     * app's usage tracker alongside the usage.
     */
    val dailyMobileBytesDate: Flow<String?>

    suspend fun setDailyMobileBytesDate(date: String?)
}

/** [EngineSettings] backed by a Preferences DataStore (T005). */
class DataStoreEngineSettings(
    private val dataStore: DataStore<Preferences>,
) : EngineSettings {

    override val manyConnections: Flow<Boolean> =
        dataStore.data.map { preferences -> preferences[MANY_CONNECTIONS_KEY] ?: false }

    override suspend fun setManyConnections(enabled: Boolean) {
        dataStore.edit { preferences -> preferences[MANY_CONNECTIONS_KEY] = enabled }
    }

    override val globalSpeedLimitBps: Flow<Long?> =
        dataStore.data.map { preferences -> preferences[GLOBAL_SPEED_LIMIT_BPS_KEY] }

    override suspend fun setGlobalSpeedLimitBps(bps: Long?) {
        dataStore.edit { preferences ->
            when {
                bps == null || bps == 0L -> preferences.remove(GLOBAL_SPEED_LIMIT_BPS_KEY)
                bps < MIN_SPEED_LIMIT_BPS -> preferences[GLOBAL_SPEED_LIMIT_BPS_KEY] = MIN_SPEED_LIMIT_BPS
                else -> preferences[GLOBAL_SPEED_LIMIT_BPS_KEY] = bps
            }
        }
    }

    override val fullSpeedWhenAway: Flow<Boolean> =
        dataStore.data.map { preferences -> preferences[FULL_SPEED_WHEN_AWAY_KEY] ?: false }

    override suspend fun setFullSpeedWhenAway(enabled: Boolean) {
        dataStore.edit { preferences -> preferences[FULL_SPEED_WHEN_AWAY_KEY] = enabled }
    }

    override val proxyHost: Flow<String?> =
        dataStore.data.map { preferences -> preferences[PROXY_HOST_KEY] }

    override suspend fun setProxyHost(host: String?) {
        dataStore.edit { preferences ->
            if (host == null) preferences.remove(PROXY_HOST_KEY)
            else preferences[PROXY_HOST_KEY] = host
        }
    }

    override val proxyPort: Flow<Int?> =
        dataStore.data.map { preferences -> preferences[PROXY_PORT_KEY] }

    override suspend fun setProxyPort(port: Int?) {
        dataStore.edit { preferences ->
            if (port == null) preferences.remove(PROXY_PORT_KEY)
            else preferences[PROXY_PORT_KEY] = port
        }
    }

    override val proxyCredentialRef: Flow<String?> =
        dataStore.data.map { preferences -> preferences[PROXY_CREDENTIAL_REF_KEY] }

    override suspend fun setProxyCredentialRef(ref: String?) {
        dataStore.edit { preferences ->
            if (ref == null) preferences.remove(PROXY_CREDENTIAL_REF_KEY)
            else preferences[PROXY_CREDENTIAL_REF_KEY] = ref
        }
    }

    override val proxyType: Flow<String?> =
        dataStore.data.map { preferences -> preferences[PROXY_TYPE_KEY] }

    override suspend fun setProxyType(type: String?) {
        require(type == null || type == "http" || type == "socks") {
            "proxyType must be null, \"http\" or \"socks\", got '$type'"
        }
        dataStore.edit { preferences ->
            if (type == null) preferences.remove(PROXY_TYPE_KEY)
            else preferences[PROXY_TYPE_KEY] = type
        }
    }

    // Sim run 1 (S12): the fresh-install default is Wi-Fi-only ON
    // (the owner's standing decision keeps the Wi-Fi-only rule) —
    // it must agree with `NeoState.pauseOnMobile` (default true) so
    // the sync does not overwrite true -> false on first launch.
    override val wifiOnlyGlobal: Flow<Boolean> =
        dataStore.data.map { preferences -> preferences[WIFI_ONLY_GLOBAL_KEY] ?: true }

    override suspend fun setWifiOnlyGlobal(enabled: Boolean) {
        dataStore.edit { preferences -> preferences[WIFI_ONLY_GLOBAL_KEY] = enabled }
    }

    override val allowMeteredGlobal: Flow<Boolean> =
        dataStore.data.map { preferences -> preferences[ALLOW_METERED_GLOBAL_KEY] ?: true }

    override suspend fun setAllowMeteredGlobal(enabled: Boolean) {
        dataStore.edit { preferences -> preferences[ALLOW_METERED_GLOBAL_KEY] = enabled }
    }

    override val chargingOnlyDownloads: Flow<Boolean> =
        dataStore.data.map { preferences -> preferences[CHARGING_ONLY_DOWNLOADS_KEY] ?: false }

    override suspend fun setChargingOnlyDownloads(enabled: Boolean) {
        dataStore.edit { preferences -> preferences[CHARGING_ONLY_DOWNLOADS_KEY] = enabled }
    }

    override val smartDownload: Flow<Boolean> =
        dataStore.data.map { preferences -> preferences[SMART_DOWNLOAD_KEY] ?: true }

    override suspend fun setSmartDownload(enabled: Boolean) {
        dataStore.edit { preferences -> preferences[SMART_DOWNLOAD_KEY] = enabled }
    }

    override val pauseOnBatterySaver: Flow<Boolean> =
        dataStore.data.map { preferences -> preferences[PAUSE_ON_BATTERY_SAVER_KEY] ?: false }

    override suspend fun setPauseOnBatterySaver(enabled: Boolean) {
        dataStore.edit { preferences -> preferences[PAUSE_ON_BATTERY_SAVER_KEY] = enabled }
    }

    override val clipboardCapture: Flow<Boolean> =
        dataStore.data.map { preferences -> preferences[CLIPBOARD_CAPTURE_KEY] ?: false }

    override suspend fun setClipboardCapture(enabled: Boolean) {
        dataStore.edit { preferences -> preferences[CLIPBOARD_CAPTURE_KEY] = enabled }
    }

    override val lastChunkDownloadIds: Flow<String?> =
        dataStore.data.map { preferences -> preferences[LAST_CHUNK_DOWNLOAD_IDS_KEY] }

    override suspend fun setLastChunkDownloadIds(ids: String?) {
        dataStore.edit { preferences ->
            if (ids == null) preferences.remove(LAST_CHUNK_DOWNLOAD_IDS_KEY)
            else preferences[LAST_CHUNK_DOWNLOAD_IDS_KEY] = ids
        }
    }

    // ---- Phase 3 keys (data-model.md §1.3) ----

    override val themeMode: Flow<String?> =
        dataStore.data.map { preferences -> preferences[THEME_MODE_KEY] }

    override suspend fun setThemeMode(mode: String?) {
        require(mode == null || mode in setOf("light", "dark", "amoled", "material_you")) {
            "themeMode must be null, \"light\", \"dark\", \"amoled\" or \"material_you\", got '$mode'"
        }
        dataStore.edit { preferences ->
            if (mode == null) preferences.remove(THEME_MODE_KEY)
            else preferences[THEME_MODE_KEY] = mode
        }
    }

    override val liteMode: Flow<Boolean> =
        dataStore.data.map { preferences -> preferences[LITE_MODE_KEY] ?: false }

    override suspend fun setLiteMode(enabled: Boolean) {
        dataStore.edit { preferences -> preferences[LITE_MODE_KEY] = enabled }
    }

    override val analyticsOptIn: Flow<Boolean> =
        dataStore.data.map { preferences -> preferences[ANALYTICS_OPT_IN_KEY] ?: false }

    override suspend fun setAnalyticsOptIn(enabled: Boolean) {
        dataStore.edit { preferences -> preferences[ANALYTICS_OPT_IN_KEY] = enabled }
    }

    override val crashReportingOptIn: Flow<Boolean> =
        dataStore.data.map { preferences -> preferences[CRASH_REPORTING_OPT_IN_KEY] ?: false }

    override suspend fun setCrashReportingOptIn(enabled: Boolean) {
        dataStore.edit { preferences -> preferences[CRASH_REPORTING_OPT_IN_KEY] = enabled }
    }

    override val appLockEnabled: Flow<Boolean> =
        dataStore.data.map { preferences -> preferences[APP_LOCK_ENABLED_KEY] ?: false }

    override suspend fun setAppLockEnabled(enabled: Boolean) {
        dataStore.edit { preferences -> preferences[APP_LOCK_ENABLED_KEY] = enabled }
    }

    override val hideFilenamesOnLockscreen: Flow<Boolean> =
        dataStore.data.map { preferences -> preferences[HIDE_FILENAMES_ON_LOCKSCREEN_KEY] ?: false }

    override suspend fun setHideFilenamesOnLockscreen(enabled: Boolean) {
        dataStore.edit { preferences -> preferences[HIDE_FILENAMES_ON_LOCKSCREEN_KEY] = enabled }
    }

    override val autoDeleteEnabled: Flow<Boolean> =
        dataStore.data.map { preferences -> preferences[AUTO_DELETE_ENABLED_KEY] ?: false }

    override suspend fun setAutoDeleteEnabled(enabled: Boolean) {
        dataStore.edit { preferences -> preferences[AUTO_DELETE_ENABLED_KEY] = enabled }
    }

    override val autoDeleteDays: Flow<Int> =
        dataStore.data.map { preferences -> preferences[AUTO_DELETE_DAYS_KEY] ?: 30 }

    override suspend fun setAutoDeleteDays(days: Int) {
        require(days > 0) { "autoDeleteDays must be > 0, got $days" }
        dataStore.edit { preferences -> preferences[AUTO_DELETE_DAYS_KEY] = days }
    }

    override val autoDeleteFilesOnly: Flow<Boolean> =
        dataStore.data.map { preferences -> preferences[AUTO_DELETE_FILES_ONLY_KEY] ?: true }

    override suspend fun setAutoDeleteFilesOnly(filesOnly: Boolean) {
        dataStore.edit { preferences -> preferences[AUTO_DELETE_FILES_ONLY_KEY] = filesOnly }
    }

    override val conflictPolicy: Flow<String> =
        dataStore.data.map { preferences -> preferences[CONFLICT_POLICY_KEY] ?: "RENAME" }

    override suspend fun setConflictPolicy(policy: String) {
        require(policy in setOf("RENAME", "OVERWRITE", "SKIP")) {
            "conflictPolicy must be RENAME, OVERWRITE or SKIP, got '$policy'"
        }
        dataStore.edit { preferences -> preferences[CONFLICT_POLICY_KEY] = policy }
    }

    override val bandwidthProfilesEnabled: Flow<Boolean> =
        dataStore.data.map { preferences -> preferences[BANDWIDTH_PROFILES_ENABLED_KEY] ?: false }

    override suspend fun setBandwidthProfilesEnabled(enabled: Boolean) {
        dataStore.edit { preferences -> preferences[BANDWIDTH_PROFILES_ENABLED_KEY] = enabled }
    }

    override val daySpeedLimitBps: Flow<Long?> =
        dataStore.data.map { preferences -> preferences[DAY_SPEED_LIMIT_BPS_KEY] }

    override suspend fun setDaySpeedLimitBps(bps: Long?) {
        dataStore.edit { preferences ->
            when {
                bps == null || bps == 0L -> preferences.remove(DAY_SPEED_LIMIT_BPS_KEY)
                bps < MIN_SPEED_LIMIT_BPS -> preferences[DAY_SPEED_LIMIT_BPS_KEY] = MIN_SPEED_LIMIT_BPS
                else -> preferences[DAY_SPEED_LIMIT_BPS_KEY] = bps
            }
        }
    }

    override val nightSpeedLimitBps: Flow<Long?> =
        dataStore.data.map { preferences -> preferences[NIGHT_SPEED_LIMIT_BPS_KEY] }

    override suspend fun setNightSpeedLimitBps(bps: Long?) {
        dataStore.edit { preferences ->
            when {
                bps == null || bps == 0L -> preferences.remove(NIGHT_SPEED_LIMIT_BPS_KEY)
                bps < MIN_SPEED_LIMIT_BPS -> preferences[NIGHT_SPEED_LIMIT_BPS_KEY] = MIN_SPEED_LIMIT_BPS
                else -> preferences[NIGHT_SPEED_LIMIT_BPS_KEY] = bps
            }
        }
    }

    override val nightStartHour: Flow<Int> =
        dataStore.data.map { preferences -> preferences[NIGHT_START_HOUR_KEY] ?: 0 }

    override suspend fun setNightStartHour(hour: Int) {
        require(hour in 0..23) { "nightStartHour must be 0..23, got $hour" }
        dataStore.edit { preferences -> preferences[NIGHT_START_HOUR_KEY] = hour }
    }

    override val nightEndHour: Flow<Int> =
        dataStore.data.map { preferences -> preferences[NIGHT_END_HOUR_KEY] ?: 6 }

    override suspend fun setNightEndHour(hour: Int) {
        require(hour in 0..23) { "nightEndHour must be 0..23, got $hour" }
        dataStore.edit { preferences -> preferences[NIGHT_END_HOUR_KEY] = hour }
    }

    override val dohEnabled: Flow<Boolean> =
        dataStore.data.map { preferences -> preferences[DOH_ENABLED_KEY] ?: false }

    override suspend fun setDohEnabled(enabled: Boolean) {
        dataStore.edit { preferences -> preferences[DOH_ENABLED_KEY] = enabled }
    }

    override val dohEndpoint: Flow<String?> =
        dataStore.data.map { preferences -> preferences[DOH_ENDPOINT_KEY] }

    override suspend fun setDohEndpoint(endpoint: String?) {
        dataStore.edit { preferences ->
            if (endpoint == null) preferences.remove(DOH_ENDPOINT_KEY)
            else preferences[DOH_ENDPOINT_KEY] = endpoint
        }
    }

    override val browserEnabled: Flow<Boolean> =
        dataStore.data.map { preferences -> preferences[BROWSER_ENABLED_KEY] ?: false }

    override suspend fun setBrowserEnabled(enabled: Boolean) {
        dataStore.edit { preferences -> preferences[BROWSER_ENABLED_KEY] = enabled }
    }

    override val adBlockerEnabled: Flow<Boolean> =
        dataStore.data.map { preferences -> preferences[AD_BLOCKER_ENABLED_KEY] ?: true }

    override suspend fun setAdBlockerEnabled(enabled: Boolean) {
        dataStore.edit { preferences -> preferences[AD_BLOCKER_ENABLED_KEY] = enabled }
    }

    override val searchEngine: Flow<String> =
        dataStore.data.map { preferences -> preferences[SEARCH_ENGINE_KEY] ?: "google" }

    override suspend fun setSearchEngine(engine: String) {
        dataStore.edit { preferences -> preferences[SEARCH_ENGINE_KEY] = engine }
    }

    override val searchSuggestEnabled: Flow<Boolean> =
        dataStore.data.map { preferences -> preferences[SEARCH_SUGGEST_ENABLED_KEY] ?: true }

    override suspend fun setSearchSuggestEnabled(enabled: Boolean) {
        dataStore.edit { preferences -> preferences[SEARCH_SUGGEST_ENABLED_KEY] = enabled }
    }

    override val mostVisitedEnabled: Flow<Boolean> =
        dataStore.data.map { preferences -> preferences[MOST_VISITED_ENABLED_KEY] ?: true }

    override suspend fun setMostVisitedEnabled(enabled: Boolean) {
        dataStore.edit { preferences -> preferences[MOST_VISITED_ENABLED_KEY] = enabled }
    }

    override val httpsOnlyMode: Flow<Boolean> =
        dataStore.data.map { preferences -> preferences[HTTPS_ONLY_MODE_KEY] ?: false }

    override suspend fun setHttpsOnlyMode(enabled: Boolean) {
        dataStore.edit { preferences -> preferences[HTTPS_ONLY_MODE_KEY] = enabled }
    }

    override val dataSaverEnabled: Flow<Boolean> =
        dataStore.data.map { preferences -> preferences[DATA_SAVER_ENABLED_KEY] ?: false }

    override suspend fun setDataSaverEnabled(enabled: Boolean) {
        dataStore.edit { preferences -> preferences[DATA_SAVER_ENABLED_KEY] = enabled }
    }

    override val dntEnabled: Flow<Boolean> =
        dataStore.data.map { preferences -> preferences[DNT_ENABLED_KEY] ?: false }

    override suspend fun setDntEnabled(enabled: Boolean) {
        dataStore.edit { preferences -> preferences[DNT_ENABLED_KEY] = enabled }
    }

    override val restoreTabsOnStartup: Flow<Boolean> =
        dataStore.data.map { preferences -> preferences[RESTORE_TABS_ON_STARTUP_KEY] ?: true }

    override suspend fun setRestoreTabsOnStartup(enabled: Boolean) {
        dataStore.edit { preferences -> preferences[RESTORE_TABS_ON_STARTUP_KEY] = enabled }
    }

    override val gestureLeftTopToBottom: Flow<Boolean> =
        dataStore.data.map { preferences -> preferences[GESTURE_LEFT_TOP_TO_BOTTOM_KEY] ?: true }

    override suspend fun setGestureLeftTopToBottom(enabled: Boolean) {
        dataStore.edit { preferences -> preferences[GESTURE_LEFT_TOP_TO_BOTTOM_KEY] = enabled }
    }

    override val gestureLeftHeightDp: Flow<Int> =
        dataStore.data.map { preferences -> preferences[GESTURE_LEFT_HEIGHT_DP_KEY] ?: 200 }

    override suspend fun setGestureLeftHeightDp(dp: Int) {
        dataStore.edit { preferences -> preferences[GESTURE_LEFT_HEIGHT_DP_KEY] = dp.coerceIn(0, 999) }
    }

    override val gestureRightTopToBottom: Flow<Boolean> =
        dataStore.data.map { preferences -> preferences[GESTURE_RIGHT_TOP_TO_BOTTOM_KEY] ?: true }

    override suspend fun setGestureRightTopToBottom(enabled: Boolean) {
        dataStore.edit { preferences -> preferences[GESTURE_RIGHT_TOP_TO_BOTTOM_KEY] = enabled }
    }

    override val gestureRightHeightDp: Flow<Int> =
        dataStore.data.map { preferences -> preferences[GESTURE_RIGHT_HEIGHT_DP_KEY] ?: 200 }

    override suspend fun setGestureRightHeightDp(dp: Int) {
        dataStore.edit { preferences -> preferences[GESTURE_RIGHT_HEIGHT_DP_KEY] = dp.coerceIn(0, 999) }
    }

    override val gpcEnabled: Flow<Boolean> =
        dataStore.data.map { preferences -> preferences[GPC_ENABLED_KEY] ?: false }

    override suspend fun setGpcEnabled(enabled: Boolean) {
        dataStore.edit { preferences -> preferences[GPC_ENABLED_KEY] = enabled }
    }

    override val safeBrowsingEnabled: Flow<Boolean> =
        dataStore.data.map { preferences -> preferences[SAFE_BROWSING_ENABLED_KEY] ?: true }

    override suspend fun setSafeBrowsingEnabled(enabled: Boolean) {
        dataStore.edit { preferences -> preferences[SAFE_BROWSING_ENABLED_KEY] = enabled }
    }

    override val browserTextSize: Flow<Int> =
        dataStore.data.map { preferences ->
            (preferences[BROWSER_TEXT_SIZE_KEY] ?: 50).coerceIn(0, 150)
        }

    override suspend fun setBrowserTextSize(offset: Int) {
        dataStore.edit { preferences -> preferences[BROWSER_TEXT_SIZE_KEY] = offset.coerceIn(0, 150) }
    }

    override val homepageUrl: Flow<String?> =
        dataStore.data.map { preferences -> preferences[HOMEPAGE_URL_KEY]?.takeIf { it.isNotBlank() } }

    override suspend fun setHomepageUrl(url: String?) {
        dataStore.edit { preferences ->
            val clean = url?.trim().orEmpty()
            if (clean.isBlank()) preferences.remove(HOMEPAGE_URL_KEY)
            else preferences[HOMEPAGE_URL_KEY] = clean
        }
    }

    override val defaultUaProfile: Flow<String?> =
        dataStore.data.map { preferences -> preferences[DEFAULT_UA_PROFILE_KEY] }

    override suspend fun setDefaultUaProfile(profile: String?) {
        dataStore.edit { preferences ->
            if (profile == null) preferences.remove(DEFAULT_UA_PROFILE_KEY)
            else preferences[DEFAULT_UA_PROFILE_KEY] = profile
        }
    }

    // ---- Beta keys (spec 014, Settings lane) ----

    override val warnBeforeData: Flow<Boolean> =
        dataStore.data.map { preferences -> preferences[WARN_BEFORE_DATA_KEY] ?: true }

    override suspend fun setWarnBeforeData(enabled: Boolean) {
        dataStore.edit { preferences -> preferences[WARN_BEFORE_DATA_KEY] = enabled }
    }

    override val stopOnRoaming: Flow<Boolean> =
        dataStore.data.map { preferences -> preferences[STOP_ON_ROAMING_KEY] ?: true }

    override suspend fun setStopOnRoaming(enabled: Boolean) {
        dataStore.edit { preferences -> preferences[STOP_ON_ROAMING_KEY] = enabled }
    }

    override val askBeforeRemove: Flow<Boolean> =
        dataStore.data.map { preferences -> preferences[ASK_BEFORE_REMOVE_KEY] ?: true }

    override suspend fun setAskBeforeRemove(enabled: Boolean) {
        dataStore.edit { preferences -> preferences[ASK_BEFORE_REMOVE_KEY] = enabled }
    }

    override val skipDownloadEditorGlobal: Flow<Boolean> =
        dataStore.data.map { preferences -> preferences[SKIP_DOWNLOAD_EDITOR_GLOBAL_KEY] ?: false }

    override suspend fun setSkipDownloadEditorGlobal(enabled: Boolean) {
        dataStore.edit { preferences -> preferences[SKIP_DOWNLOAD_EDITOR_GLOBAL_KEY] = enabled }
    }

    override val showBlockedDownloadNotice: Flow<Boolean> =
        dataStore.data.map { preferences -> preferences[SHOW_BLOCKED_DOWNLOAD_NOTICE_KEY] ?: true }

    override suspend fun setShowBlockedDownloadNotice(enabled: Boolean) {
        dataStore.edit { preferences -> preferences[SHOW_BLOCKED_DOWNLOAD_NOTICE_KEY] = enabled }
    }

    override val showDownloadProgressAtBottom: Flow<Boolean> =
        dataStore.data.map { preferences -> preferences[SHOW_DOWNLOAD_PROGRESS_AT_BOTTOM_KEY] ?: false }

    override suspend fun setShowDownloadProgressAtBottom(enabled: Boolean) {
        dataStore.edit { preferences -> preferences[SHOW_DOWNLOAD_PROGRESS_AT_BOTTOM_KEY] = enabled }
    }

    override val showFloatingDownloadButton: Flow<Boolean> =
        dataStore.data.map { preferences -> preferences[SHOW_FLOATING_DOWNLOAD_BUTTON_KEY] ?: false }

    override suspend fun setShowFloatingDownloadButton(enabled: Boolean) {
        dataStore.edit { preferences -> preferences[SHOW_FLOATING_DOWNLOAD_BUTTON_KEY] = enabled }
    }

    override val batteryPromptDismissed: Flow<Boolean> =
        dataStore.data.map { preferences -> preferences[BATTERY_PROMPT_DISMISSED_KEY] ?: false }

    override suspend fun setBatteryPromptDismissed(dismissed: Boolean) {
        dataStore.edit { preferences -> preferences[BATTERY_PROMPT_DISMISSED_KEY] = dismissed }
    }

    override val safDownloadFolderUri: Flow<String?> =
        dataStore.data.map { preferences -> preferences[SAF_DOWNLOAD_FOLDER_URI_KEY] }

    override suspend fun setSafDownloadFolderUri(uri: String?) {
        dataStore.edit { preferences ->
            if (uri == null) preferences.remove(SAF_DOWNLOAD_FOLDER_URI_KEY)
            else preferences[SAF_DOWNLOAD_FOLDER_URI_KEY] = uri
        }
    }

    override val downloadFolderPrimary: Flow<String?> =
        dataStore.data.map { preferences -> preferences[DOWNLOAD_FOLDER_PRIMARY_KEY] }

    override suspend fun setDownloadFolderPrimary(folder: String?) {
        dataStore.edit { preferences ->
            if (folder == null) preferences.remove(DOWNLOAD_FOLDER_PRIMARY_KEY)
            else preferences[DOWNLOAD_FOLDER_PRIMARY_KEY] = folder
        }
    }

    override val downloadFolderSecondary: Flow<String?> =
        dataStore.data.map { preferences -> preferences[DOWNLOAD_FOLDER_SECONDARY_KEY] }

    override suspend fun setDownloadFolderSecondary(folder: String?) {
        dataStore.edit { preferences ->
            if (folder == null) preferences.remove(DOWNLOAD_FOLDER_SECONDARY_KEY)
            else preferences[DOWNLOAD_FOLDER_SECONDARY_KEY] = folder
        }
    }

    override val folderHistory: Flow<List<String>> =
        dataStore.data.map { preferences ->
            preferences[FOLDER_HISTORY_KEY]?.toList().orEmpty()
        }

    override suspend fun recordFolderUsed(folder: String) {
        val clean = folder.trim()
        if (clean.isEmpty()) return
        dataStore.edit { preferences ->
            val history = preferences[FOLDER_HISTORY_KEY]?.toList().orEmpty()
            val updated = (listOf(clean) + history.filter { it != clean }).take(10)
            preferences[FOLDER_HISTORY_KEY] = updated.toSet()
        }
    }

    override val megaToken: Flow<String?> =
        dataStore.data.map { preferences -> preferences[MEGA_TOKEN_KEY] }

    override suspend fun setMegaToken(token: String?) {
        dataStore.edit { preferences ->
            val clean = token?.trim()?.takeIf { it.isNotEmpty() }
            if (clean == null) preferences.remove(MEGA_TOKEN_KEY)
            else preferences[MEGA_TOKEN_KEY] = clean
        }
    }

    override val dailyMobileDataCapBytes: Flow<Long?> =
        dataStore.data.map { preferences -> preferences[DAILY_MOBILE_DATA_CAP_BYTES_KEY] }

    override suspend fun setDailyMobileDataCapBytes(bytes: Long?) {
        dataStore.edit { preferences ->
            if (bytes == null || bytes <= 0L) preferences.remove(DAILY_MOBILE_DATA_CAP_BYTES_KEY)
            else preferences[DAILY_MOBILE_DATA_CAP_BYTES_KEY] = bytes
        }
    }

    override val dailyMobileBytesUsed: Flow<Long> =
        dataStore.data.map { preferences -> preferences[DAILY_MOBILE_BYTES_USED_KEY] ?: 0L }

    override suspend fun setDailyMobileBytesUsed(bytes: Long) {
        require(bytes >= 0L) { "dailyMobileBytesUsed must be >= 0, got $bytes" }
        dataStore.edit { preferences -> preferences[DAILY_MOBILE_BYTES_USED_KEY] = bytes }
    }

    override val dailyMobileBytesDate: Flow<String?> =
        dataStore.data.map { preferences -> preferences[DAILY_MOBILE_BYTES_DATE_KEY] }

    override suspend fun setDailyMobileBytesDate(date: String?) {
        dataStore.edit { preferences ->
            if (date == null) preferences.remove(DAILY_MOBILE_BYTES_DATE_KEY)
            else preferences[DAILY_MOBILE_BYTES_DATE_KEY] = date
        }
    }

    companion object {
        val MANY_CONNECTIONS_KEY = booleanPreferencesKey("many_connections")

        /** Caps below this clamp to this (data-model.md §1.5, FR-507). */
        const val MIN_SPEED_LIMIT_BPS: Long = 1024

        val GLOBAL_SPEED_LIMIT_BPS_KEY = longPreferencesKey("global_speed_limit_bps")
        val FULL_SPEED_WHEN_AWAY_KEY = booleanPreferencesKey("full_speed_when_away")
        val PROXY_HOST_KEY = stringPreferencesKey("proxy_host")
        val PROXY_PORT_KEY = intPreferencesKey("proxy_port")
        val PROXY_CREDENTIAL_REF_KEY = stringPreferencesKey("proxy_credential_ref")
        val PROXY_TYPE_KEY = stringPreferencesKey("proxy_type")
        val WIFI_ONLY_GLOBAL_KEY = booleanPreferencesKey("wifi_only_global")
        val ALLOW_METERED_GLOBAL_KEY = booleanPreferencesKey("allow_metered_global")
        val CHARGING_ONLY_DOWNLOADS_KEY = booleanPreferencesKey("charging_only_downloads")
        val SMART_DOWNLOAD_KEY = booleanPreferencesKey("smart_download")
        val PAUSE_ON_BATTERY_SAVER_KEY = booleanPreferencesKey("pause_on_battery_saver")
        val CLIPBOARD_CAPTURE_KEY = booleanPreferencesKey("clipboard_capture")
        val LAST_CHUNK_DOWNLOAD_IDS_KEY = stringPreferencesKey("last_chunk_download_ids")
        val THEME_MODE_KEY = stringPreferencesKey("theme_mode")
        val LITE_MODE_KEY = booleanPreferencesKey("lite_mode")
        val ANALYTICS_OPT_IN_KEY = booleanPreferencesKey("analytics_opt_in")
        val CRASH_REPORTING_OPT_IN_KEY = booleanPreferencesKey("crash_reporting_opt_in")
        val APP_LOCK_ENABLED_KEY = booleanPreferencesKey("app_lock_enabled")
        val HIDE_FILENAMES_ON_LOCKSCREEN_KEY = booleanPreferencesKey("hide_filenames_on_lockscreen")
        val AUTO_DELETE_ENABLED_KEY = booleanPreferencesKey("auto_delete_enabled")
        val AUTO_DELETE_DAYS_KEY = intPreferencesKey("auto_delete_days")
        val AUTO_DELETE_FILES_ONLY_KEY = booleanPreferencesKey("auto_delete_files_only")
        val CONFLICT_POLICY_KEY = stringPreferencesKey("conflict_policy")
        val BANDWIDTH_PROFILES_ENABLED_KEY = booleanPreferencesKey("bandwidth_profiles_enabled")
        val DAY_SPEED_LIMIT_BPS_KEY = longPreferencesKey("day_speed_limit_bps")
        val NIGHT_SPEED_LIMIT_BPS_KEY = longPreferencesKey("night_speed_limit_bps")
        val NIGHT_START_HOUR_KEY = intPreferencesKey("night_start_hour")
        val NIGHT_END_HOUR_KEY = intPreferencesKey("night_end_hour")
        val DOH_ENABLED_KEY = booleanPreferencesKey("doh_enabled")
        val DOH_ENDPOINT_KEY = stringPreferencesKey("doh_endpoint")
        val BROWSER_ENABLED_KEY = booleanPreferencesKey("browser_enabled")
        val AD_BLOCKER_ENABLED_KEY = booleanPreferencesKey("ad_blocker_enabled")
        val SEARCH_ENGINE_KEY = stringPreferencesKey("search_engine")
        val SEARCH_SUGGEST_ENABLED_KEY = booleanPreferencesKey("search_suggest_enabled")
        val MOST_VISITED_ENABLED_KEY = booleanPreferencesKey("most_visited_enabled")
        val HTTPS_ONLY_MODE_KEY = booleanPreferencesKey("https_only_mode")
        val DATA_SAVER_ENABLED_KEY = booleanPreferencesKey("data_saver_enabled")
        val DNT_ENABLED_KEY = booleanPreferencesKey("dnt_enabled")
        val RESTORE_TABS_ON_STARTUP_KEY = booleanPreferencesKey("restore_tabs_on_startup")
        val GESTURE_LEFT_TOP_TO_BOTTOM_KEY = booleanPreferencesKey("gesture_left_top_to_bottom")
        val GESTURE_LEFT_HEIGHT_DP_KEY = intPreferencesKey("gesture_left_height_dp")
        val GESTURE_RIGHT_TOP_TO_BOTTOM_KEY = booleanPreferencesKey("gesture_right_top_to_bottom")
        val GESTURE_RIGHT_HEIGHT_DP_KEY = intPreferencesKey("gesture_right_height_dp")
        val GPC_ENABLED_KEY = booleanPreferencesKey("gpc_enabled")
        val SAFE_BROWSING_ENABLED_KEY = booleanPreferencesKey("safe_browsing_enabled")
        val BROWSER_TEXT_SIZE_KEY = intPreferencesKey("browser_text_size")
        val HOMEPAGE_URL_KEY = stringPreferencesKey("homepage_url")
        val DEFAULT_UA_PROFILE_KEY = stringPreferencesKey("default_ua_profile")
        // Beta keys (spec 014, Settings lane).
        val WARN_BEFORE_DATA_KEY = booleanPreferencesKey("warn_before_data")
        val STOP_ON_ROAMING_KEY = booleanPreferencesKey("stop_on_roaming")
        val ASK_BEFORE_REMOVE_KEY = booleanPreferencesKey("ask_before_remove")
        // Spec 025 Batch G1 keys.
        val SKIP_DOWNLOAD_EDITOR_GLOBAL_KEY = booleanPreferencesKey("skip_download_editor_global")
        val SHOW_BLOCKED_DOWNLOAD_NOTICE_KEY = booleanPreferencesKey("show_blocked_download_notice")
        val SHOW_DOWNLOAD_PROGRESS_AT_BOTTOM_KEY = booleanPreferencesKey("show_download_progress_at_bottom")
        val SHOW_FLOATING_DOWNLOAD_BUTTON_KEY = booleanPreferencesKey("show_floating_download_button")
        val BATTERY_PROMPT_DISMISSED_KEY = booleanPreferencesKey("battery_prompt_dismissed")
        val SAF_DOWNLOAD_FOLDER_URI_KEY = stringPreferencesKey("saf_download_folder_uri")
        val DOWNLOAD_FOLDER_PRIMARY_KEY = stringPreferencesKey("download_folder_primary")
        val DOWNLOAD_FOLDER_SECONDARY_KEY = stringPreferencesKey("download_folder_secondary")
        val FOLDER_HISTORY_KEY = stringSetPreferencesKey("folder_history")
        val MEGA_TOKEN_KEY = stringPreferencesKey("mega_token")
        val DAILY_MOBILE_DATA_CAP_BYTES_KEY = longPreferencesKey("daily_mobile_data_cap_bytes")
        val DAILY_MOBILE_BYTES_USED_KEY = longPreferencesKey("daily_mobile_bytes_used")
        val DAILY_MOBILE_BYTES_DATE_KEY = stringPreferencesKey("daily_mobile_bytes_date")
    }
}
