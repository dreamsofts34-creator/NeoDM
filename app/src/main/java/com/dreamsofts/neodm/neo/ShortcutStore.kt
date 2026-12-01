package com.dreamsofts.neodm.neo

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.preferencesDataStoreFile
import com.neodm.ui.model.CustomShortcut
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject

/**
 * Custom browser shortcuts (spec 013, A2): the user-added tiles on the
 * browser home, persisted in a dedicated `:app` DataStore (`shortcuts`
 * preferences) — deliberately NOT an EngineSettings key, so the
 * shortcuts never depend on the settings layer. Owned by the
 * coordinator (MainActivity) as a lazy singleton; the browser home
 * reads it once at startup and writes on every add/remove.
 *
 * Storage: one JSON array string — `[{"name": "...", "url": "..."}]`.
 * A corrupt or unparseable value loads as an empty list (never a
 * crash, never a fake shortcut). Built-in shortcuts live in
 * [com.neodm.ui.model.ShortcutUrls] and are never stored here.
 */
class ShortcutStore(
    private val dataStore: DataStore<Preferences>,
) {
    /** Production constructor: the `shortcuts` preferences file. */
    constructor(context: Context) : this(
        PreferenceDataStoreFactory.create(
            produceFile = { context.preferencesDataStoreFile("shortcuts") },
        ),
    )

    /** The stored custom shortcuts, in add order; empty on a fresh install. */
    val shortcuts: Flow<List<CustomShortcut>> =
        dataStore.data.map { parse(it[SHORTCUTS_KEY].orEmpty()) }

    /** Reads the current list once (startup load). */
    suspend fun load(): List<CustomShortcut> = shortcuts.first()

    /** Replaces the whole custom list (called on every add/remove). */
    suspend fun save(list: List<CustomShortcut>) {
        val json = JSONArray()
        for (item in list) {
            val obj = JSONObject()
            obj.put("name", item.name)
            obj.put("url", item.url)
            json.put(obj)
        }
        dataStore.edit { it[SHORTCUTS_KEY] = json.toString() }
    }

    companion object {
        private val SHORTCUTS_KEY = stringPreferencesKey("custom_shortcuts_json")

        /** Parses the stored JSON; any failure yields an empty list. */
        fun parse(raw: String): List<CustomShortcut> {
            if (raw.isBlank()) return emptyList()
            return runCatching {
                val array = JSONArray(raw)
                val out = ArrayList<CustomShortcut>(array.length())
                for (i in 0 until array.length()) {
                    val obj = array.optJSONObject(i) ?: continue
                    val name = obj.optString("name").trim()
                    val url = obj.optString("url").trim()
                    if (name.isNotEmpty() && url.isNotEmpty()) out += CustomShortcut(name, url)
                }
                out
            }.getOrDefault(emptyList())
        }
    }
}
