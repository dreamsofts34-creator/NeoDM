package com.dreamsofts.neodm.fulguris.documentstart

import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.util.ArrayDeque

/**
 * A request the §3.1 relay transport registered for the pipeline
 * to serve (spec 025, gap fix 2026-12-03, F-RELAY — 1DM's
 * `__idmWebResourceRelay` transport, re-implemented clean-room).
 *
 * The page's AJAX script registers one of these when a
 * relay-eligible XHR/fetch is sent (see [JsBridge.relayRegister]);
 * the pipeline's step 18 ([com.dreamsofts.neodm.fulguris.pipeline.RequestPipeline])
 * serves it with the natively fetched response. The fields are the
 * request as the page made it: the method (normalised to upper
 * case), the absolute URL, the headers the page set
 * (`setRequestHeader` / `init.headers`, forbidden names already
 * excluded by the script), the body when it is a string (null =
 * no body — a `FormData`/`Blob`/`ArrayBuffer` body cannot cross
 * the JS bridge, so the script never registers one), whether the
 * session cookie may travel, and the fetch redirect mode.
 */
data class RelayJob(
    val url: String,
    val method: String,
    val headers: Map<String, String> = emptyMap(),
    val body: String? = null,
    val sendCookies: Boolean = true,
    val redirectMode: String = WebResourceRelay.REDIRECT_FOLLOW,
    val registeredAtMs: Long = System.currentTimeMillis(),
)

/**
 * The response a relay fetch produced. `headers` keeps every
 * value (`Set-Cookie` can repeat); the body is fully buffered
 * (the relay declines bodies over [WebResourceRelay.MAX_BODY_BYTES]
 * instead of truncating one). `finalUrl` is the URL after
 * redirects — the pipeline cannot express it in a
 * `WebResourceResponse` (see [WebResourceRelay.serve]), so it is
 * recorded here for diagnostics and tests.
 */
data class RelayResponse(
    val status: Int,
    val reason: String,
    val headers: Map<String, List<String>>,
    val body: ByteArray,
    val finalUrl: String,
)

/**
 * The native §3.1 relay transport (spec 025, gap fix 2026-12-03,
 * F-RELAY — 1DM's `window.__idmWebResourceRelay`, NeoDM-named
 * `window.__ndmWebResourceRelay`).
 *
 * 1DM's relay routes a page's relay-eligible XHR/fetch through
 * native code instead of the WebView's network stack: the script
 * detaches the XHR (`detachXHR`), the native side sends it
 * (`sendXHR` / `fetch`), and the response is driven back into the
 * page XHR. NeoDM has no native XHR driver — the WebView bridge
 * cannot hold a JS object reference, so native code cannot drive a
 * page XHR's state machine — so the transport is served through
 * the pipeline instead (the design the task's "wired into the
 * request pipeline" names):
 *
 * 1. The script registers the request here ([register]) and still
 *    issues the platform send/fetch — the platform request is the
 *    trigger, and no traffic leaves the device for it: the
 *    pipeline's step 18 ([serve]) answers it locally with the
 *    relay's response. The XHR/fetch then runs its normal state
 *    machine on the real status, headers and body — no shadow
 *    accessors, no base64 body round-trip through
 *    `evaluateJavascript`, no size cap on the delivered body
 *    beyond [MAX_BODY_BYTES].
 * 2. The fetch itself is plain [HttpURLConnection] in
 *    `:fulguris-core` (no new dependency — the module has no
 *    OkHttp). It follows redirects (up to [MAX_REDIRECTS]),
 *    sends the session cookie from [CookieManager] unless the
 *    page asked otherwise, and writes `Set-Cookie` back to the
 *    store.
 * 3. Any failure declines the job ([serve] returns null) and the
 *    WebView fetches normally — the relay can only fail open,
 *    never break a page. A job that is never served goes stale
 *    after [JOB_TTL_MS] and is dropped, so a stolen/abandoned
 *    registration cannot answer a later unrelated request.
 *
 * Divergences from 1DM, all forced by the architecture above and
 * recorded here, not silently:
 * - The platform send/fetch still runs (as the trigger). 1DM's
 *   `sendXHR` returning true skips it, because 1DM's native side
 *   drives the XHR. The page cannot observe the difference: the
 *   platform request is answered at step 18 before any socket
 *   opens.
 * - `logXHR` still runs for relayed requests (1DM skips it): the
 *   platform request exists and must be marked XHR-consumed, or
 *   the pipeline would misclassify it at steps 7/9/12.
 * - The relay never bypasses the ad-block engine call (step 12):
 *   a relayed request still passes steps 1–17, so a blocked URL
 *   is still blocked. 1DM's relayed requests never reach its
 *   pipeline at all; NeoDM's do, because the trigger is a real
 *   platform request.
 * - `responseURL` on a redirect is the requested URL, not the
 *   final one: a `WebResourceResponse` cannot express a redirect
 *   target, and the fetcher's [RelayResponse.finalUrl] is not
 *   visible to the page. Status, headers and body are the final
 *   response's.
 * - `fetch` with `mode: 'no-cors'` is never relayed (the script
 *   declines it): serving the real body through the intercept
 *   would turn an opaque response transparent.
 * - Only string request bodies are relayed; only
 *   [SUPPORTED_METHODS] are relayed (`PATCH` and exotic verbs
 *   fall back to the platform fetch — `HttpURLConnection` cannot
 *   send them). A declined registration is invisible to the
 *   page: the platform request proceeds normally.
 *
 * This is NOT K4's VPN relay: nothing here routes through a VPN
 * or touches DNS. The relay decision is per URL
 * ([shouldRelay]) and per site (the script only creates the relay
 * object when the AJAX mode's bit 4 is set); with no VPN, the
 * native policy is "relay any network URL for a relay-enabled
 * page".
 *
 * Thread-safety: the bridge calls ([register], [abort],
 * [shouldRelay]) arrive on JS bridge threads and [serve] on
 * WebView network threads — the pending/in-flight state is
 * guarded by one lock. The fetcher runs synchronously in
 * [serve], on the intercept thread (the same thread a platform
 * fetch would block).
 *
 * No engine seam: the fetch is done here, the response is served
 * through the pipeline intercept, and progress events are
 * untouched — `EngineImpl` is not involved and not modified.
 */
