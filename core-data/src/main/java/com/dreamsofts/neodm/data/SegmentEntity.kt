package com.dreamsofts.neodm.data

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * One byte range of a download (data-model.md `segments`). Exactly **one**
 * row per download in Phase 1 (segmentIndex 0, startByte 0); the row exists
 * from day one so Phase 2's planner adds rows instead of migrating the table.
 * `downloadedBytes` is committed in the same Room transaction as
 * `downloads.downloadedBytes` (one batched write per checkpoint, FR-036).
 */
@Entity(
    tableName = "segments",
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
data class SegmentEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val downloadId: Long,
    val segmentIndex: Int = 0,
    val startByte: Long = 0,
    /** `totalBytes - 1` when known, null for unknown length. */
    val endByte: Long? = null,
    /** Committed only after fsync (FR-035); the segment's durable offset. */
    val downloadedBytes: Long = 0,
    val state: SegmentState = SegmentState.PENDING,
)
