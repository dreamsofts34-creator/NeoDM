package com.dreamsofts.neodm.neo

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.preferencesDataStoreFile
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject

/** One saved page. `addedAt` is epoch millis (newest first in the list). `folderId` is the folder it lives in (null = no folder). */
data class Bookmark(
    val url: String,
    val title: String,
    val addedAt: Long,
    val folderId: String? = null,
)

/** One bookmark folder (spec 021 B-02, one level — no nested folders). */
data class BookmarkFolder(
    val id: String,
    val name: String,
    val createdAt: Long,
)

/**
 * Browser bookmarks (spec 013, A5): the user's saved pages, persisted
 * in a dedicated `:app` DataStore (`bookmarks` preferences) — the same
 * pattern as [ShortcutStore].
 *
 * Why not `browser.db`: the `BookmarkDao` lives in `browser.db`, which
 * only the `:browser` process may open, and production code never
 * writes to it (verified 2026-11-30 — the DAO is only read). The real
 * browser runs in the main process, so the app's own store IS the
 * bookmark store. If the browser process ever starts writing
 * bookmarks, the AIDL bridge (`IBrowserService`) is the integration
 * point — not a second store.
 *
 * Storage: one JSON array string —
 * `[{"url": "...", "title": "...", "addedAt": 123}]`, newest first.
 * A corrupt or unparseable value loads as an empty list (never a
 * crash, never a fake bookmark).
 */
class BookmarkStore(
    private val dataStore: DataStore<Preferences>,
) {
    /** Production constructor: the `bookmarks` preferences file. */
    constructor(context: Context) : this(
        PreferenceDataStoreFactory.create(
            produceFile = { context.preferencesDataStoreFile("bookmarks") },
        ),
    )

    /** The stored bookmarks, newest first; empty on a fresh install. */
    val bookmarks: Flow<List<Bookmark>> =
        dataStore.data.map { parse(it[BOOKMARKS_KEY].orEmpty()) }

    /** Reads the current list once (startup load). */
    suspend fun load(): List<Bookmark> = bookmarks.first()

    /** Replaces the whole list (called on every add/remove). */
    suspend fun save(list: List<Bookmark>) {
        val json = JSONArray()
        for (item in list) {
            val obj = JSONObject()
            obj.put("url", item.url)
            obj.put("title", item.title)
            obj.put("addedAt", item.addedAt)
            if (item.folderId != null) obj.put("folderId", item.folderId)
            json.put(obj)
        }
        dataStore.edit { it[BOOKMARKS_KEY] = json.toString() }
    }

    /** The stored folders; empty on a fresh install. */
    val folders: Flow<List<BookmarkFolder>> =
        dataStore.data.map { parseFolders(it[FOLDERS_KEY].orEmpty()) }

    /** Reads the current folders once (startup load). */
    suspend fun loadFolders(): List<BookmarkFolder> = folders.first()

    /** Replaces the whole folder list (called on every folder add/remove). */
    suspend fun saveFolders(list: List<BookmarkFolder>) {
        val json = JSONArray()
        for (item in list) {
            val obj = JSONObject()
            obj.put("id", item.id)
            obj.put("name", item.name)
            obj.put("createdAt", item.createdAt)
            json.put(obj)
        }
        dataStore.edit { it[FOLDERS_KEY] = json.toString() }
    }

    companion object {
        private val BOOKMARKS_KEY = stringPreferencesKey("bookmarks_json")
        private val FOLDERS_KEY = stringPreferencesKey("bookmark_folders_json")

        /** Parses the stored JSON; any failure yields an empty list. */
        fun parse(raw: String): List<Bookmark> {
            if (raw.isBlank()) return emptyList()
            return runCatching {
                val array = JSONArray(raw)
                val out = ArrayList<Bookmark>(array.length())
                for (i in 0 until array.length()) {
                    val obj = array.optJSONObject(i) ?: continue
                    val url = obj.optString("url").trim()
                    val title = obj.optString("title").trim()
                    val addedAt = obj.optLong("addedAt", 0L)
                    // Old entries predate folders — no folderId key means no folder.
                    val folderId = obj.optString("folderId").trim().takeIf { it.isNotEmpty() }
                    if (url.isNotEmpty()) out += Bookmark(url, title, addedAt, folderId)
                }
                out
            }.getOrDefault(emptyList())
        }

        /** Parses the stored folder JSON; any failure yields an empty list. */
        fun parseFolders(raw: String): List<BookmarkFolder> {
            if (raw.isBlank()) return emptyList()
            return runCatching {
                val array = JSONArray(raw)
                val out = ArrayList<BookmarkFolder>(array.length())
                for (i in 0 until array.length()) {
                    val obj = array.optJSONObject(i) ?: continue
                    val id = obj.optString("id").trim()
                    val name = obj.optString("name").trim()
                    val createdAt = obj.optLong("createdAt", 0L)
                    if (id.isNotEmpty() && name.isNotEmpty()) out += BookmarkFolder(id, name, createdAt)
                }
                out
            }.getOrDefault(emptyList())
        }
    }
}
