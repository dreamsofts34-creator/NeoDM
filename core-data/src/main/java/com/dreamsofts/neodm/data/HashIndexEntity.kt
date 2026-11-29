package com.dreamsofts.neodm.data

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query

/**
 * Whole-file hash index (Phase 6.3, spec 011 data-model.md §1.1, contract §4).
 * One row per completed download, keyed by its whole-file SHA-256.
 *
 * Written at completion in the same single pass as the 2.7 verify (the
 * SHA-256 is already computed; the partial hash comes from the first/last
 * chunk bytes read during that pass — no extra read). Read at add time:
 * cheap checks first (URL, name+size), then the partial-hash lookup after
 * the user confirms add. Scope rule (G-23): the index covers only this
 * app's downloads — never a device-wide scan, never a MediaStore read.
 * A deleted download's row is pruned by [HashIndexDao.prune], not by
 * cascade (the row survives the download-row deletion until pruned).
 */
@Entity(tableName = "hash_index")
data class HashIndexEntity(
    /** Whole-file SHA-256 hex (lowercase, 64 chars) of a completed download. */
    @PrimaryKey
    val sha256: String,
    /** The download the hash belongs to. */
    val downloadId: Long,
    /** Total bytes of the completed file. */
    val sizeBytes: Long,
    /** Hex of SHA-256(first 64 KiB ‖ last 64 KiB) — the pre-add duplicate signal. */
    val partialHash: String,
)

/** `hash_index` access (Phase 6.3). */
@Dao
interface HashIndexDao {

    @Query("SELECT * FROM hash_index WHERE sha256 = :sha256")
    suspend fun getBySha(sha256: String): HashIndexEntity?

    @Query("SELECT * FROM hash_index WHERE partialHash = :partialHash AND sizeBytes = :sizeBytes")
    suspend fun getByPartial(partialHash: String, sizeBytes: Long): HashIndexEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: HashIndexEntity)

    /**
     * Deletes the rows for the given download ids — called when those
     * download rows are deleted (T031). Not a keep-list: the argument is
     * the set of ids to drop.
     */
    @Query("DELETE FROM hash_index WHERE downloadId IN (:downloadIds)")
    suspend fun prune(downloadIds: List<Long>)

    @Query("DELETE FROM hash_index WHERE sha256 = :sha256")
    suspend fun deleteBySha(sha256: String)
}
