package com.dreamsofts.neodm.data

import androidx.room.Entity
import androidx.room.Fts4

/**
 * Full-text index over `downloads` (Phase 3.10, data-model.md §1.1,
 * FR-3.10-02). Room FTS4, external content (`content=downloads`).
 *
 * Columns are exactly the `downloads` columns the index covers:
 * `fileName` and `url`. The data-model's `host` is NOT a separate
 * column — it is not a `downloads` column, and Room's external-content
 * FTS only indexes columns of the content entity; a host search matches
 * through the URL, which always contains the host. (Gate decision
 * 2026-11-27, recorded in `specs/009-phase-3-ui/logs/lane-a-chunk1.md`:
 * adding a `host` column to `downloads` just for the index was rejected
 * — the URL substring match covers the search.)
 *
 * The index is never a second source of truth: every search result is
 * joined back to the `downloads` row before display (contracts §10.1),
 * and it is rebuilt from the truth on demand. The DAO arrives with 3.10
 * (T070); the entity + virtual table are created here so the v4 schema
 * validates.
 */
@Fts4(contentEntity = DownloadEntity::class)
@Entity(tableName = "downloads_fts")
data class DownloadsFtsEntity(
    val fileName: String,
    val url: String,
)
