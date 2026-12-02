package com.dreamsofts.neodm.browser

/**
 * Settings snapshot pushed from the main process into the `:browser`
 * process (Phase 4.5/4.6/4.7 wiring; D-4B-3).
 *
 * The `:browser` process NEVER opens the DataStore file (DataStore is
 * not multi-process safe; the main process owns it). Browser-process
 * settings reads (`ad_blocker_enabled`, `search_engine`,
 * `search_suggest_enabled`, `https_only_mode`, `data_saver_enabled`,
 * `default_ua_profile`, Safe Browsing, DNT/GPC) arrive as this snapshot,
 * pushed by the main-process side on connect + on change over the
 * browser IPC channel. Until lane 4A's `BrowserBridge` (T031) feeds
 * the flow, the engine runs on [BrowserSettingsSnapshot] defaults
 * (blocker ON, suggest OFF, HTTPS-only OFF, Safe Browsing ON, DNT/GPC
 * OFF) — the same defaults the DataStore keys carry (data-model §1.5).
 *
 * `browser.db` tables ARE read directly in the `:browser` process
 * (that DB is owned by that process) — per-site rows (`site_settings`,
 * `permissions_per_site`) never ride this snapshot.
 *
 * DNT/GPC have no DataStore key yet (data-model §1.5 defines none);
 * they default OFF here until Phase 3 Settings UI defines them.
 * `defaultUaProfile` is a profile NAME; the name → UA-string mapping
 * is undefined until Phase 4.9 defines profiles — the engine ignores
 * it until then (recorded gap, not silently defaulted).
 */
data class BrowserSettingsSnapshot(
    /** Global ad-blocker toggle (DataStore `ad_blocker_enabled`, default true). */
    val adBlockerEnabled: Boolean = true,
    /** Choosable search engine id (DataStore `search_engine`, default "google"). */
    val searchEngine: String = "google",
    /** Search-engine suggest opt-in (DataStore `search_suggest_enabled`, default true — spec 023 B-05, Chrome parity). */
    val searchSuggestEnabled: Boolean = true,
    /** HTTPS-only mode (DataStore `https_only_mode`, default false). */
    val httpsOnlyMode: Boolean = false,
    /** Lite mode (DataStore `data_saver_enabled`, default false). */
    val dataSaverEnabled: Boolean = false,
    /** Default UA profile name (DataStore `default_ua_profile`, default null = system). */
    val defaultUaProfile: String? = null,
    /** Safe Browsing flag (FR-453, default on). */
    val safeBrowsingEnabled: Boolean = true,
    /** Do-Not-Track header (FR-453, default off — no key yet). */
    val dntEnabled: Boolean = false,
    /** Global Privacy Control header (FR-453, default off — no key yet). */
    val gpcEnabled: Boolean = false,
)
