package com.dreamsofts.neodm.neo

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.preferencesDataStoreFile
import com.dreamsofts.neodm.browser.PermissionGrant
import com.dreamsofts.neodm.browser.SitePermission
import com.dreamsofts.neodm.browser.SitePermissionStore
import com.dreamsofts.neodm.browser.SiteSettings
import com.dreamsofts.neodm.browser.SiteSettingsStore
import com.dreamsofts.neodm.fulguris.NoYesAsk
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import org.json.JSONObject

/**
 * Browser preferences (spec 015): the search engine choice, the
 * per-site settings and the per-site permission grants, persisted in
 * the app's own DataStore (`browser_prefs` preferences) — the same
 * pattern as [BookmarkStore] / [HistoryStore] / [ShortcutStore].
 *
 * Why not `browser.db`: the `site_settings` and
 * `permissions_per_site` tables live in `browser.db`, which only the
 * `:browser` process may open, and production code never writes to it
 * (verified 2026-11-30 — the DAOs are only read). The real browser
 * runs in the main process, so the app's own store IS the site
 * settings + permissions store. If the browser process ever starts
 * writing them, the AIDL bridge (`IBrowserService`) is the
 * integration point — not a second store.
 *
 * Storage: five keys — `search_engine` (a plain string), and four
 * JSON objects (`site_settings`: host → the five settings;
 * `site_permissions`: host → permission → grant; `site_launch_app`:
 * host → the remembered app-launch choice; `site_ssl_error`: host →
 * the remembered SSL-error choice). A corrupt or unparseable value
 * loads as the default (never a crash, never a fake grant — a corrupt
 * permissions value means ASK, the safe default).
 */
