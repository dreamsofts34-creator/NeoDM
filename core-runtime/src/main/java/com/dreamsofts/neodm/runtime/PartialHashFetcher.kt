package com.dreamsofts.neodm.runtime

/**
 * Phase 6.3 (T030): fetches the partial hash of a remote file — the
 * SHA-256 of its first 64 KiB concatenated with its last 64 KiB —
 * without downloading the whole file.
 *
 * Lives in `:core-runtime` (not `:core-engine`) because both sides
 * of the seam need it and the module direction forbids it anywhere
 * else: `:core-engine` calls it through [com.dreamsofts.neodm.engine.DuplicateCheck],
 * `:core-network` implements it ([com.dreamsofts.neodm.network.OkHttpPartialHashFetcher]),
 * and `:core-network` cannot depend on `:core-engine`.
 *
 * Contract: two ranged GETs at most; a server that answers 200 to a
 * ranged request (no range support) returns null and the body is
 * never read as hash input; a file of 64 KiB or less is fetched once
 * and the same bytes serve both halves.
 */
interface PartialHashFetcher {

    /**
     * Returns the raw SHA-256 digest bytes of the first 64 KiB
     * concatenated with the last 64 KiB, or null when the file cannot
     * be partially hashed (no range support, unreachable, too small to
     * distinguish — the caller treats null as "no evidence", never
     * as a match). A 0-byte file has no partial hash.
     */
    suspend fun fetchPartialHash(url: String, totalBytes: Long): ByteArray?
}
