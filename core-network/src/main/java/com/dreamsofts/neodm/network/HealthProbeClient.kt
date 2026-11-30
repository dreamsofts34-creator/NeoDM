package com.dreamsofts.neodm.network

import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import okhttp3.Response

/**
 * Phase 6.4 (spec 011, FR-642; contracts §5.2): the dead-link health
 * probe client. One rule governs it: the probe is `GET Range:
 * bytes=0-0` — HEAD is NEVER used (G-24). The body is never read
 * beyond the headers — the response is closed immediately — and the
 * probe never follows into a download: it returns a verdict input
 * (status + validators), never bytes.
 *
 * Redirects are followed manually (max 5 hops, same-host or not —
 * no credentials are ever sent, so there is nothing to strip). A
 * redirect loop or a 6th hop is an UNKNOWN, never a failure of the
 * caller: this client never throws. A malformed URL, a timeout, or
 * any I/O error is `status = null` (the service maps that to
 * UNKNOWN, never a false DEAD — FR-646).
 *
 * The [Call.Factory] must be built with `followRedirects(false)`
 * (the `@ProbeOkHttp` binding is) — the manual loop is what enforces
 * the hop cap. Runs on [Dispatchers.IO]: the blocking `execute()`
 * never sits on the caller's dispatcher.
 */
class HealthProbeClient(
    private val client: Call.Factory,
    private val maxRedirects: Int = 5,
) {
    companion object {
        /** The ranged probe: one byte, never a full body. */
        const val PROBE_RANGE = "bytes=0-0"

        /** User-Agent for health probes (the budget doc counts it in the ~250–400 byte request). */
        const val USER_AGENT = "NeoDM/1.0 (health-check)"
    }

    data class HealthProbeResult(
        /** Final HTTP status, or null when no response arrived. */
        val status: Int?,
        /** Strong/weak ETag when the server sent one. */
        val etag: String?,
        /** Last-Modified when the server sent one. */
        val lastModified: String?,
        /** Why no response arrived (null when a response was received). */
        val error: String?,
    )

    suspend fun probe(url: String): HealthProbeResult = withContext(Dispatchers.IO) {
        var currentUrl = url
        repeat(maxRedirects + 1) { hop ->
            val request = Request.Builder()
                .url(currentUrl)
                .get()
                .header("Range", PROBE_RANGE)
                .header("Accept-Encoding", "identity")
                .header("User-Agent", USER_AGENT)
                .build()
            val response: Response = try {
                client.newCall(request).execute()
            } catch (e: IOException) {
                return@withContext HealthProbeResult(
                    status = null,
                    etag = null,
                    lastModified = null,
                    error = e.message ?: e.javaClass.simpleName,
                )
            } catch (e: IllegalArgumentException) {
                return@withContext HealthProbeResult(
                    status = null,
                    etag = null,
                    lastModified = null,
                    error = e.message ?: "malformed URL",
                )
            }
            response.use {
                val status = it.code
                val location = it.header("Location")
                if (status in 301..308 && location != null && hop < maxRedirects) {
                    val next = currentUrl.toHttpUrlOrNull()?.resolve(location)?.toString()
                    if (next != null) {
                        currentUrl = next
                        return@repeat
                    }
                }
                return@withContext HealthProbeResult(
                    status = status,
                    etag = it.header("ETag"),
                    lastModified = it.header("Last-Modified"),
                    error = if (status in 301..308 && location != null) "too many redirects" else null,
                )
            }
        }
        HealthProbeResult(
            status = null,
            etag = null,
            lastModified = null,
            error = "too many redirects",
        )
    }
}
