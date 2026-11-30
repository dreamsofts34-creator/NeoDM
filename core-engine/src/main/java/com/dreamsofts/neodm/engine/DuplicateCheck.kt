package com.dreamsofts.neodm.engine

import com.dreamsofts.neodm.data.DownloadEntity
import com.dreamsofts.neodm.data.HashIndexDao
import com.dreamsofts.neodm.runtime.PartialHashFetcher

/**
 * Phase 6.3 (T030, FR-632–FR-636, contract §4): the duplicate
 * warning — cheap checks first, partial hash only after the user
 * confirms add, a warning never blocks.
 *
 * Flow: [checkCheap] runs at Start (same URL, then same name+size —
 * both against the app's own rows only). When it warns, the add waits
 * for the user; confirming runs [checkPartialHash], which fetches the
 * first + last 64 KiB of the candidate URL (two ranged requests) and
 * looks the partial hash up in `hash_index` keyed on
 * (partialHash, sizeBytes). A match warns with the original
 * download's date; a mismatch clears the cheap warning and the add
 * proceeds. Without range support the partial stage never runs and
 * never attempts a ranged request (contract §4.4) — the probe already
 * proved it, so the fetcher is not even called.
 *
 * [checkExact] is the completion-time leg (FR-636, matrix case 11):
 * after a download completes, its whole-file SHA-256 is looked up in
 * `hash_index` — a row owned by a different download means this file
 * was already downloaded. The engine calls it in `publishStep`
 * before upserting the new row; the verdict is emitted as
 * [DownloadEvent.DuplicateDetected].
 *
 * Scope (G-23, FR-637/FR-638): the index covers only this app's
 * downloads — no device-wide index, no MediaStore scan, no blocking
 * check. A 0-byte file has no partial hash (no bytes to range) and
 * no name+size match (every empty file is 0 bytes — the size is not
 * a signal); an unknown size has neither either.
 */
enum class DuplicateVerdict {
    NO_MATCH,
    SAME_URL,
    SAME_NAME_SIZE,
    PARTIAL_HASH_MATCH,
    EXACT_MATCH,
}

/** The narrow row lookup the check needs (a seam over `DownloadDao`). */
interface DownloadLookup {
    suspend fun byId(id: Long): DownloadEntity?
    suspend fun byUrl(url: String): List<DownloadEntity>
    suspend fun byNameAndSize(fileName: String, totalBytes: Long): List<DownloadEntity>
}

class DuplicateCheck(
    private val downloads: DownloadLookup,
    private val hashIndex: HashIndexDao,
    private val fetcher: PartialHashFetcher?,
) {

    /** The first 64 KiB and the last 64 KiB sampled by the partial hash. */
    companion object {
        const val PARTIAL_HASH_CHUNK_BYTES: Long = 64 * 1024
    }

    data class CheapResult(val verdict: DuplicateVerdict, val original: DownloadEntity?)

    sealed interface PartialResult {
        /** No partial signal: no ranges, no fetcher, unknown/zero size, or a failed fetch. */
        data object NotSupported : PartialResult
        data class Match(val original: DownloadEntity) : PartialResult
        data object NoMatch : PartialResult
    }

    /**
     * Cheap checks, in order: same URL (the `url` or the refreshed
     * `finalUrl` of any row, any status — RUNNING and QUEUED included),
     * then same name+size. The original is the earliest row, so the
     * warning shows the FIRST download's date.
     */
    suspend fun checkCheap(url: String, fileName: String, totalBytes: Long?): CheapResult {
        val byUrl = downloads.byUrl(url)
        if (byUrl.isNotEmpty()) {
            return CheapResult(DuplicateVerdict.SAME_URL, byUrl.minBy { it.createdAt })
        }
        if (totalBytes != null && totalBytes > 0L) {
            // A 0-byte size is not a signal — every empty file is 0
            // bytes, so name+size(0) would warn for any same-named
            // empty file from anywhere. Only the URL leg applies to
            // empty files (portal diagnostic 2b: `emptyFileUsesCheapChecksOnly`).
            val byNameAndSize = downloads.byNameAndSize(fileName, totalBytes)
            if (byNameAndSize.isNotEmpty()) {
                return CheapResult(DuplicateVerdict.SAME_NAME_SIZE, byNameAndSize.minBy { it.createdAt })
            }
        }
        return CheapResult(DuplicateVerdict.NO_MATCH, null)
    }

    /**
     * The post-confirm partial-hash stage. Returns [PartialResult.NotSupported]
     * without touching the network when ranges are unsupported, there is
     * no fetcher, or the size is unknown/zero.
     */
    suspend fun checkPartialHash(
        url: String,
        totalBytes: Long?,
        rangesSupported: Boolean,
    ): PartialResult {
        if (totalBytes == null || totalBytes <= 0L) return PartialResult.NotSupported
        if (!rangesSupported || fetcher == null) return PartialResult.NotSupported
        val partial = fetcher.fetchPartialHash(url, totalBytes) ?: return PartialResult.NotSupported
        val row = hashIndex.getByPartial(partial.toHex(), totalBytes) ?: return PartialResult.NoMatch
        val original = downloads.byId(row.downloadId) ?: return PartialResult.NoMatch
        return PartialResult.Match(original)
    }

    /** True when another download already completed these exact bytes. */
    suspend fun checkExact(sha256: String, excludeDownloadId: Long): Boolean {
        val row = hashIndex.getBySha(sha256) ?: return false
        return row.downloadId != excludeDownloadId
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
}
