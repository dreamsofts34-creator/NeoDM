package com.dreamsofts.neodm.data

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query

/**
 * One per-site auto-capture rule (Phase 4.10, FR-477, data-model §1.3).
 * One row per host (lower-cased). The browser reads site rules over IPC
 * (via `BrowserBridge`); it never opens the main Room DB (FR-478).
 * Created by `MIGRATION_3_4`; schema v4.
 */
@Entity(tableName = "site_rules")
data class SiteRuleEntity(
    /** Lower-cased URL host. One row per host. */
    @PrimaryKey
    val host: String,
    /** ASK / AUTO / NEVER — what happens when this site offers a download. Default ASK. */
    val captureMode: String = CAPTURE_ASK,
    /** Destination folder reference for this site's downloads; null = default. */
    val folderRef: String? = null,
    /** UA profile name for this site; null = default UA. */
    val uaProfile: String? = null,
    /** Per-site connection cap; null = tier default. Clamped to the tier ceiling — a site rule never raises the cap above what the tier allows. */
    val maxConnections: Int? = null,
    /** Opaque reference to extra headers for this site (never header values). */
    val extraHeadersRef: String? = null,
    /**
     * Phase 3.14 (T097): opaque alias of the site credential in the
     * 3.6 store (`user:pass` for Basic auth). Null = no site auth.
     * The value itself is never stored here — only the alias.
     */
    val credentialRef: String? = null,
) {
    companion object {
        const val CAPTURE_ASK: String = "ASK"
        const val CAPTURE_AUTO: String = "AUTO"
        const val CAPTURE_NEVER: String = "NEVER"
    }
}

/** `site_rules` access (Phase 4.10). */
@Dao
interface SiteRuleDao {

    @Query("SELECT * FROM site_rules WHERE host = :host")
    suspend fun getByHost(host: String): SiteRuleEntity?

    /** All rules, for the Power screen list (Phase 3.14, T102). */
    @Query("SELECT * FROM site_rules ORDER BY host ASC")
    suspend fun all(): List<SiteRuleEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(rule: SiteRuleEntity)

    @Query("DELETE FROM site_rules WHERE host = :host")
    suspend fun deleteByHost(host: String)
}
