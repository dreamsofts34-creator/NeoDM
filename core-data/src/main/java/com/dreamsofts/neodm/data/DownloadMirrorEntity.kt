package com.dreamsofts.neodm.data

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * One alternate URL for a download (Phase 3.14, data-model.md §1.1,
 * FR-3.14-08). Tried only after the primary fails, accepted only when
 * validators match (the 2.12 [com.dreamsofts.neodm.engine.MirrorProvider]
 * hook); a mismatch is skipped with a HealLog entry.
 *
 * The entity + table are created by `MIGRATION_3_4` (Phase 3 T007) so
 * the v4 schema validates; the DAO/repository arrive with 3.14 (T100).
 */
@Entity(
    tableName = "download_mirrors",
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
data class DownloadMirrorEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val downloadId: Long,
    /** Alternate URL for the same file. */
    val url: String,
    /** Try order, lowest first. */
    val priority: Int,
)
