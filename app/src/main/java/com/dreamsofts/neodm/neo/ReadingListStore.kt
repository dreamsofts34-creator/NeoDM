package com.dreamsofts.neodm.neo

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject

/** One saved-for-later page. `addedAt` is epoch millis (newest first). */
data class ReadingListEntry(
    val url: String,
    val title: String,
    val addedAt: Long,
)

/**
 * The reading list (Lane G4 — Chrome menu "Add to reading list"):
 * pages saved for later, persisted in a dedicated `:app` DataStore
 * (`reading-list` preferences) — the same JSON-array-string pattern
 * as [HistoryStore] / [BookmarkStore].
 *
 * Storage: one JSON array string —
 * `[{"url": "...", "title": "...", "addedAt": 123}]`, newest first,
 * capped at [MAX_ENTRIES]. A corrupt or unparseable value loads as
 * an empty list (never a crash, never a fake entry).
 */
class ReadingListStore(
    private val dataStore: DataStore<Preferences>,
) {
    /** Production constructor: the `reading-list` preferences file. */
    constructor(context: Context) : this(
        PreferenceDataStoreFactory.create(
            produceFile = { context.preferencesDataStoreFile("reading-list") },
        ),
    )

    /** The stored entries, newest first; empty on a fresh install. */
    val entries: Flow<List<ReadingListEntry>> =
        dataStore.data.map { parse(it[ENTRIES_KEY].orEmpty()) }

    /** Reads the current list once (startup load). */
    suspend fun load(): List<ReadingListEntry> = entries.first()

    /** Replaces the whole list (called on every add / remove). */
    suspend fun save(list: List<ReadingListEntry>) {
        val json = JSONArray()
        for (item in list.take(MAX_ENTRIES)) {
            val obj = JSONObject()
            obj.put("url", item.url)
            obj.put("title", item.title)
            obj.put("addedAt", item.addedAt)
            json.put(obj)
        }
        dataStore.edit { it[ENTRIES_KEY] = json.toString() }
    }

    companion object {
        /** The reading-list cap (matches the history archive cap's order of magnitude). */
        const val MAX_ENTRIES: Int = 500

        private val ENTRIES_KEY = stringPreferencesKey("reading_list_json")

        /** Parses the stored JSON; any failure yields an empty list. */
        fun parse(raw: String): List<ReadingListEntry> {
            if (raw.isBlank()) return emptyList()
            return runCatching {
                val array = JSONArray(raw)
                val out = ArrayList<ReadingListEntry>(array.length())
                for (i in 0 until array.length()) {
                    val obj = array.optJSONObject(i) ?: continue
                    val url = obj.optString("url").trim()
                    val title = obj.optString("title").trim()
                    val addedAt = obj.optLong("addedAt", 0L)
                    if (url.isNotEmpty()) out += ReadingListEntry(url, title, addedAt)
                }
                out
            }.getOrDefault(emptyList())
        }
    }
}
