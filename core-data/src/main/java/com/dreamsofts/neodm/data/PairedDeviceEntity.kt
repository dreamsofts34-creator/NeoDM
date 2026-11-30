package com.dreamsofts.neodm.data

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/**
 * One row per paired device (Phase 7.5, spec 011 data-model.md §1.2,
 * contract §10). The one pairing store for both transports (Decision 7-1).
 *
 * `tokenRef` is a [com.dreamsofts.neodm.runtime.CredentialRef] alias
 * ONLY — the per-device token itself lives encrypted in the Phase 3.6
 * Keystore+Tink store and NEVER appears in this column, any log, or any
 * error string. Revocation = delete the row + delete the `CredentialRef`
 * entry; a deleted row means the token is refused at once (the permission
 * check reads this table on every call — no caching of revocation).
 */
@Entity(tableName = "paired_devices")
data class PairedDeviceEntity(
    /** Device id, format `dev_<32 hex chars>`, generated at pairing. */
    @PrimaryKey
    val id: String,
    /** Human name shown in the connected-state UI (client-supplied, sanitized, max 64 chars). */
    val displayName: String,
    /** CredentialRef alias only — never the token value. */
    val tokenRef: String,
    /** `LAN` or `RELAY` — which transport the device paired over (informational). */
    val transport: String,
    /** Epoch ms of pairing. */
    val createdAt: Long,
    /** Epoch ms of the last successful authenticated call. Updated on use, not on every poll. */
    val lastSeenAt: Long,
)

/** `paired_devices` access (Phase 7.5). */
@Dao
interface PairedDeviceDao {

    @Query("SELECT * FROM paired_devices WHERE id = :id")
    suspend fun get(id: String): PairedDeviceEntity?

    @Query("SELECT * FROM paired_devices ORDER BY createdAt ASC")
    suspend fun getAll(): List<PairedDeviceEntity>

    @Query("SELECT * FROM paired_devices ORDER BY createdAt ASC")
    fun observeAll(): Flow<List<PairedDeviceEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: PairedDeviceEntity)

    @Query("DELETE FROM paired_devices WHERE id = :id")
    suspend fun delete(id: String)

    @Query("DELETE FROM paired_devices")
    suspend fun revokeAll()
}
