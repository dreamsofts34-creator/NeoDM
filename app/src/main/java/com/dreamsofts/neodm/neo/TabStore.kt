package com.dreamsofts.neodm.neo

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.preferencesDataStoreFile
import com.dreamsofts.neodm.browser.BrowserProfile
import com.dreamsofts.neodm.browser.TabState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject

/** One persisted browser tab (the cold-start snapshot — spec 016, §5). */
data class PersistedTab(
    val id: String,
    val url: String,
    val title: String?,
    val profile: String,
    val groupId: String?,
    val suspended: Boolean,
) {
    /** Back to the engine's state (a corrupt profile name means NORMAL — never a crash). */
    fun toState(): TabState = TabState(
        id = id,
        url = url,
        title = title,
        profile = runCatching { BrowserProfile.valueOf(profile) }.getOrDefault(BrowserProfile.NORMAL),
        groupId = groupId,
        suspended = suspended,
    )

    companion object {
        /** Only the stable identity fields — scroll / form state lives in the engine's in-memory snapshot, not here. */
        fun from(tab: TabState): PersistedTab = PersistedTab(
            id = tab.id,
            url = tab.url,
            title = tab.title,
            profile = tab.profile.name,
            groupId = tab.groupId,
            suspended = tab.suspended,
        )
    }
}

/**
 * Browser tabs, persisted across launches (spec 016, §5).
 *
 * Why the app's own store and not the engine's `browser.db`: the
 * `TabRepository` lives in `browser.db`, which only the `:browser`
 * process may open, and the in-process browser host passes
 * `tabRepository = null` by design — so the engine's persisted list
 * is unreachable from the main process (the AIDL bridge
 * `IBrowserService` has no tab query either, by the same design).
 * The same pattern as [BookmarkStore] / [HistoryStore]: the app's own
 * store IS the tab store for the in-process browser. The runtime
 * source of truth stays the engine ([TabState] in `TabManager`); this
 * store is only the cold-start snapshot the host restores from and
 * saves to — never a second live list.
 *
 * Storage: one JSON array string —
 * `[{"id": "...", "url": "...", "title": "...", "profile": "NORMAL",
 * "groupId": null, "suspended": false}]`, in switcher order. A corrupt
 * or unparseable value loads as an empty list (never a crash, never a
 * fake tab); rows with a blank id are skipped.
 */
class TabStore(
    private val dataStore: DataStore<Preferences>,
) {
    /** Production constructor: the `browser_tabs` preferences file. */
    constructor(context: Context) : this(dataStoreFor(context.applicationContext))

    /** The stored tabs, in switcher order; empty on a fresh install. */
    val tabs: Flow<List<PersistedTab>> =
        dataStore.data.map { parse(it[TABS_KEY].orEmpty()) }

    /** Reads the current list once (startup load). */
    suspend fun load(): List<PersistedTab> = tabs.first()

    /**
     * Recently-closed tabs (spec 022, E-5): the same JSON shape, a
     * second key. Only id/url/title survive a restart — the WebView's
     * saved state (scroll, form, history) lives in a Bundle that
     * cannot be written to JSON, so a restored closed tab re-opens
     * its URL fresh (Chrome restores the URL + title the same way
     * after a restart; the live-session Bundle is what a same-run
     * restore uses). A corrupt value loads as an empty list.
     */
    val closedTabs: Flow<List<PersistedTab>> =
        dataStore.data.map { parse(it[CLOSED_TABS_KEY].orEmpty()) }

    /** Reads the persisted recently-closed list once (startup load). */
    suspend fun loadClosed(): List<PersistedTab> = closedTabs.first()

    /** Replaces the persisted recently-closed list (called on every close/restore). */
    suspend fun saveClosed(list: List<PersistedTab>) {
        val json = JSONArray()
        for (item in list) {
            val obj = JSONObject()
            obj.put("id", item.id)
            obj.put("url", item.url)
            obj.put("title", item.title)
            obj.put("profile", item.profile)
            if (item.groupId != null) obj.put("groupId", item.groupId)
            obj.put("suspended", item.suspended)
            json.put(obj)
        }
        dataStore.edit { it[CLOSED_TABS_KEY] = json.toString() }
    }

    /** Replaces the whole list (called on every tab-list change). */
    suspend fun save(list: List<PersistedTab>) {
        val json = JSONArray()
        for (item in list) {
            val obj = JSONObject()
            obj.put("id", item.id)
            obj.put("url", item.url)
            obj.put("title", item.title)
            obj.put("profile", item.profile)
            if (item.groupId != null) obj.put("groupId", item.groupId)
            obj.put("suspended", item.suspended)
            json.put(obj)
        }
        dataStore.edit { it[TABS_KEY] = json.toString() }
    }

    companion object {
        private val TABS_KEY = stringPreferencesKey("browser_tabs_json")
        private val CLOSED_TABS_KEY = stringPreferencesKey("browser_closed_tabs_json")

        /**
         * One DataStore per file for the whole process (spec 019 —
         * same reason as [BrowserPrefsStore]: a second host must not
         * open a second DataStore on the same file). Keyed by the
         * file path, so tests (each with its own files dir) still get
         * their own DataStore.
         */
        private val dataStoresByFile = mutableMapOf<String, DataStore<Preferences>>()

        private fun dataStoreFor(context: Context): DataStore<Preferences> {
            val file = context.preferencesDataStoreFile("browser_tabs")
            synchronized(dataStoresByFile) {
                return dataStoresByFile.getOrPut(file.absolutePath) {
                    PreferenceDataStoreFactory.create(produceFile = { file })
                }
            }
        }

        /** Parses the stored JSON; any failure yields an empty list. */
        fun parse(raw: String): List<PersistedTab> {
            if (raw.isBlank()) return emptyList()
            return runCatching {
                val array = JSONArray(raw)
                val out = ArrayList<PersistedTab>(array.length())
                for (i in 0 until array.length()) {
                    val obj = array.optJSONObject(i) ?: continue
                    val id = obj.optString("id").trim()
                    val url = obj.optString("url")
                    if (id.isEmpty()) continue
                    out += PersistedTab(
                        id = id,
                        url = url,
                        title = obj.optString("title").takeIf { it.isNotEmpty() },
                        profile = obj.optString("profile", BrowserProfile.NORMAL.name),
                        groupId = obj.optString("groupId").takeIf { it.isNotEmpty() },
                        suspended = obj.optBoolean("suspended", false),
                    )
                }
                out
            }.getOrDefault(emptyList())
        }
    }
}
