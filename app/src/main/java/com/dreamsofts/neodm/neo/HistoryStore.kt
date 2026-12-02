package com.dreamsofts.neodm.neo

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.preferencesDataStoreFile
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject

/** One visited page. `visitedAt` is epoch millis (newest first). */
data class HistoryEntry(
    val url: String,
    val title: String,
    val visitedAt: Long,
)

/**
 * Browser history (spec 013, A5): the visited pages, persisted in a
 * dedicated `:app` DataStore (`history` preferences) — the same
 * pattern as [ShortcutStore].
 *
 * Why not `browser.db`: the `HistoryDao` lives in `browser.db`, which
 * only the `:browser` process may open, and production code never
 * writes to it (verified 2026-11-30 — the DAO is only read by the
 * old omnibox suggestions). The real browser runs in the main process
 * and is the only place that sees page loads, so the app's own store
 * IS the history store. The AIDL bridge (`IBrowserService`) has no
 * history query and would return an empty list even if it did — the
 * store is empty. If the browser process ever starts writing history,
 * the bridge is the integration point — not a second store.
 *
 * Storage: one JSON array string —
 * `[{"url": "...", "title": "...", "visitedAt": 123}]`, newest first,
 * capped at [MAX_ENTRIES] (older entries are dropped on save). A
 * corrupt or unparseable value loads as an empty list (never a crash,
 * never a fake entry).
 */
class HistoryStore(
    private val dataStore: DataStore<Preferences>,
) {
    /** Production constructor: the `history` preferences file. */
    constructor(context: Context) : this(
        PreferenceDataStoreFactory.create(
            produceFile = { context.preferencesDataStoreFile("history") },
        ),
    )

    /** The stored entries, newest first; empty on a fresh install. */
    val history: Flow<List<HistoryEntry>> =
        dataStore.data.map { parse(it[HISTORY_KEY].orEmpty()) }

    /** Reads the current list once (startup load). */
    suspend fun load(): List<HistoryEntry> = history.first()

    /** Replaces the whole list (called on every visit / delete / clear). */
    suspend fun save(list: List<HistoryEntry>) {
        val limit = loadLimit()
        val json = JSONArray()
        for (item in list.take(limit)) {
            val obj = JSONObject()
            obj.put("url", item.url)
            obj.put("title", item.title)
            obj.put("visitedAt", item.visitedAt)
            json.put(obj)
        }
        dataStore.edit { it[HISTORY_KEY] = json.toString() }
    }

    /**
     * Spec 025 UX-02: the user-set history entry cap (the History
     * screen's limit dialog). [save] enforces it, so a stored list
     * can never grow past what the user chose.
     */
    suspend fun loadLimit(): Int = dataStore.data.map { it[LIMIT_KEY] ?: MAX_ENTRIES }.first()

    /** Persists the history entry cap. */
    suspend fun saveLimit(limit: Int) {
        dataStore.edit { it[LIMIT_KEY] = limit.coerceIn(1, MAX_ENTRIES) }
    }

    companion object {
        /** The history cap (matches the archive cap in NeoState). */
        const val MAX_ENTRIES: Int = 1000

        private val HISTORY_KEY = stringPreferencesKey("history_json")
        private val LIMIT_KEY = intPreferencesKey("history_limit")

        /** Parses the stored JSON; any failure yields an empty list. */
        fun parse(raw: String): List<HistoryEntry> {
            if (raw.isBlank()) return emptyList()
            return runCatching {
                val array = JSONArray(raw)
                val out = ArrayList<HistoryEntry>(array.length())
                for (i in 0 until array.length()) {
                    val obj = array.optJSONObject(i) ?: continue
                    val url = obj.optString("url").trim()
                    val title = obj.optString("title").trim()
                    val visitedAt = obj.optLong("visitedAt", 0L)
                    if (url.isNotEmpty()) out += HistoryEntry(url, title, visitedAt)
                }
                out
            }.getOrDefault(emptyList())
        }
    }
}
