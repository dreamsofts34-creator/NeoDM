package com.dreamsofts.neodm.execution

import com.dreamsofts.neodm.data.EngineSettings
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * Phase 2.8 (T079, US-8.4, FR-806): the ids of the last scheduled
 * WorkManager chunk, persisted so the boot receiver can re-schedule
 * exactly that chunk — work the user previously scheduled — and
 * nothing else. A narrow interface over [EngineSettings] so the chunk
 * host stays decoupled from the whole settings surface and unit tests
 * can fake one flow instead of the full settings interface.
 */
interface ChunkIdStore {
    /** Ids of the last scheduled chunk; empty when none was ever scheduled (or the last one finished). */
    val lastChunkIds: Flow<List<Long>>

    suspend fun setLastChunkIds(ids: List<Long>)
}

/** Production [ChunkIdStore] over the `last_chunk_download_ids` settings key. */
@Singleton
class EngineSettingsChunkIdStore @Inject constructor(
    private val settings: EngineSettings,
) : ChunkIdStore {
    override val lastChunkIds: Flow<List<Long>> =
        settings.lastChunkDownloadIds.map { raw ->
            raw?.split(",")?.mapNotNull { it.toLongOrNull() } ?: emptyList()
        }

    override suspend fun setLastChunkIds(ids: List<Long>) {
        settings.setLastChunkDownloadIds(ids.joinToString(",").ifEmpty { null })
    }
}
