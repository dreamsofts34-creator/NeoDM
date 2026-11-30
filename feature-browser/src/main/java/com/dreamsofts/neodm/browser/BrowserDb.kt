package com.dreamsofts.neodm.browser

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Update

/**
 * `browser.db` — separate Room database, version 1 (Phase 4.1/4.8,
 * data-model.md §2). Opened ONLY by the `:browser` process. Two
 * processes must never open one Room DB — that is why this is a second
 * database, and why it holds browser data only, never download state.
 * The engine never opens it (contracts §6.5). `exportSchema = true`;
 * the schema JSON is committed under `feature-browser/schemas/`.
 * Excluded from backup (`allowBackup=false` app-wide; the DB holds
 * URLs/history — it never goes to cloud backup).
 */

/** One tab (data-model §2 `tabs`). */
@Entity(tableName = "tabs")
data class TabEntity(
    @PrimaryKey
    val id: String,
    val url: String,
    val title: String? = null,
    /** Small favicon bytes; null when unknown. */
    val favicon: ByteArray? = null,
    /** Small thumbnail snapshot; null when none was taken. */
    val snapshot: ByteArray? = null,
    val scrollX: Int = 0,
    val scrollY: Int = 0,
    /** Form state as JSON; null when nothing was typed. */
    val formState: String? = null,
    /** `NORMAL` / `INCOGNITO` — incognito tabs are rows here, but their cookies/history live in the incognito `Profile`, never in this DB. */
    val profile: String = "NORMAL",
    val groupId: String? = null,
    @ColumnInfo(defaultValue = "0")
    val pinned: Boolean = false,
    val lastActiveAt: Long = 0,
    @ColumnInfo(defaultValue = "0")
    val suspended: Boolean = false,
)

/** One bookmark or folder (data-model §2 `bookmarks`). Folders are rows with a null url. */
@Entity(tableName = "bookmarks")
data class BookmarkEntity(
    @PrimaryKey
    val id: String,
    /** Null = root. */
    val parentId: String? = null,
    val title: String,
    val url: String? = null,
    val position: Int = 0,
    val createdAt: Long = 0,
)

/** One history visit (data-model §2 `history`). Indexed on `visitedAt` (desc) for paged queries. */
@Entity(
    tableName = "history",
    indices = [Index("visitedAt")],
)
data class HistoryEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val url: String,
    val title: String? = null,
    val visitedAt: Long = 0,
    val visitCount: Int = 1,
)

/** One saved offline page (data-model §2 `reading_list`). */
@Entity(tableName = "reading_list")
data class ReadingListEntity(
    @PrimaryKey
    val id: String,
    val url: String,
    val title: String? = null,
    /** Offline MHTML file path; the file lives in app-private storage. */
    val mhtmlPath: String,
    val savedAt: Long = 0,
)

/** Per-site permission memory (data-model §2 `permissions_per_site`). Camera/mic/location never default to ALLOW. */
@Entity(tableName = "permissions_per_site")
data class PermissionPerSiteEntity(
    /** Lower-cased host. */
    @PrimaryKey
    val host: String,
    /** ASK / ALLOW / DENY. */
    val camera: String = "ASK",
    val microphone: String = "ASK",
    val location: String = "ASK",
    val notifications: String = "ASK",
)

/** Per-site settings (data-model §2 `site_settings`). */
@Entity(tableName = "site_settings")
data class SiteSettingEntity(
    /** Lower-cased host. */
    @PrimaryKey
    val host: String,
    @ColumnInfo(defaultValue = "1")
    val javaScriptEnabled: Boolean = true,
    @ColumnInfo(defaultValue = "0")
    val thirdPartyCookies: Boolean = false,
    @ColumnInfo(defaultValue = "0")
    val desktopMode: Boolean = false,
    @ColumnInfo(defaultValue = "100")
    val textZoom: Int = 100,
    @ColumnInfo(defaultValue = "0")
    val adBlockerOff: Boolean = false,
)

/** One choosable search engine (data-model §2 `search_engines`). */
@Entity(tableName = "search_engines")
data class SearchEngineEntity(
    @PrimaryKey
    val id: String,
    val name: String,
    /** Search URL with `%s` for the query. */
    val searchUrl: String,
    val suggestUrl: String? = null,
    @ColumnInfo(defaultValue = "0")
    val isBuiltIn: Boolean = false,
)

/** `tabs` access. */
@Dao
interface TabDao {
    @Query("SELECT * FROM tabs ORDER BY lastActiveAt DESC")
    suspend fun getAll(): List<TabEntity>

    @Query("SELECT * FROM tabs WHERE id = :id")
    suspend fun getById(id: String): TabEntity?

    @Query("SELECT * FROM tabs WHERE suspended = 0 ORDER BY lastActiveAt DESC")
    suspend fun getLive(): List<TabEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(tab: TabEntity)