class WebResourceRelay(
    /**
     * The fetch. Null = the default [HttpURLConnection] fetch
     * ([fetchViaHttp]); tests inject a fake. Null, not a default
     * argument: a default of `::fetchViaHttp` would touch `this`
     * before the instance is initialised (Kotlin rejects it).
     */
    fetcher: ((RelayJob, Map<String, String>) -> RelayResponse?)? = null,
    /** The session cookie for a URL (default: the WebView cookie store). */
    private val cookieFor: (String) -> String? = { url ->
        CookieManager.getInstance().getCookie(url)
    },
    /** Where a fetched `Set-Cookie` goes (default: the WebView cookie store). */
    private val cookieSink: (String, String) -> Unit = { url, value ->
        CookieManager.getInstance().setCookie(url, value)
    },
    /** The clock (tests pin it for the staleness window). */
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val fetcher: (RelayJob, Map<String, String>) -> RelayResponse? =
        fetcher ?: ::fetchViaHttp
    private val lock = Any()

    /** Pending jobs, FIFO per (method, fragment-stripped URL). */
    private val pending = LinkedHashMap<RelayKey, ArrayDeque<RelayJob>>()

    /** The live default-fetcher connection per key (for [abort]). */
    private val inFlight = LinkedHashMap<RelayKey, HttpURLConnection>()

    /** True when the relay may handle [url] at all: a network URL only — never `blob:`/`data:`/`about:`. */
    fun shouldRelay(url: String): Boolean {
        if (url.isBlank()) return false
        return try {
            val scheme = URI(url).scheme?.lowercase()
            scheme == "http" || scheme == "https"
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Register a relay job (the script's `sendXHR` / `fetch` call
     * site). False when the job cannot be relayed — a blank or
     * non-network URL, an unsupported method, or a full queue —
     * and the page falls back to the platform request. The method
     * is normalised to upper case (the pipeline's
     * `WebResourceRequest.method` is upper case; the script's
     * method may not be).
     */
    fun register(job: RelayJob): Boolean {
        if (job.url.isBlank() || !shouldRelay(job.url)) return false
        val method = job.method.uppercase()
        if (method !in SUPPORTED_METHODS) return false
        val key = keyOf(method, job.url)
        synchronized(lock) {
            val queue = pending.getOrPut(key) { ArrayDeque() }
            if (queue.size >= MAX_PENDING_PER_KEY) return false
            if (pendingCountLocked() >= MAX_PENDING_TOTAL) return false
            queue.addLast(job.copy(method = method))
            return true
        }
    }

    /**
     * Serve a relay-marked request (the pipeline's step 18): the
     * oldest fresh job for (method, URL), or null to pass through
     * — no job, a stale job, a declined fetch, or any failure.
     * A job is consumed exactly once. The request's own headers
     * are the base (the WebView's view of the same request —
     * User-Agent, Accept, …); the page's captured headers win on
     * conflict; the session cookie is added unless the job says
     * otherwise.
     */
    fun serve(request: WebResourceRequest): WebResourceResponse? {
        val url = request.url.toString()
        val job = pollFreshJob(request.method, url) ?: return null
        val merged = LinkedHashMap<String, String>()
        for ((name, value) in request.requestHeaders) merged[name] = value
        for ((name, value) in job.headers) {
            val existing = merged.keys.firstOrNull { it.equals(name, ignoreCase = true) }
            if (existing != null) merged.remove(existing)
            merged[name] = value
        }
        if (job.sendCookies) {
            val hasCookie = merged.keys.any { it.equals("Cookie", ignoreCase = true) }
            if (!hasCookie) {
                try {
                    cookieFor(url)?.let { merged["Cookie"] = it }
                } catch (_: Exception) {
                    // No cookie store — the request goes without one.
                }
            }
        }
        val response = try {
            fetcher(job, merged)
        } catch (_: Exception) {
            null
        } ?: return null
        // A 3xx cannot be served through WebResourceResponse (its
        // constructor throws) — decline and let the platform fetch
        // (which enforces the fetch redirect mode itself).
        if (response.status in 300..399) return null
        // Set-Cookie goes to the cookie store, not the headers map:
        // joining several Set-Cookie values with ", " corrupts the
        // Expires dates, and JS cannot read Set-Cookie anyway.
        for ((name, values) in response.headers) {
            if (!name.equals("Set-Cookie", ignoreCase = true)) continue
            for (value in values) {
                try {
                    cookieSink(url, value)
                } catch (_: Exception) {
                    // A bad cookie must not fail the response.
                }
            }
        }
        val headers = LinkedHashMap<String, String>()
        for ((name, values) in response.headers) {
            if (name.equals("Set-Cookie", ignoreCase = true)) continue
            // The body is already de-chunked: passing the header
            // through would make the WebView expect chunk framing.
            if (name.equals("Transfer-Encoding", ignoreCase = true)) continue
            headers[name] = values.joinToString(", ")
        }
        // The real body size, not the header's (a transparently
        // decompressed body is shorter than the compressed length
        // the server advertised).
        headers["Content-Length"] = response.body.size.toString()
        val contentType = response.headers.entries
            .firstOrNull { it.key.equals("Content-Type", ignoreCase = true) }
            ?.value?.firstOrNull().orEmpty()
        val mime = contentType.substringBefore(';').trim().ifEmpty { "application/octet-stream" }
        val encoding = contentType.split(';')
            .map { it.trim() }
            .firstOrNull { it.startsWith("charset=", ignoreCase = true) }
            ?.substringAfter('=', "")
            ?.trim()?.trim('"')?.ifEmpty { "utf-8" }
            ?: "utf-8"
        return try {
            WebResourceResponse(
                mime,
                encoding,
                response.status,
                response.reason,
                headers,
                ByteArrayInputStream(response.body),
            )
        } catch (_: Exception) {
            // A status the constructor refuses (defensive — the
            // 3xx check above already declined those).
            null
        }
    }

    /**
     * Cancel a relay job (the script's `abortXHR` /
     * `abortDetachedXHR` call site): pending jobs for the key are
     * dropped, and a live default-fetcher connection for the key
     * is disconnected (its read fails and the fetch declines).
     * A job registered after this call is unaffected — the abort
     * cancels what exists now, not the future.
     */
    fun abort(url: String, method: String) {
        val key = keyOf(method, url)
        val connection = synchronized(lock) {
            pending.remove(key)
            inFlight.remove(key)
        }
        try {
            connection?.disconnect()
        } catch (_: Exception) {
            // Already gone.
        }
    }

    /** How many jobs are pending (diagnostics + tests). */
    fun pendingCount(): Int = synchronized(lock) { pendingCountLocked() }

    private fun pendingCountLocked(): Int = pending.values.sumOf { it.size }

    private fun keyOf(method: String, url: String): RelayKey =
        method.uppercase() to url.substringBefore('#')

    /**
     * The oldest fresh job for (method, URL), consumed. Stale jobs
     * (older than [JOB_TTL_MS]) are dropped in place — a job whose
     * platform request never arrived (aborted XHR, torn page) must
     * not answer a later unrelated request to the same URL.
     */
    private fun pollFreshJob(method: String, url: String): RelayJob? {
        val key = keyOf(method, url)
        synchronized(lock) {
            val queue = pending[key] ?: return null
            while (true) {
                val job = queue.pollFirst() ?: run {
                    pending.remove(key)
                    return null
                }
                if (clock() - job.registeredAtMs <= JOB_TTL_MS) return job
            }
        }
    }

    /**
     * The default fetch: [HttpURLConnection], redirects followed
     * by hand (up to [MAX_REDIRECTS], the fetch standard's
     * method/body rewrite), `Set-Cookie` left for [serve] to
     * store. Null = decline (the platform fetch proceeds): a
     * non-HTTP error, a timeout, a body over [MAX_BODY_BYTES], a
     * redirect the job's mode forbids, or a final 3xx.
     *
     * The connection is registered in [inFlight] for the current
     * leg so [abort] can disconnect it; each leg is disconnected
     * in `finally`.
     */
    private fun fetchViaHttp(job: RelayJob, headers: Map<String, String>): RelayResponse? {
        val key = keyOf(job.method, job.url)
        var currentUrl = job.url
        var currentMethod = job.method
        var currentBody: String? = job.body
        var redirects = 0
        while (true) {
            if (redirects > MAX_REDIRECTS) return null
            val connection = try {
                URL(currentUrl).openConnection() as? HttpURLConnection ?: return null
            } catch (_: Exception) {
                return null
            }
            synchronized(lock) { inFlight[key] = connection }
            try {
                connection.requestMethod = currentMethod
                connection.instanceFollowRedirects = false
                connection.connectTimeout = CONNECT_TIMEOUT_MS
                connection.readTimeout = READ_TIMEOUT_MS
                connection.useCaches = false
                // On a redirect leg to another origin the auth and
                // cookie headers must not leak (browser behaviour).
                val legHeaders = legHeadersFor(headers, job.url, currentUrl)
                for ((name, value) in legHeaders) connection.setRequestProperty(name, value)
                val bodyBytes = currentBody?.toByteArray(Charsets.UTF_8)
                if (bodyBytes != null && currentMethod != "HEAD") {
                    connection.doOutput = true
                    connection.setFixedLengthStreamingMode(bodyBytes.size)
                    connection.outputStream.use { it.write(bodyBytes) }
                } else if (bodyBytes == null && currentMethod in METHODS_WITH_EMPTY_BODY) {
                    // A POST/PUT/DELETE with no body still carries
                    // Content-Length: 0, as the platform request does.
                    connection.doOutput = true
                    connection.setFixedLengthStreamingMode(0)
                }
                val status = try {
                    connection.responseCode
                } catch (_: Exception) {
                    return null
                }
                if (status in 300..399) {
                    if (job.redirectMode == REDIRECT_ERROR || job.redirectMode == REDIRECT_MANUAL) return null
                    val location = connection.getHeaderField("Location")
                    if (location.isNullOrBlank()) return null
                    val nextUrl = try {
                        URL(URL(currentUrl), location).toString()
                    } catch (_: Exception) {
                        return null
                    }
                    if (!shouldRelay(nextUrl)) return null
                    when {
                        status == 303 || ((status == 301 || status == 302) && currentMethod == "POST") -> {
                            if (currentMethod != "HEAD") {
                                currentMethod = "GET"
                                currentBody = null
                            }
                        }
                        status == 301 || status == 302 || status == 307 || status == 308 -> {
                            // Keep the method and the body.
                        }
                        else -> return null // 300/304/305: no follow; the platform proceeds.
                    }
                    currentUrl = nextUrl
                    redirects++
                    continue
                }
                val contentLength = connection.getHeaderField("Content-Length")?.toLongOrNull()
                if (contentLength != null && contentLength > MAX_BODY_BYTES) return null
                val responseHeaders = connection.headerFields
                    .filterKeys { it != null }
                    .mapKeys { it.key!! }
                val body = readCapped(connection) ?: return null
                return RelayResponse(
                    status = status,
                    reason = connection.responseMessage ?: "",
                    headers = responseHeaders,
                    body = body,
                    finalUrl = currentUrl,
                )
            } catch (_: Exception) {
                return null
            } finally {
                synchronized(lock) {
                    if (inFlight[key] === connection) inFlight.remove(key)
                }
                try {
                    connection.disconnect()
                } catch (_: Exception) {
                    // Already gone.
                }
            }
        }
    }

    /**
     * Read the response body, capped at [MAX_BODY_BYTES] (null =
     * over the cap or unreadable — decline). Error statuses (4xx /
     * 5xx) throw from `inputStream`; their body lives on
     * `errorStream` — an XHR must still see a 404's body.
     */
    private fun readCapped(connection: HttpURLConnection): ByteArray? {
        val stream = try {
            connection.inputStream
        } catch (_: IOException) {
            connection.errorStream ?: return ByteArray(0)
        } ?: return ByteArray(0)
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        stream.use {
            while (true) {
                val read = try {
                    it.read(buffer)
                } catch (_: IOException) {
                    return null
                }
                if (read < 0) break
                if (out.size() + read > MAX_BODY_BYTES) return null
                out.write(buffer, 0, read)
            }
        }
        return out.toByteArray()
    }

    /** This leg's headers: auth + cookie are dropped on a cross-origin redirect leg. */
    private fun legHeadersFor(
        headers: Map<String, String>,
        originalUrl: String,
        legUrl: String,
    ): Map<String, String> {
        if (sameOrigin(originalUrl, legUrl)) return headers
        return headers.filterKeys {
            !it.equals("Authorization", ignoreCase = true) &&
                !it.equals("Cookie", ignoreCase = true)
        }
    }

    private fun sameOrigin(a: String, b: String): Boolean {
        return try {
            val ua = URI(a)
            val ub = URI(b)
            ua.scheme?.lowercase() == ub.scheme?.lowercase() &&
                ua.host?.lowercase() == ub.host?.lowercase() &&
                effectivePort(ua) == effectivePort(ub)
        } catch (_: Exception) {
            false
        }
    }

    private fun effectivePort(uri: URI): Int {
        if (uri.port != -1) return uri.port
        return when (uri.scheme?.lowercase()) {
            "http" -> 80
            "https" -> 443
            else -> -1
        }
    }

    companion object {
        /** The (method, URL) a pending job is keyed by. */
        private typealias RelayKey = Pair<String, String>

        /** Methods the default fetcher can send (`HttpURLConnection`'s set — `PATCH` is not in it). */
        val SUPPORTED_METHODS: Set<String> = setOf("GET", "POST", "HEAD", "PUT", "DELETE", "OPTIONS", "TRACE")

        /** Methods that carry `Content-Length: 0` with no body (a platform POST/PUT/DELETE does). */
        private val METHODS_WITH_EMPTY_BODY: Set<String> = setOf("POST", "PUT", "DELETE")

        /** A pending job goes stale after 30 s (its platform request never arrived). */
        const val JOB_TTL_MS: Long = 30_000L

        /** Pending jobs per (method, URL) — backpressure against a runaway page. */
        const val MAX_PENDING_PER_KEY: Int = 8

        /** Pending jobs in total. */
        const val MAX_PENDING_TOTAL: Int = 64

        /** Redirects followed per fetch (the browser standard). */
        const val MAX_REDIRECTS: Int = 20

        /** Connect timeout for a relay fetch. */
        const val CONNECT_TIMEOUT_MS: Int = 15_000

        /** Read timeout for a relay fetch. */
        const val READ_TIMEOUT_MS: Int = 30_000

        /**
         * The largest relayed body (64 MiB): bigger bodies are
         * declined and the platform fetch handles them — the relay
         * must never buffer an unbounded body.
         */
        const val MAX_BODY_BYTES: Long = 64L * 1024 * 1024

        /** Fetch redirect modes (the script passes the page's `init.redirect`). */
        const val REDIRECT_FOLLOW: String = "follow"
        const val REDIRECT_ERROR: String = "error"
        const val REDIRECT_MANUAL: String = "manual"
    }
}
