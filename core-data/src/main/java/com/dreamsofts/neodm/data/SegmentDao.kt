package com.dreamsofts.neodm.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

/** Segments table access (data-model.md). Flow + suspend queries. */
@Dao
interface SegmentDao {

    @Insert
    suspend fun insert(entity: SegmentEntity): Long

    @Update
    suspend fun update(entity: SegmentEntity)

    @Query("SELECT * FROM segments WHERE downloadId = :downloadId ORDER BY segmentIndex ASC")
    fun observeForDownload(downloadId: Long): Flow<List<SegmentEntity>>

    /**
     * B24: every range part in one flow for the Downloads cards.
     * Parts are bounded by downloads x connections and checkpoint
     * writes already refresh the list, so one grouped flow avoids
     * opening a query per visible row.
     */
    @Query("SELECT * FROM segments ORDER BY downloadId ASC, segmentIndex ASC")
    fun observeAll(): Flow<List<SegmentEntity>>

    @Query("SELECT * FROM segments WHERE downloadId = :downloadId ORDER BY segmentIndex ASC")
    suspend fun getForDownload(downloadId: Long): List<SegmentEntity>

    @Query("UPDATE segments SET downloadedBytes = :downloadedBytes WHERE id = :id")
    suspend fun updateDownloadedBytes(id: Long, downloadedBytes: Long)

    @Query("UPDATE segments SET state = :state WHERE id = :id")
    suspend fun updateState(id: Long, state: SegmentState)

    /** Phase 2.4 (T028): delete a download's whole segment table (re-plan after a refreshed link). */
    @Query("DELETE FROM segments WHERE downloadId = :downloadId")
    suspend fun deleteForDownload(downloadId: Long)
}
