package com.dreamsofts.neodm.browser

import com.dreamsofts.neodm.fulguris.documentstart.MediaUrlClassifier
import com.dreamsofts.neodm.network.ProbeClient
import com.dreamsofts.neodm.runtime.readCappedBytes
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL

/**
 * The result of probing one captured URL (the `Connect` task's
 * answer): the URL after redirects, the response's real MIME and
 * size, and the filename the response suggests.
 */
data class ProbedLink(
    val finalUrl: String,
    val mimeType: String?,
    val sizeBytes: Long?,
    val filename: String,
)

/**
 * The sniffer's network tasks (spec 025 Batch F, §5/§6 — 1DM's
 * `Connect` and `Extract` tasks, run on the service executor).
 *
 * - `Connect`: probes a URL (HEAD/GET with the captured headers)
 *   and returns what the response actually is — the MIME and size
 *   the intercept record could never see. A trap (an HTML body
 *   where a file was expected), a failure, or a fragment is not a
 *   link: it returns null.
 * - `Extract`: parses a non-playlist body for links (the
 *   `handleM3u8Url` step-6 body, or a fetched page for the
 *   recursion in UX-29).
 *
 * Pure except for the probe/fetch calls, which are injected
 * ([probeClient], [pageFetcher]) so tests never touch the network.
 * The fetcher is same-domain only by construction: [fetchPageLinks]
 * refuses a URL whose host differs from the base page's host.
 */
