package com.dreamsofts.neodm.extractor

import okhttp3.OkHttpClient
import okhttp3.Request

/** The typed result of a manifest fetch. */
sealed interface FetchResult {
    /** The manifest text, fetched within the size bound. */
    data class Ok(val text: String) : FetchResult

    /** The fetch failed, or the body exceeded the bound. */
    data class Err(val reason: String) : FetchResult
}

/**
 * Fetches manifest / page text for extraction (Phase 5.3, FR-502,
 * G-7). This is extraction input, not downloading: the fetcher
 * returns text only, never writes a file or a row, and never starts a
 * download. The 1 MiB cap is enforced while reading — a larger body
 * is refused, never truncated silently (a truncated manifest would
 * parse into a wrong segment list). Callers must call from a
 * background dispatcher: the fetch is blocking I/O.
 *
 * Cookie resolution via the context's `credentialRef` is a follow-up
 * (recorded in `logs/compile-5-3.md`): this chunk sends only the
 * User-Agent + Referer the caller supplies. A site extractor that
 * needs cookies resolves its reference through the credential store
 * at extract time.
 */
interface ManifestFetcher {
    suspend fun fetchText(url: String, context: ExtractContext): FetchResult
}

/** The production fetcher: the probe OkHttp client, page UA/Referer only. */
class OkHttpManifestFetcher(private val client: OkHttpClient) : ManifestFetcher {

    override suspend fun fetchText(url: String, context: ExtractContext): FetchResult {
        val request = Request.Builder()
            .url(url)
            .apply {
                context.userAgent?.let { header("User-Agent", it) }
                context.referrer?.let { header("Referer", it) }
            }
            .build()
        return try {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    return FetchResult.Err("HTTP ${response.code}")
                }
                val body = response.body
                val text = body.charStream().use { reader ->
                    val buffer = CharArray(8192)
                    val out = StringBuilder()
                    while (true) {
                        val read = reader.read(buffer)
                        if (read == -1) break
                        out.append(buffer, 0, read)
                        if (out.length > HlsParser.MAX_MANIFEST_CHARS) {
                            return FetchResult.Err("Manifest too large (max 1 MiB)")
                        }
                    }
                    out.toString()
                }
                FetchResult.Ok(text)
            }
        } catch (e: Exception) {
            FetchResult.Err(e.message ?: "fetch failed")
        }
    }
}
