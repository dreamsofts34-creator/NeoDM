package com.dreamsofts.neodm.engine

import com.dreamsofts.neodm.data.DownloadDao
import com.dreamsofts.neodm.data.DownloadEntity

/**
 * Phase 6.3 (T030): the production [DownloadLookup] — a thin adapter
 * over the Room [DownloadDao]. The use case depends on the narrow
 * seam so its unit tests can substitute a hand fake; the DAO stays
 * the single query owner (no duplicate SQL in the engine).
 */
class RoomDownloadLookup(private val dao: DownloadDao) : DownloadLookup {
    override suspend fun byId(id: Long): DownloadEntity? = dao.get(id)
    override suspend fun byUrl(url: String): List<DownloadEntity> = dao.getByUrl(url)
    override suspend fun byNameAndSize(fileName: String, totalBytes: Long): List<DownloadEntity> =
        dao.getByNameAndSize(fileName, totalBytes)
}
