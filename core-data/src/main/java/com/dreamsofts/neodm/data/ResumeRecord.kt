package com.dreamsofts.neodm.data

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query

/**
 * The persisted `Resume` record (spec 025 G2, §26 — 1DM's
 * `com.aspsine.multithreaddownload.util.Resume`).
 *
 * One row per download. The engine resumes from this record
 * (`useDBResume`) instead of re-probing only: the URL, the per-part
 * byte ranges, the validators (ETag / Last-Modified) and the temp
 * paths are all here, so a resume after a kill does not need a fresh
 * probe to know where it left off.
 *
 * `rangesJson` is a JSON array of per-part ranges, one object per
 * part: `{"start":0,"end":1048575,"downloaded":524288}`. `end` is
 * null for the open-ended last part. `tempPathsJson` is a JSON array
 * of the temp file paths (the `.part` file first, then any A/V leg
 * files). Both are plain JSON strings — Room has no map converter
 * for these, and the record is read/written whole.
 */
@Entity(tableName = "resume_records")
data class ResumeRecord(
    /** The download this record belongs to (FK by convention — the row is deleted with the download). */
    @PrimaryKey
    val downloadId: Long,
    /** The URL to resume from (usually the final/probed URL). */
    val url: String,
    /** Per-part byte ranges as JSON (see the class KDoc). */
    val rangesJson: String,
    /** Strong ETag validator, when the probe saw one. */
    val etag: String?,
    /** Raw `Last-Modified` header value, when the probe saw one. */
    val lastModified: String?,
    /** Temp file paths as JSON (see the class KDoc). */
    val tempPathsJson: String,
    /** Epoch ms of the last write. */
    val updatedAt: Long,
)

/** `resume_records` access (spec 025 G2). */
@Dao
interface ResumeDao {

    @Query("SELECT * FROM resume_records WHERE downloadId = :downloadId")
    suspend fun get(downloadId: Long): ResumeRecord?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(record: ResumeRecord)

    @Query("DELETE FROM resume_records WHERE downloadId = :downloadId")
    suspend fun delete(downloadId: Long)

    @Query("DELETE FROM resume_records")
    suspend fun deleteAll()
}