class BrowserPrefsStore(
    private val dataStore: DataStore<Preferences>,
) : SiteSettingsStore, SitePermissionStore {
    /** Production constructor: the `browser_prefs` preferences file. */
    constructor(context: Context) : this(dataStoreFor(context.applicationContext))

    // ---- Search engine ----

    /** The chosen search engine id (default "google"); the omnibox reads this. */
    val searchEngine: Flow<String> =
        dataStore.data.map { it[SEARCH_ENGINE_KEY] ?: "google" }

    /** Reads the search engine once (startup load). */
    suspend fun loadSearchEngine(): String = searchEngine.first()

    /** Persists the search engine id. */
    suspend fun saveSearchEngine(engineId: String) {
        dataStore.edit { it[SEARCH_ENGINE_KEY] = engineId }
    }

    // ---- Site settings (SiteSettingsStore) ----

    override suspend fun get(host: String): SiteSettings {
        val all = loadSiteSettings()
        return all[host.lowercase()] ?: SiteSettings()
    }

    override suspend fun set(host: String, settings: SiteSettings) {
        val all = loadSiteSettings().toMutableMap()
        all[host.lowercase()] = settings
        saveSiteSettings(all)
    }

    /** Every stored site setting, by host — the Site settings screen's source. */
    suspend fun allSiteSettings(): Map<String, SiteSettings> = loadSiteSettings()

    private suspend fun loadSiteSettings(): Map<String, SiteSettings> {
        val json = dataStore.data.first()[SITE_SETTINGS_KEY].orEmpty()
        if (json.isBlank()) return emptyMap()
        return runCatching {
            val obj = JSONObject(json)
            val out = mutableMapOf<String, SiteSettings>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val host = keys.next()
                val row = obj.getJSONObject(host)
                out[host] = SiteSettings(
                    javaScriptEnabled = row.optBoolean("javaScriptEnabled", true),
                    thirdPartyCookies = row.optBoolean("thirdPartyCookies", false),
                    desktopMode = row.optBoolean("desktopMode", false),
                    textZoom = row.optInt("textZoom", 100).coerceIn(50, 200),
                    adBlockerOff = row.optBoolean("adBlockerOff", false),
                    popupsAllowed = row.optBoolean("popupsAllowed", false),
                )
            }
            out
        }.getOrDefault(emptyMap())
    }

    private suspend fun saveSiteSettings(all: Map<String, SiteSettings>) {
        val obj = JSONObject()
        for ((host, settings) in all) {
            val row = JSONObject()
            row.put("javaScriptEnabled", settings.javaScriptEnabled)
            row.put("thirdPartyCookies", settings.thirdPartyCookies)
            row.put("desktopMode", settings.desktopMode)
            row.put("textZoom", settings.textZoom)
            row.put("adBlockerOff", settings.adBlockerOff)
            row.put("popupsAllowed", settings.popupsAllowed)
            obj.put(host, row)
        }
        dataStore.edit { it[SITE_SETTINGS_KEY] = obj.toString() }
    }

    // ---- Site permissions (SitePermissionStore) ----

    override suspend fun get(host: String, permission: SitePermission): PermissionGrant? {
        val all = loadSitePermissions()
        return all[host.lowercase()]?.get(permission)
    }

    override suspend fun set(host: String, permission: SitePermission, grant: PermissionGrant) {
        val all = loadSitePermissions().mapValues { it.value.toMutableMap() }.toMutableMap()
        val hostMap = all.getOrPut(host.lowercase()) { mutableMapOf() }
        hostMap[permission] = grant
        saveSitePermissions(all)
    }

    override suspend fun all(): Map<String, Map<SitePermission, PermissionGrant>> =
        loadSitePermissions()

    private suspend fun loadSitePermissions(): Map<String, Map<SitePermission, PermissionGrant>> {
        val json = dataStore.data.first()[SITE_PERMISSIONS_KEY].orEmpty()
        if (json.isBlank()) return emptyMap()
        return runCatching {
            val obj = JSONObject(json)
            val out = mutableMapOf<String, MutableMap<SitePermission, PermissionGrant>>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val host = keys.next()
                val row = obj.getJSONObject(host)
                val grants = mutableMapOf<SitePermission, PermissionGrant>()
                for (permission in SitePermission.entries) {
                    val raw = row.optString(permission.name, "")
                    if (raw.isNotBlank()) {
                        runCatching { PermissionGrant.valueOf(raw) }.getOrNull()?.let {
                            grants[permission] = it
                        }
                    }
                }
                if (grants.isNotEmpty()) out[host] = grants
            }
            out
        }.getOrDefault(emptyMap())
    }

    private suspend fun saveSitePermissions(all: Map<String, Map<SitePermission, PermissionGrant>>) {
        val obj = JSONObject()
        for ((host, grants) in all) {
            val row = JSONObject()
            for ((permission, grant) in grants) {
                row.put(permission.name, grant.name)
            }
            obj.put(host, row)
        }
        dataStore.edit { it[SITE_PERMISSIONS_KEY] = obj.toString() }
    }

    // ---- Per-domain app-launch / SSL choices (spec 019) ----

    /** Every stored per-domain app-launch choice, by host (empty = ASK). */
    suspend fun allSiteLaunchApp(): Map<String, NoYesAsk> =
        loadSiteChoiceMap(SITE_LAUNCH_APP_KEY)

    /** Persists the per-domain app-launch choices. */
    suspend fun saveSiteLaunchApp(all: Map<String, NoYesAsk>) =
        saveSiteChoiceMap(SITE_LAUNCH_APP_KEY, all)

    /** Every stored per-domain SSL-error choice, by host (empty = ASK). */
    suspend fun allSiteSslError(): Map<String, NoYesAsk> =
        loadSiteChoiceMap(SITE_SSL_ERROR_KEY)

    /** Persists the per-domain SSL-error choices. */
    suspend fun saveSiteSslError(all: Map<String, NoYesAsk>) =
        saveSiteChoiceMap(SITE_SSL_ERROR_KEY, all)

    private suspend fun loadSiteChoiceMap(key: Preferences.Key<String>): Map<String, NoYesAsk> {
        val json = dataStore.data.first()[key].orEmpty()
        if (json.isBlank()) return emptyMap()
        return runCatching {
            val obj = JSONObject(json)
            val out = mutableMapOf<String, NoYesAsk>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val host = keys.next()
                val raw = obj.optString(host, "")
                if (raw.isNotBlank()) {
                    runCatching { NoYesAsk.valueOf(raw) }.getOrNull()?.let {
                        out[host] = it
                    }
                }
            }
            out
        }.getOrDefault(emptyMap())
    }

    private suspend fun saveSiteChoiceMap(key: Preferences.Key<String>, all: Map<String, NoYesAsk>) {
        val obj = JSONObject()
        for ((host, choice) in all) {
            obj.put(host, choice.name)
        }
        dataStore.edit { it[key] = obj.toString() }
    }

    companion object {
        private val SEARCH_ENGINE_KEY = stringPreferencesKey("search_engine")
        private val SITE_SETTINGS_KEY = stringPreferencesKey("site_settings")
        private val SITE_PERMISSIONS_KEY = stringPreferencesKey("site_permissions")
        private val SITE_LAUNCH_APP_KEY = stringPreferencesKey("site_launch_app")
        private val SITE_SSL_ERROR_KEY = stringPreferencesKey("site_ssl_error")

        /**
         * One DataStore per file for the whole process (spec 019): a
         * second host — Activity recreation, or a second host in one
         * test — must not open a second DataStore on the same file.
         * DataStore throws IllegalStateException when two are active
         * on one file, and the old per-construction factory did
         * exactly that. Keyed by the file path, so tests (each with
         * its own files dir) still get their own DataStore.
         */
        private val dataStoresByFile = mutableMapOf<String, DataStore<Preferences>>()

        private fun dataStoreFor(context: Context): DataStore<Preferences> {
            val file = context.preferencesDataStoreFile("browser_prefs")
            synchronized(dataStoresByFile) {
                return dataStoresByFile.getOrPut(file.absolutePath) {
                    PreferenceDataStoreFactory.create(produceFile = { file })
                }
            }
        }
    }
}
