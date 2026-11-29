package com.dreamsofts.neodm.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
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

    /** Global Wi-Fi-only rule (Phase 2.11, FR-1103). Default false. */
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

    /**
     * NIA (3.9, FR-3.9-03): the Neo Intelligence Algorithm offer,
     * default OFF. The automation reads it; the offer is never forced.
     */
    val niaEnabled: Flow<Boolean>

    suspend fun setNiaEnabled(enabled: Boolean)

    /**
     * MCP server master switch (7.3, FR-724, D7-13). Default false;
     * missing key reads as OFF. The same switch as the automation gate:
     * gate OFF = server OFF.
     */
    val mcpEnabled: Flow<Boolean>

    suspend fun setMcpEnabled(enabled: Boolean)

    /**
     * MCP auto-off timer in minutes (7.3, FR-724/FR-712). Default 30;
     * range 5–480, out-of-range values clamp on write.
     */
    val mcpAutoOffMinutes: Flow<Int>

    suspend fun setMcpAutoOffMinutes(minutes: Int)

    /** AI-access permission category: Downloads (7.7, FR-761). Default false. */
    val aiPermDownloads: Flow<Boolean>

    suspend fun setAiPermDownloads(enabled: Boolean)

    /** AI-access permission category: Queue (7.7, FR-761). Default false. */
    val aiPermQueue: Flow<Boolean>

    suspend fun setAiPermQueue(enabled: Boolean)

    /** AI-access permission category: Browser (7.7, FR-761). Default false. */
    val aiPermBrowser: Flow<Boolean>

    suspend fun setAiPermBrowser(enabled: Boolean)

    /**
     * Epoch ms of the last successful pairing (7.5). Null = never paired.
     * Informational only, never a security input.
     */
    val mcpLastPairingAt: Flow<Long?>

    suspend fun setMcpLastPairingAt(epochMs: Long?)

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

    /** HTTPS-only mode (Phase 4.7, FR-453). Default false. */
    val httpsOnlyMode: Flow<Boolean>

    suspend fun setHttpsOnlyMode(enabled: Boolean)

    /** Lite / data-saver mode (Phase 4.9, FR-470). Default false. */
    val dataSaverEnabled: Flow<Boolean>

    suspend fun setDataSaverEnabled(enabled: Boolean)

    /**
     * Default UA profile (Phase 4.7/4.9). Null = system default.
     */
    val defaultUaProfile: Flow<String?>

    suspend fun setDefaultUaProfile(profile: String?)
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

    override val wifiOnlyGlobal: Flow<Boolean> =
        dataStore.data.map { preferences -> preferences[WIFI_ONLY_GLOBAL_KEY] ?: false }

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

    override val niaEnabled: Flow<Boolean> =
        dataStore.data.map { preferences -> preferences[NIA_ENABLED_KEY] ?: false }

    override suspend fun setNiaEnabled(enabled: Boolean) {
        dataStore.edit { preferences -> preferences[NIA_ENABLED_KEY] = enabled }
    }

    override val mcpEnabled: Flow<Boolean> =
        dataStore.data.map { preferences -> preferences[MCP_ENABLED_KEY] ?: false }

    override suspend fun setMcpEnabled(enabled: Boolean) {
        dataStore.edit { preferences -> preferences[MCP_ENABLED_KEY] = enabled }
    }

    override val mcpAutoOffMinutes: Flow<Int> =
        dataStore.data.map { preferences -> preferences[MCP_AUTO_OFF_MINUTES_KEY] ?: 30 }

    override suspend fun setMcpAutoOffMinutes(minutes: Int) {
        val clamped = minutes.coerceIn(5, 480)
        dataStore.edit { preferences -> preferences[MCP_AUTO_OFF_MINUTES_KEY] = clamped }
    }

    override val aiPermDownloads: Flow<Boolean> =
        dataStore.data.map { preferences -> preferences[AI_PERM_DOWNLOADS_KEY] ?: false }

    override suspend fun setAiPermDownloads(enabled: Boolean) {
        dataStore.edit { preferences -> preferences[AI_PERM_DOWNLOADS_KEY] = enabled }
    }

    override val aiPermQueue: Flow<Boolean> =
        dataStore.data.map { preferences -> preferences[AI_PERM_QUEUE_KEY] ?: false }

    override suspend fun setAiPermQueue(enabled: Boolean) {
        dataStore.edit { preferences -> preferences[AI_PERM_QUEUE_KEY] = enabled }
    }

    override val aiPermBrowser: Flow<Boolean> =
        dataStore.data.map { preferences -> preferences[AI_PERM_BROWSER_KEY] ?: false }

    override suspend fun setAiPermBrowser(enabled: Boolean) {
        dataStore.edit { preferences -> preferences[AI_PERM_BROWSER_KEY] = enabled }
    }

    override val mcpLastPairingAt: Flow<Long?> =
        dataStore.data.map { preferences -> preferences[MCP_LAST_PAIRING_AT_KEY] }

    override suspend fun setMcpLastPairingAt(epochMs: Long?) {
        dataStore.edit { preferences ->
            if (epochMs == null) preferences.remove(MCP_LAST_PAIRING_AT_KEY)
            else preferences[MCP_LAST_PAIRING_AT_KEY] = epochMs
        }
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
        dataStore.data.map { preferences -> preferences[SEARCH_SUGGEST_ENABLED_KEY] ?: false }

    override suspend fun setSearchSuggestEnabled(enabled: Boolean) {
        dataStore.edit { preferences -> preferences[SEARCH_SUGGEST_ENABLED_KEY] = enabled }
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

    override val defaultUaProfile: Flow<String?> =
        dataStore.data.map { preferences -> preferences[DEFAULT_UA_PROFILE_KEY] }

    override suspend fun setDefaultUaProfile(profile: String?) {
        dataStore.edit { preferences ->
            if (profile == null) preferences.remove(DEFAULT_UA_PROFILE_KEY)
            else preferences[DEFAULT_UA_PROFILE_KEY] = profile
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
        val LAST_CHUNK_DOWNLOAD_IDS_KEY = stringPreferencesKey("last_chunk_download_ids")
        val THEME_MODE_KEY = stringPreferencesKey("theme_mode")
        val LITE_MODE_KEY = booleanPreferencesKey("lite_mode")
        val NIA_ENABLED_KEY = booleanPreferencesKey("nia_enabled")
        val MCP_ENABLED_KEY = booleanPreferencesKey("mcp_enabled")
        val MCP_AUTO_OFF_MINUTES_KEY = intPreferencesKey("mcp_auto_off_minutes")
        val AI_PERM_DOWNLOADS_KEY = booleanPreferencesKey("ai_perm_downloads")
        val AI_PERM_QUEUE_KEY = booleanPreferencesKey("ai_perm_queue")
        val AI_PERM_BROWSER_KEY = booleanPreferencesKey("ai_perm_browser")
        val MCP_LAST_PAIRING_AT_KEY = longPreferencesKey("mcp_last_pairing_at")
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
        val HTTPS_ONLY_MODE_KEY = booleanPreferencesKey("https_only_mode")
        val DATA_SAVER_ENABLED_KEY = booleanPreferencesKey("data_saver_enabled")
        val DEFAULT_UA_PROFILE_KEY = stringPreferencesKey("default_ua_profile")
    }
}
