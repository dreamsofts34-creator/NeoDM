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
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * 1 → 2 (spec 025 Batch A): the thirteen new `site_settings`
 * columns (§21 minimal). Pure `ADD COLUMN` with the entity
 * defaults, so existing rows keep their values and the new fields
 * read as their defaults. The statements are the migration's
 * contract — [MIGRATION_1_2_STATEMENTS] is what the migration test
 * runs against a real SQLite database.
 */
val MIGRATION_1_2_STATEMENTS: List<String> = listOf(
    "ALTER TABLE site_settings ADD COLUMN blockWebsite INTEGER NOT NULL DEFAULT 0",
    "ALTER TABLE site_settings ADD COLUMN blockImages INTEGER NOT NULL DEFAULT 0",
    "ALTER TABLE site_settings ADD COLUMN popupHandling INTEGER NOT NULL DEFAULT 0",
    "ALTER TABLE site_settings ADD COLUMN captureResources INTEGER NOT NULL DEFAULT 0",
    "ALTER TABLE site_settings ADD COLUMN skipDownloadEditor INTEGER NOT NULL DEFAULT 0",
    "ALTER TABLE site_settings ADD COLUMN useragent INTEGER NOT NULL DEFAULT 0",
    "ALTER TABLE site_settings ADD COLUMN darkMode INTEGER NOT NULL DEFAULT 0",
    "ALTER TABLE site_settings ADD COLUMN cookies INTEGER NOT NULL DEFAULT 1",
    "ALTER TABLE site_settings ADD COLUMN doNotTrack INTEGER NOT NULL DEFAULT 0",
    "ALTER TABLE site_settings ADD COLUMN saveData INTEGER NOT NULL DEFAULT 0",
    "ALTER TABLE site_settings ADD COLUMN blockWebRTCLeak INTEGER NOT NULL DEFAULT 0",
    "ALTER TABLE site_settings ADD COLUMN ignoreSSLErrors INTEGER NOT NULL DEFAULT 0",
    "ALTER TABLE site_settings ADD COLUMN httpsEverywhere INTEGER NOT NULL DEFAULT 0",
)

val MIGRATION_1_2: Migration = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        for (statement in MIGRATION_1_2_STATEMENTS) db.execSQL(statement)
    }
}

/**
 * 2 → 3 (spec 025 Batch F, §5 rows 22–24): per-site media
 * columns (legacy — unread since the sniffer that read them was
 * removed 2026-12-08; the columns stay so the schema stays at v3
 * with no new migration), plus the `captureResources` default
 * correction.
 *
 * 1DM's `m9076(pageUrl, true, null)` captures by default
 * (DECOMPILE.md:258) — Batch A's `false` would leave media
 * capture empty for every site with no override (no UI ever
 * sets the flag). The `UPDATE` flips every existing row to 1 (no
 * UI ever set it false, so no user choice is lost); new rows take
 * the entity's `defaultValue = "1"`. The seven new columns are
 * pure `ADD COLUMN` with the entity defaults. The statements are
 * the migration's contract — [MIGRATION_2_3_STATEMENTS] is what
 * the migration test runs against a real SQLite database.
 */
val MIGRATION_2_3_STATEMENTS: List<String> = listOf(
    "ALTER TABLE site_settings ADD COLUMN cacheIFrameUrls INTEGER NOT NULL DEFAULT 1",
    "ALTER TABLE site_settings ADD COLUMN additionalContentTypes TEXT NOT NULL DEFAULT ''",
    "ALTER TABLE site_settings ADD COLUMN additionalFileExtensions TEXT NOT NULL DEFAULT ''",
    "ALTER TABLE site_settings ADD COLUMN additionalFileTypeAndContentType TEXT NOT NULL DEFAULT ''",
    "ALTER TABLE site_settings ADD COLUMN additionalResourceSniffing INTEGER NOT NULL DEFAULT 0",
    "ALTER TABLE site_settings ADD COLUMN additionalResourceContentTypes TEXT NOT NULL DEFAULT ''",
    "ALTER TABLE site_settings ADD COLUMN additionalResourceExtensions TEXT NOT NULL DEFAULT ''",
    "UPDATE site_settings SET captureResources = 1",
)