    @Update
    suspend fun update(tab: TabEntity)

    @Query("DELETE FROM tabs WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM tabs WHERE profile = :profile")
    suspend fun deleteByProfile(profile: String)

    @Query("DELETE FROM tabs WHERE id NOT IN (:ids)")
    suspend fun deleteNotIn(ids: List<String>)
}

/** `bookmarks` access. */
@Dao
interface BookmarkDao {
    @Query("SELECT * FROM bookmarks WHERE parentId IS :parentId ORDER BY position ASC")
    suspend fun getChildren(parentId: String?): List<BookmarkEntity>

    @Query("SELECT * FROM bookmarks WHERE id = :id")
    suspend fun getById(id: String): BookmarkEntity?

    @Query("SELECT * FROM bookmarks WHERE url IS NOT NULL AND (url LIKE '%' || :query || '%' OR title LIKE '%' || :query || '%') ORDER BY title ASC LIMIT :limit OFFSET :offset")
    suspend fun search(query: String, limit: Int, offset: Int): List<BookmarkEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(bookmark: BookmarkEntity)

    @Update
    suspend fun update(bookmark: BookmarkEntity)

    @Query("DELETE FROM bookmarks WHERE id = :id")
    suspend fun deleteById(id: String)
}

/** `history` access — indexed, paged queries (50k rows keep omnibox suggestions in budget). */
@Dao
interface HistoryDao {
    @Query("SELECT * FROM history ORDER BY visitedAt DESC LIMIT :limit OFFSET :offset")
    suspend fun getPaged(limit: Int, offset: Int): List<HistoryEntity>

    @Query("SELECT * FROM history WHERE url LIKE '%' || :query || '%' OR title LIKE '%' || :query || '%' ORDER BY visitedAt DESC LIMIT :limit OFFSET :offset")
    suspend fun search(query: String, limit: Int, offset: Int): List<HistoryEntity>

    @Query("SELECT COUNT(*) FROM history")
    suspend fun count(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entry: HistoryEntity)

    @Query("DELETE FROM history WHERE visitedAt >= :startMs AND visitedAt < :endMs")
    suspend fun deleteByRange(startMs: Long, endMs: Long)

    @Query("DELETE FROM history")
    suspend fun clearAll()
}

/** `reading_list` access. */
@Dao
interface ReadingListDao {
    @Query("SELECT * FROM reading_list ORDER BY savedAt DESC")
    suspend fun getAll(): List<ReadingListEntity>

    @Query("SELECT * FROM reading_list WHERE id = :id")
    suspend fun getById(id: String): ReadingListEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entry: ReadingListEntity)

    @Query("DELETE FROM reading_list WHERE id = :id")
    suspend fun deleteById(id: String)
}

/** `permissions_per_site` access. */
@Dao
interface PermissionsDao {
    @Query("SELECT * FROM permissions_per_site WHERE host = :host")
    suspend fun getByHost(host: String): PermissionPerSiteEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entry: PermissionPerSiteEntity)

    @Query("DELETE FROM permissions_per_site WHERE host = :host")
    suspend fun deleteByHost(host: String)
}

/** `site_settings` access. */
@Dao
interface SiteSettingsDao {
    @Query("SELECT * FROM site_settings WHERE host = :host")
    suspend fun getByHost(host: String): SiteSettingEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entry: SiteSettingEntity)

    @Query("DELETE FROM site_settings WHERE host = :host")
    suspend fun deleteByHost(host: String)
}

/** `search_engines` access. */
@Dao
interface SearchEngineDao {
    @Query("SELECT * FROM search_engines ORDER BY name ASC")
    suspend fun getAll(): List<SearchEngineEntity>

    @Query("SELECT * FROM search_engines WHERE id = :id")
    suspend fun getById(id: String): SearchEngineEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(engine: SearchEngineEntity)

    @Query("DELETE FROM search_engines WHERE id = :id")
    suspend fun deleteById(id: String)
}

@Database(
    entities = [
        TabEntity::class,
        BookmarkEntity::class,
        HistoryEntity::class,
        ReadingListEntity::class,
        PermissionPerSiteEntity::class,
        SiteSettingEntity::class,
        SearchEngineEntity::class,
    ],
    version = 1,
    exportSchema = true,
)
abstract class BrowserDb : RoomDatabase() {
    abstract fun tabDao(): TabDao
    abstract fun bookmarkDao(): BookmarkDao
    abstract fun historyDao(): HistoryDao
    abstract fun readingListDao(): ReadingListDao
    abstract fun permissionsDao(): PermissionsDao
    abstract fun siteSettingsDao(): SiteSettingsDao
    abstract fun searchEngineDao(): SearchEngineDao
}
