package com.dreamsofts.neodm.browser.adblock

import android.content.Context
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * One filter-list source (spec 025 Batch C, §7): the list store with
 * exactly 1DM's columns — `uuid, enabled, name, source_type,
 * source_url, local_path, order_id` (FEATURE_MAP §7, table
 * `adblocker_filter_source_details`). This is a NEW, main-process
 * database (`filter_lists.db`): the browser WebView lives in the main
 * process, and `BrowserDb` is never opened anywhere in the tree, so
 * the filter store does not go there (opening `BrowserDb` in main
 * would break its documented "opened ONLY by the :browser process"
 * contract).
 *
 * [licence] is NeoDM's own field (not 1DM's): the verified licence
 * verdict for the list, shown in Settings before the user enables a
 * list. A list whose licence is copyleft (GPL/CC BY-SA) or unverified
 * is seeded DISABLED and is never downloaded or compiled unless the
 * user explicitly subscribes to it.
 */
@Entity(tableName = "filter_sources")
data class FilterSourceEntity(
    @PrimaryKey
    val uuid: String,
    val enabled: Boolean,
    val name: String,
    /** `remote` (downloaded from [sourceUrl]) or `local` (bundled asset). */
    @ColumnInfo(name = "source_type")
    val sourceType: String,
    @ColumnInfo(name = "source_url")
    val sourceUrl: String,
    /** Downloaded file name under the filter dir, or the asset name for local lists; null until downloaded. */
    @ColumnInfo(name = "local_path")
    val localPath: String?,
    @ColumnInfo(name = "order_id")
    val orderId: Int,
    /** The verified licence verdict (e.g. `MIT`, `CC BY 3.0`, `GPL-3.0 — not shipped`). */
    val licence: String,
)

/** One whitelisted host (ad-blocking off for it). */
@Entity(tableName = "whitelist")
data class WhitelistEntity(
    @PrimaryKey
    val host: String,
)

/** One user-written manual rule or host (the manual engine's source). */
@Entity(tableName = "manual_filters")
data class ManualFilterEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    /** The rule text as the user wrote it (a filter line or a bare hostname). */
    val text: String,
    /** `rule` or `host`. */
    val kind: String,
    val createdAt: Long = 0,
)

@Dao
interface FilterSourceDao {
    @Query("SELECT * FROM filter_sources ORDER BY order_id ASC")
    suspend fun getAll(): List<FilterSourceEntity>

    @Query("SELECT * FROM filter_sources WHERE uuid = :uuid")
    suspend fun getByUuid(uuid: String): FilterSourceEntity?

    @Query("SELECT * FROM filter_sources WHERE enabled = 1 ORDER BY order_id ASC")
    suspend fun getEnabled(): List<FilterSourceEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(source: FilterSourceEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAll(sources: List<FilterSourceEntity>)

    @Query("UPDATE filter_sources SET enabled = :enabled WHERE uuid = :uuid")
    suspend fun setEnabled(uuid: String, enabled: Boolean)

    @Query("UPDATE filter_sources SET local_path = :localPath WHERE uuid = :uuid")
    suspend fun setLocalPath(uuid: String, localPath: String?)
}

@Dao
interface WhitelistDao {
    @Query("SELECT host FROM whitelist ORDER BY host ASC")
    suspend fun getAll(): List<String>

    @Query("INSERT OR IGNORE INTO whitelist (host) VALUES (:host)")
    suspend fun add(host: String)

    @Query("DELETE FROM whitelist WHERE host = :host")
    suspend fun remove(host: String)
}

@Dao
interface ManualFilterDao {
    @Query("SELECT * FROM manual_filters ORDER BY createdAt ASC")
    suspend fun getAll(): List<ManualFilterEntity>

    @Insert
    suspend fun add(filter: ManualFilterEntity): Long

    @Query("DELETE FROM manual_filters WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM manual_filters")
    suspend fun deleteAll()
}

/**
 * The filter-list seed (spec 025 Batch C, §7): the same 20 public
 * lists 1DM seeds, with their EXACT public URLs (FEATURE_MAP §7),
 * plus NeoDM's own list (row 21, written by us). Each row carries its
 * verified licence verdict (researched 2026-12-02, recorded in
 * proof-batch-c.md):
 *
 * ENABLED by default (licence verified compatible with a
 * closed-source app): NeoDM own list, Online Malicious URL Blocklist
 * (CC0-1.0 + MIT), Fanboy's Annoyance (CC BY 3.0, attribution-only),
 * Easylist Cookie List (CC BY 3.0, attribution-only), FFAdblock (MIT).
 *
 * DISABLED by default (never downloaded, never compiled, never
 * bundled unless the user explicitly subscribes — the UI shows the
 * licence before enabling): EasyList + EasyPrivacy + Adblock Warning
 * Removal (GPL-3.0+ / CC BY-SA 3.0+), uBlock filters + Unbreak +
 * Badware + Privacy + Resource abuse + Annoyances (GPL-3.0), AdGuard
 * Base + Mobile Ads + Annoyances (GPL-3.0), OISD Abp Full (GPL-3.0),
 * AakList (CC BY-SA 4.0 — share-alike; licence verified on the
 * AakList repo file, not re-verified for the seeded reek URL),
 * Peter Lowe's list (no licence statement anywhere — unverified),
 * 1DM filters (1DM's own list; the URL does not resolve from here —
 * unverified).
 */
object FilterListSeed {
    const val NEODM_OWN_UUID: String = "neodm-own"

    fun seedRows(): List<FilterSourceEntity> = listOf(
        row("1dm-filters", false, "1DM filters", "remote", "https://www.apps2sd.info/idm/filters.txt", 1, "Unknown — 1DM's own list; URL does not resolve (unverified)"),
        row("easylist", false, "EasyList", "remote", "https://easylist.to/easylist/easylist.txt", 2, "GPL-3.0+ / CC BY-SA 3.0+ (copyleft — not shipped)"),
        row("ublock-filters", false, "uBlock filters", "remote", "https://raw.githubusercontent.com/uBlockOrigin/uAssets/master/filters/filters.txt", 3, "GPL-3.0 (copyleft — not shipped)"),
        row("adguard-base", false, "AdGuard Base filter", "remote", "https://filters.adtidy.org/extension/ublock/filters/2_without_easylist.txt", 4, "GPL-3.0 (copyleft — not shipped)"),
        row("easyprivacy", false, "EasyPrivacy", "remote", "https://easylist.to/easylist/easyprivacy.txt", 5, "GPL-3.0+ / CC BY-SA 3.0+ (copyleft — not shipped)"),
        row("peter-lowe", false, "Peter Lowe's Ad server list", "remote", "https://pgl.yoyo.org/adservers/serverlist.php?hostformat=hosts&showintro=1&mimetype=plaintext", 6, "No licence statement (unverified — not shipped)"),
        row("aaklist", false, "AakList", "remote", "https://raw.githubusercontent.com/reek/anti-adblock-killer/master/anti-adblock-killer-filters.txt", 7, "CC BY-SA 4.0 (share-alike — not shipped)"),
        row("adblock-warning-removal", false, "Adblock Warning Removal List", "remote", "https://easylist-downloads.adblockplus.org/antiadblockfilters.txt", 8, "GPL-3.0+ / CC BY-SA 3.0+ (copyleft — not shipped)"),
        row("ublock-unbreak", false, "uBlock Unbreak", "remote", "https://raw.githubusercontent.com/uBlockOrigin/uAssets/master/filters/unbreak.txt", 9, "GPL-3.0 (copyleft — not shipped)"),
        row("adguard-mobile-ads", false, "AdGuard Mobile Ads filter", "remote", "https://filters.adtidy.org/extension/ublock/filters/11.txt", 10, "GPL-3.0 (copyleft — not shipped)"),
        row("ublock-badware", false, "uBlock Badware risks", "remote", "https://raw.githubusercontent.com/uBlockOrigin/uAssets/master/filters/badware.txt", 11, "GPL-3.0 (copyleft — not shipped)"),
        row("ublock-privacy", false, "uBlock Privacy", "remote", "https://raw.githubusercontent.com/uBlockOrigin/uAssets/master/filters/privacy.txt", 12, "GPL-3.0 (copyleft — not shipped)"),
        row("ublock-resource-abuse", false, "uBlock Resource abuse", "remote", "https://raw.githubusercontent.com/uBlockOrigin/uAssets/master/filters/resource-abuse.txt", 13, "GPL-3.0 (copyleft — not shipped)"),
        row("urlhaus-malicious", true, "Online Malicious URL Blocklist", "remote", "https://malware-filter.gitlab.io/malware-filter/urlhaus-filter-online.txt", 14, "CC0-1.0 (URLhaus data) + MIT (wrapper)"),
        row("adguard-annoyances", false, "AdGuard Annoyances filter", "remote", "https://filters.adtidy.org/extension/ublock/filters/14.txt", 15, "GPL-3.0 (copyleft — not shipped)"),
        row("fanboy-annoyance", true, "Fanboy's Annoyance List", "remote", "https://secure.fanboy.co.nz/fanboy-annoyance.txt", 16, "CC BY 3.0 (attribution-only)"),
        row("ublock-annoyances", false, "uBlock Annoyances", "remote", "https://raw.githubusercontent.com/uBlockOrigin/uAssets/master/filters/annoyances-others.txt", 17, "GPL-3.0 (copyleft — not shipped)"),
        row("easylist-cookie", true, "Easylist Cookie List", "remote", "https://secure.fanboy.co.nz/fanboy-cookiemonster.txt", 18, "CC BY 3.0 (attribution-only)"),
        row("oisd-full", false, "OISD Abp Full", "remote", "https://abp.oisd.nl", 19, "GPL-3.0 (copyleft — not shipped)"),
        row("ffadblock", true, "FFAdblock", "remote", "https://raw.githubusercontent.com/bogachenko/fuckfuckadblock/master/fuckfuckadblock.txt", 20, "MIT"),
        row(NEODM_OWN_UUID, true, "NeoDM filter list", "local", "asset://neodm-filters.txt", 21, "NeoDM's own list (no licence issue)"),
    )

    private fun row(
        uuid: String, enabled: Boolean, name: String, sourceType: String,
        sourceUrl: String, orderId: Int, licence: String,
    ) = FilterSourceEntity(
        uuid = uuid, enabled = enabled, name = name, sourceType = sourceType,
        sourceUrl = sourceUrl, localPath = if (sourceType == "local") "neodm-filters.txt" else null,
        orderId = orderId, licence = licence,
    )
}

/**
 * The legacy-UUID migration map (spec 025 Batch C, §7): 1DM's store
 * migrated old list UUIDs to new source URLs. NeoDM has no legacy
 * UUID store — the old hostname list (`neodm-blocklist.txt`) never
 * had UUIDs — so the map is empty and the migration is a no-op on
 * first install. The map exists so a future legacy UUID can be
 * recorded here instead of being silently dropped.
 */
object FilterListMigration {
    /** Legacy UUID → current source URL. Empty: no legacy UUIDs exist in this tree. */
    val legacyUuidToUrl: Map<String, String> = emptyMap()

    /** Returns the current source URL for a legacy UUID, or null when the UUID is unknown. */
    fun migrateLegacyUuid(uuid: String): String? = legacyUuidToUrl[uuid]
}

@Database(
    entities = [FilterSourceEntity::class, WhitelistEntity::class, ManualFilterEntity::class],
    version = 1,
    exportSchema = true,
)
abstract class FilterDb : RoomDatabase() {
    abstract fun filterSourceDao(): FilterSourceDao
    abstract fun whitelistDao(): WhitelistDao
    abstract fun manualFilterDao(): ManualFilterDao

    companion object {
        const val DATABASE_NAME: String = "filter_lists.db"

        fun open(context: Context): FilterDb =
            Room.databaseBuilder(context.applicationContext, FilterDb::class.java, DATABASE_NAME)
                .addCallback(object : Callback() {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        super.onCreate(db)
                        // First install: seed the 20 public lists + our own list.
                        // (Room runs this on the DB thread; plain SQL keeps
                        // the seed independent of the entity mapping.)
                        for (row in FilterListSeed.seedRows()) {
                            db.execSQL(
                                "INSERT OR IGNORE INTO filter_sources " +
                                    "(uuid, enabled, name, source_type, source_url, local_path, order_id, licence) " +
                                    "VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                                arrayOf<Any?>(row.uuid, if (row.enabled) 1 else 0, row.name, row.sourceType, row.sourceUrl, row.localPath, row.orderId, row.licence),
                            )
                        }
                    }
                })
                .build()
    }
}
