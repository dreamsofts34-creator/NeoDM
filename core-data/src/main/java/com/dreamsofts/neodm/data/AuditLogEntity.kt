package com.dreamsofts.neodm.data

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

/**
 * One row per AI action (Phase 7.8, spec 011 data-model.md §1.3,
 * contract §13). Ring buffer, 500 rows (Decision 7-8). Separate table
 * from `heal_log` — different purpose, different readers.
 *
 * Redaction happens at write time — no credential, token, or
 * URL-with-credentials may ever appear in `argsRedacted`. The write is
 * fire-and-forget and MUST NEVER break the tool call (FR-776): a failed
 * write is counted (in-memory counter, exposed in the audit-log screen
 * as "N writes failed"), never thrown. Rows are pruned by count only
 * (500), not by age.
 */
@Entity(tableName = "audit_log")
data class AuditLogEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    /** Epoch ms of the completed call. */
    val ts: Long,
    /** Paired device id, or `UNPAIRED` for refused pre-auth attempts. */
    val callerId: String,
    /** Tool name (`list_downloads`, `browser_open`, …) or `pairing`. */
    val tool: String,
    /** JSON of the call arguments with secrets redacted at write time. `{}` when there are no safe args. */
    val argsRedacted: String,
    /** `OK` / `REFUSED:<reason>` / `ERROR:<code>`. */
    val outcome: String,
)

/** `audit_log` access (Phase 7.8). */
@Dao
interface AuditLogDao {

    @Insert
    suspend fun insertRaw(entity: AuditLogEntity): Long

    /**
     * Inserts one entry and deletes rows beyond the newest [keep] (default
     * 500) in the same transaction — the ring-buffer bound, same pattern
     * as [HealLogDao.insertAndPrune].
     */
    @Transaction
    suspend fun insertAndPrune(entity: AuditLogEntity, keep: Int = 500) {
        insertRaw(entity)
        prune(keep)
    }

    @Query(
        "DELETE FROM audit_log WHERE id NOT IN " +
            "(SELECT id FROM audit_log ORDER BY id DESC LIMIT :keep)",
    )
    suspend fun prune(keep: Int)

    @Query("SELECT * FROM audit_log ORDER BY ts DESC LIMIT :limit")
    suspend fun recent(limit: Int = 100): List<AuditLogEntity>

    @Query("SELECT * FROM audit_log ORDER BY ts DESC LIMIT :limit")
    fun observeRecent(limit: Int = 100): Flow<List<AuditLogEntity>>

    @Query("SELECT COUNT(*) FROM audit_log")
    suspend fun count(): Int
}
