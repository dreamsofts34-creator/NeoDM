package com.dreamsofts.neodm.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

/** Alternate-URL rows for one download (Phase 3.14, T100, FR-3.14-07). */
@Dao
interface DownloadMirrorDao {

    /** Mirrors for [downloadId], try order (lowest priority first). */
    @Query("SELECT * FROM download_mirrors WHERE downloadId = :downloadId ORDER BY priority ASC")
    suspend fun forDownload(downloadId: Long): List<DownloadMirrorEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(mirror: DownloadMirrorEntity): Long

    @Query("DELETE FROM download_mirrors WHERE downloadId = :downloadId")
    suspend fun deleteForDownload(downloadId: Long)
}
