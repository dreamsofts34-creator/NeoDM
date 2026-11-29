package com.dreamsofts.neodm.network

import com.dreamsofts.neodm.runtime.PartialHashFetcher
import java.security.MessageDigest
import okhttp3.Call
import okhttp3.Request

/**
 * Phase 6.3 (T030, contract §4.2/§4.4): the ranged partial-hash
 * fetcher — SHA-256(first 64 KiB ‖ last 64 KiB) of a candidate URL,
 * via two ranged GETs on the probe client (the same client the probe
 * uses, so proxy/redirect rules match the download path).
 *
 * Rules: each request must answer 206 with a `Content-Range` — a 200
 * means the server does not support ranges, so the fetch returns null
 * WITHOUT reading the body as hash input (a 200 body is never hashed).
 * When the file fits in one chunk (≤ 64 KiB) the first fetch IS the
 * whole file, so the last chunk reuses its bytes and no second
 * request is made. A 0-byte file has no partial hash. Failures
 * (network, non-206, short body) all return null — the caller treats
 * null as "no partial signal" and falls back to the cheap warning.
 */
class OkHttpPartialHashFetcher(
    /** [Call.Factory] (an [okhttp3.OkHttpClient] in production) — a fake factory drives unit tests. */
    private val client: Call.Factory,
) : PartialHashFetcher {

    override suspend fun fetchPartialHash(url: String, totalBytes: Long): ByteArray? {
        if (totalBytes <= 0L) return null
        val first = fetchRange(url, 0L, minOf(CHUNK_BYTES - 1, totalBytes - 1)) ?: return null
        val last = if (totalBytes <= CHUNK_BYTES) {
            first
        } else {
            fetchRange(url, totalBytes - CHUNK_BYTES, totalBytes - 1) ?: return null
        }
        return MessageDigest.getInstance("SHA-256").apply {
            update(first)
            update(last)
        }.digest()
    }

    /**
     * One ranged GET. Returns the bytes only on 206; anything else
     * (200, 416, network error) is null. The body is read capped at
     * [CHUNK_BYTES] so a server that over-serves cannot grow the read.
     */
    private fun fetchRange(url: String, start: Long, endInclusive: Long): ByteArray? {
        val request = Request.Builder()
            .url(url)
            .header("Range", "bytes=$start-$endInclusive")
            .get()
            .build()
        return try {
            client.newCall(request).execute().use { response ->
                if (response.code != 206) return null
                val body = response.body ?: return null
                val bytes = body.source().readByteArray(CHUNK_BYTES)
                if (bytes.size.toLong() != endInclusive - start + 1) return null
                bytes
            }
        } catch (_: Exception) {
            null
        }
    }

    private companion object {
        const val CHUNK_BYTES: Long = 64 * 1024
    }
}