class MediaProber(
    private val probeClient: ProbeClient,
    private val pageFetcher: suspend (String) -> String? = ::defaultPageFetcher,
    private val byteFetcher: suspend (String, Int) -> ByteArray? = ::defaultByteFetcher,
) {

    /**
     * Probes one URL and returns the resolved link, or null when the
     * URL is not a downloadable link (probe failure, a trap, a
     * fragment, or a non-media MIME with no downloadable extension).
     * The probe's filename wins over the URL's last segment when the
     * response names the file.
     */
    suspend fun probe(url: String, headers: Map<String, String> = emptyMap()): ProbedLink? {
        val result = try {
            probeClient.probe(url, headers)
        } catch (_: Exception) {
            return null
        }
        if (result.failureReason != null || result.isTrap) return null
        val finalUrl = result.finalUrl
        if (MediaUrlClassifier.isFragment(result.fileName)) return null
        val mime = result.mimeType
        val kind = MediaUrlClassifier.isDownloadableFile(result.fileName, mime.orEmpty())
        if (!kind) return null
        return ProbedLink(
            finalUrl = finalUrl,
            mimeType = mime,
            sizeBytes = result.totalBytes,
            filename = result.fileName,
        )
    }

    /**
     * Extracts the links from a body (the `Extract` task): `href` /
     * `src` attributes and bare http(s) URLs, resolved against
     * [baseUrl], deduped, in first-seen order. Fragments (`.ts` /
     * `.m4s`) are dropped — they are muxed later from the playlist,
     * never listed. Pure — the sniffer uses the companion form when
     * it has no prober.
     */
    fun extractLinks(body: String, baseUrl: String): List<String> =
        extractLinksFromBody(body, baseUrl)

    /**
     * Recursion (UX-29): fetches the page at [url] and extracts its
     * links, then recurses into the same-domain links it found, to
     * [level] (0 = this page only, 1 = its same-domain links, …).
     * A level above [MAX_RECURSION_LEVEL] is clamped — a runaway
     * crawl must not hang the Grabber. Returns the links in
     * first-seen order, deduped.
     */
    suspend fun fetchPageLinks(url: String, level: Int): List<String> {
        val clamped = level.coerceIn(0, MAX_RECURSION_LEVEL)
        val baseHost = hostOf(url) ?: return emptyList()
        val result = LinkedHashSet<String>()
        val fetched = HashSet<String>()
        val queue = ArrayDeque<Pair<String, Int>>()
        queue += url to 0
        while (queue.isNotEmpty()) {
            val (page, depth) = queue.removeFirst()
            if (page in fetched) continue
            fetched += page
            if (depth > clamped) continue
            val body = try {
                pageFetcher(page)
            } catch (_: Exception) {
                null
            } ?: continue
            for (link in extractLinks(body, page)) {
                result += link
                if (depth < clamped && hostOf(link) == baseHost && link !in fetched) {
                    queue += link to (depth + 1)
                }
            }
        }
        result.remove(url)
        return result.toList()
    }

    /**
     * Fetches at most [maxBytes] raw bytes of [url] (UX-31's byte
     * preview). Null when the fetch fails. The byte fetcher is
     * injectable so tests never touch the network.
     */
    suspend fun fetchBytes(url: String, maxBytes: Int): ByteArray? = try {
        byteFetcher(url, maxBytes)
    } catch (_: Exception) {
        null
    }

    private fun isHttpUrl(url: String): Boolean {
        val lower = url.lowercase()
        return lower.startsWith("http://") || lower.startsWith("https://")
    }

    private fun hostOf(url: String): String? = try {
        URI(url).host?.lowercase()
    } catch (_: Exception) {
        null
    }

    companion object {
        /** The deepest recursion the Grabber allows (UX-29). */
        const val MAX_RECURSION_LEVEL: Int = 3

        /**
         * The pure body → links extraction (the `Extract` task's
         * core). The sniffer calls this form directly when it has
         * no prober; [extractLinks] delegates here.
         */
        fun extractLinksFromBody(body: String, baseUrl: String): List<String> {
            val found = LinkedHashSet<String>()
            // href="..." / src='...' attributes.
            val attrRegex = Regex("""(?:href|src)\s*=\s*["']([^"']+)["']""")
            for (match in attrRegex.findAll(body)) {
                val resolved = MediaUrlClassifier.resolveUrl(match.groupValues[1], baseUrl)
                if (isHttpUrlStatic(resolved)) found += resolved
            }
            // Bare URLs in text / JSON.
            for (match in MediaUrlClassifier.scanJsonForUrls(body)) {
                if (isHttpUrlStatic(match)) found += match
            }
            return found
                .filter { !MediaUrlClassifier.isFragment(it) }
                .distinct()
        }

        private fun isHttpUrlStatic(url: String): Boolean {
            val lower = url.lowercase()
            return lower.startsWith("http://") || lower.startsWith("https://")
        }

        /** The default page fetcher: a plain GET, capped at 512 KiB, 10 s timeouts. */
        suspend fun defaultPageFetcher(url: String): String? {
            return try {
                val connection = URL(url).openConnection() as HttpURLConnection
                connection.connectTimeout = 10_000
                connection.readTimeout = 10_000
                connection.setRequestProperty(
                    "User-Agent",
                    "Mozilla/5.0 (Linux; Android 10) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36",
                )
                connection.instanceFollowRedirects = true
                if (connection.responseCode !in 200..299) return null
                // CI-fix-33: readCappedBytes, not readNBytes — the
                // latter is API 33+ and threw NoSuchMethodError on
                // API 29 (run-7 crash class); see StreamCap KDoc.
                val bytes = connection.inputStream.use { readCappedBytes(it, MAX_PAGE_BYTES + 1) }
                if (bytes.size > MAX_PAGE_BYTES) return null
                String(bytes, Charsets.UTF_8)
            } catch (_: Throwable) {
                // CI-fix-33: Throwable, not Exception — a fetcher
                // must return null, never kill the caller's thread
                // with an Error (same lesson as readErrorBodyPrefix).
                null
            }
        }

        /**
         * The default byte fetcher (UX-31's preview): a plain GET
         * returning at most [maxBytes] raw bytes, 10 s timeouts.
         * Null when the fetch fails or the status is not 2xx.
         */
        suspend fun defaultByteFetcher(url: String, maxBytes: Int): ByteArray? {
            return try {
                val connection = URL(url).openConnection() as HttpURLConnection
                connection.connectTimeout = 10_000
                connection.readTimeout = 10_000
                connection.setRequestProperty(
                    "User-Agent",
                    "Mozilla/5.0 (Linux; Android 10) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36",
                )
                connection.instanceFollowRedirects = true
                if (connection.responseCode !in 200..299) return null
                // CI-fix-33: readCappedBytes, not readNBytes (API
                // 33+ — NoSuchMethodError on API 29); see StreamCap.
                connection.inputStream.use { readCappedBytes(it, maxBytes.coerceAtLeast(0)) }
            } catch (_: Throwable) {
                // CI-fix-33: Throwable, not Exception — a fetcher
                // returns null, never throws an Error at its caller.
                null
            }
        }

        /** The largest page body the recursion fetcher reads. */
        const val MAX_PAGE_BYTES: Int = 512 * 1024
    }
}
