package com.dreamsofts.neodm.data

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

/**
 * One segment of a playlist download (Phase 5.3, FR-518, data-model
 * §1.2). Composite PK `downloadId + segmentIndex`; FK cascade delete
 * (cancelling a playlist download deletes its segments). The table is
 * the single source of truth for playlist progress — resume is
 * segment-level and a finished segment is never re-fetched (FR-520).
 * Created by `MIGRATION_3_4`; schema v4.
 */
@Entity(
    tableName = "playlist_segments",
    primaryKeys = ["downloadId", "segmentIndex"],
    foreignKeys = [
        ForeignKey(
            entity = DownloadEntity::class,
            parentColumns = ["id"],
            childColumns = ["downloadId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("downloadId")],
)
data class PlaylistSegmentEntity(
    val downloadId: Long,
    val segmentIndex: Int,
    /** Resolved absolute segment URL (relative URLs resolved at parse time, FR-510). */
    val url: String,
    /** `start-end` for EXT-X-BYTERANGE / DASH byte-range segments; null = whole resource. */
    val byteRange: String? = null,
    /** Opaque reference to the segment's AES-128 key material — never the key value. Null = unencrypted. */
    val keyRef: String? = null,
    /** Reference to the init segment (EXT-X-MAP / DASH init) this segment needs; null = none. */
    val initSegmentRef: String? = null,
    /** Temp file path for this segment (beside the `.part`, named by index). Deleted on cancel/complete. */
    val tempFile: String,
    val state: SegmentState = SegmentState.PENDING,
    /** Segment duration from the manifest; null when the manifest gives none. Drives progress/ETA. */
    val durationMs: Long? = null,
)

/**
 * B24: one playlist row's segment tally for the Downloads card.
 * Room fills this projection from [PlaylistSegmentDao.observeCounts];
 * the list never loads hundreds of segment rows just to count them.
 */
data class PlaylistSegmentCounts(
    val downloadId: Long,
    val doneCount: Int,
    val totalCount: Int,
)

/** `playlist_segments` access (Phase 5.3). */
@Dao
interface PlaylistSegmentDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(segments: List<PlaylistSegmentEntity>)

    @Query("SELECT * FROM playlist_segments WHERE downloadId = :downloadId ORDER BY segmentIndex ASC")
    suspend fun getSegments(downloadId: Long): List<PlaylistSegmentEntity>

    @Query("SELECT COUNT(*) FROM playlist_segments WHERE downloadId = :downloadId AND state = 'DONE'")
    suspend fun countDone(downloadId: Long): Int

    /** B24: done/total tallies for every playlist row, aggregated in SQL. */
    @Query(
        "SELECT downloadId, " +
            "SUM(CASE WHEN state = 'DONE' THEN 1 ELSE 0 END) AS doneCount, " +
            "COUNT(*) AS totalCount " +
            "FROM playlist_segments GROUP BY downloadId",
    )
    fun observeCounts(): Flow<List<PlaylistSegmentCounts>>

    @Update
    suspend fun update(segment: PlaylistSegmentEntity)

    @Query("DELETE FROM playlist_segments WHERE downloadId = :downloadId")
    suspend fun deleteForDownload(downloadId: Long)
}
