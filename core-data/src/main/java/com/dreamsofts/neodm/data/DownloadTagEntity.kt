package com.dreamsofts.neodm.data

import androidx.room.Entity
import androidx.room.ForeignKey

/**
 * One tag on a download (Phase 3.10, data-model.md §1.1, FR-3.10-03).
 * Lower-cased tag, composite primary key (`downloadId`, `tag`).
 *
 * The entity + table are created by `MIGRATION_3_4` (Phase 3 T007) so
 * the v4 schema validates; the DAO/repository arrive with 3.10 (T070).
 */
@Entity(
    tableName = "download_tags",
    primaryKeys = ["downloadId", "tag"],
    foreignKeys = [
        ForeignKey(
            entity = DownloadEntity::class,
            parentColumns = ["id"],
            childColumns = ["downloadId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class DownloadTagEntity(
    val downloadId: Long,
    /** Lower-cased tag. */
    val tag: String,
)