val MIGRATION_2_3: Migration = object : Migration(2, 3) {
    override fun migrate(db: SupportSQLiteDatabase) {
        for (statement in MIGRATION_2_3_STATEMENTS) db.execSQL(statement)
    }
}

/**
 * `browser.db` — separate Room database, version 2 (Phase 4.1/4.8,
 * data-model.md §2; v2 adds the spec 025 §21-minimal per-site
 * columns, see [MIGRATION_1_2]). Opened ONLY by the `:browser`
 * process. Two processes must never open one Room DB — that is why
 * this is a second database, and why it holds browser data only,
 * never download state. The engine never opens it (contracts §6.5).
 * `exportSchema = true`; the schema JSON is committed under
 * `feature-browser/schemas/`. Excluded from backup
 * (`allowBackup=false` app-wide; the DB holds URLs/history — it
 * never goes to cloud backup).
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
    // Spec 025 Batch A (§21 minimal): the thirteen new per-site
    // fields. Defaults match [SiteSettings] (cookies on, the rest
    // off / 0). `popupsAllowed` stays DataStore-only (spec 021 B-09).
    @ColumnInfo(defaultValue = "0")
    val blockWebsite: Boolean = false,
    @ColumnInfo(defaultValue = "0")
    val blockImages: Boolean = false,
    @ColumnInfo(defaultValue = "0")
    val popupHandling: Int = 0,
    // Spec 025 Batch F (§5 rows 22–24): capture on by default
    // (1DM's m9076 default true — DECOMPILE.md:258). The v1→v2
    // migration wrote DEFAULT 0; MIGRATION_2_3 flips existing rows
    // to 1 and new rows take this default.
    @ColumnInfo(defaultValue = "1")
    val captureResources: Boolean = true,
    @ColumnInfo(defaultValue = "0")
    val skipDownloadEditor: Boolean = false,
    @ColumnInfo(defaultValue = "0")
    val useragent: Int = 0,
    @ColumnInfo(defaultValue = "0")
    val darkMode: Boolean = false,
    @ColumnInfo(defaultValue = "1")
    val cookies: Boolean = true,
    @ColumnInfo(defaultValue = "0")
    val doNotTrack: Boolean = false,
    @ColumnInfo(defaultValue = "0")
    val saveData: Boolean = false,
    @ColumnInfo(defaultValue = "0")
    val blockWebRTCLeak: Boolean = false,
    @ColumnInfo(defaultValue = "0")
    val ignoreSSLErrors: Boolean = false,
    @ColumnInfo(defaultValue = "0")
    val httpsEverywhere: Boolean = false,
    // Spec 025 Batch F (§5 rows 22–24): per-site media lists
    // (legacy — unread since the sniffer was removed 2026-12-08).
    // The sets are comma-separated TEXT (a site's extra
    // content types / extensions); the combined
    // file-type-and-content-type string is stored as-is.
    @ColumnInfo(defaultValue = "1")
    val cacheIFrameUrls: Boolean = true,
    @ColumnInfo(defaultValue = "''")
    val additionalContentTypes: String = "",
    @ColumnInfo(defaultValue = "''")
    val additionalFileExtensions: String = "",
    @ColumnInfo(defaultValue = "''")
    val additionalFileTypeAndContentType: String = "",
    @ColumnInfo(defaultValue = "0")
    val additionalResourceSniffing: Boolean = false,
    @ColumnInfo(defaultValue = "''")
    val additionalResourceContentTypes: String = "",
    @ColumnInfo(defaultValue = "''")
    val additionalResourceExtensions: String = "",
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
    version = 3,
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
