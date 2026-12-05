package com.dreamsofts.neodm.network

import java.io.IOException
import java.net.URL
import javax.net.ssl.SSLException
import okhttp3.Call
import okhttp3.Request
import okhttp3.Response

/**
 * Probe implementation (contracts/probe.md, FR-001–FR-010, FR-029).
 *
 * Issues `GET` + `Range: bytes=0-0` + `Accept-Encoding: identity` first;
 * HEAD only as a fallback (transport failure with no response, or a 405
 * on GET). The body is never read beyond the first byte — the response is
 * closed immediately after headers are read. Manual redirect loop, max
 * **20 hops**, trail recorded; a 21st hop → `TOO_MANY_REDIRECTS`. A
 * redirect straight back to the URL just requested is an immediate loop
 * (it fails on the second request to that URL); a two-URL cycle is
 * different — it runs to the 20-hop cap. Cross-host hops drop
 * `Authorization`/`Cookie`. Chunked responses carry no usable length:
 * `Transfer-Encoding: chunked` → `totalBytes = null`, stream mode.
 *
 * Size comes from `Content-Range: bytes 0-0/TOTAL` on a 206. A 200 to the
 * ranged GET → `rangeSupported = false`, size from `Content-Length` when
 * present, else null (stream mode, not an error). Strong ETag → `etag`,
 * `W/` ETag → `etagWeak` only. A 200 also captures a whole-file hash
 * (`X-Goog-Hash` else `Content-MD5`) into `contentHash` — a 206 never
 * does (a range hash is not a file hash). `Content-Type: text/html` → `isTrap = true`.
 * Self-signed/invalid TLS → `TLS_ERROR` with the default `X509TrustManager`
 * — no custom trust manager exists in Phase 1.
 */
class OkHttpProbeClient(
    /** [Call.Factory] (an [okhttp3.OkHttpClient] in production) — a fake factory drives unit tests. */
    private val client: Call.Factory,
    /**
     * Headers sent on the first request (empty in Phase 1 — no credentials
     * are sent). They exist so the cross-host stripping rule is testable:
     * on a cross-host hop `Authorization`/`Cookie` are dropped.
     */
    private val defaultHeaders: Map<String, String> = emptyMap(),
) : ProbeClient {

    override suspend fun probe(url: String, headers: Map<String, String>): ProbeResult {
        val parsed = try {
            URL(url)
        } catch (_: Exception) {
            throw IllegalArgumentException("malformed URL: $url")
        }
        return probeWithRedirects(parsed.toString(), defaultHeaders + headers)
    }

    private fun probeWithRedirects(startUrl: String, headers: Map<String, String>): ProbeResult {
        var currentUrl = startUrl
        var currentHeaders = headers
        val trail = mutableListOf<RedirectHop>()
        // URL requested on the previous hop: a redirect straight back to
        // the URL just requested is an immediate loop (see below). No
        // visited-set: a two-URL cycle must run to the 20-hop cap.
        var previousUrl: String? = null

        repeat(MAX_REDIRECTS + 1) { hop ->
            val request = buildProbeRequest(currentUrl, currentHeaders)
            val response = try {
                client.newCall(request).execute()
            } catch (e: ProxyUnreachableException) {
                // Phase 2.10 (FR-1005): the configured proxy is
                // unreachable — a clear reason, never a silent direct
                // fallback (and never the HEAD fallback: a dead proxy
                // would fail that the same way).
                return failureResult(currentUrl, trail, "PROXY_UNREACHABLE")
            } catch (e: SSLException) {
                return failureResult(currentUrl, trail, "TLS_ERROR")
            } catch (_: IOException) {
                // Transport failure with no response → HEAD fallback once.
                return headFallback(currentUrl, trail, currentHeaders)
            }
            response.use { res ->
                val status = res.code
                if (status in REDIRECT_STATUSES) {
                    val location = res.header("Location")
                        ?: return failureResult(currentUrl, trail, "HTTP_$status", httpStatus = status)
                    // 21st hop: fail without recording it — the trail caps
                    // at 20 (1 initial + 20 followed hops = 21 requests).
                    if (hop == MAX_REDIRECTS) {
                        return failureResult(currentUrl, trail, "TOO_MANY_REDIRECTS", httpStatus = status)
                    }
                    val next = resolve(currentUrl, location)
                    // Immediate loop: the redirect target is the URL just
                    // requested, and this is the second request to it.
                    if (next == currentUrl && currentUrl == previousUrl) {
                        return failureResult(currentUrl, trail, "TOO_MANY_REDIRECTS", httpStatus = status)
                    }
                    trail.add(RedirectHop(currentUrl, status))
                    if (isCrossHost(currentUrl, next)) {
                        currentHeaders = currentHeaders - "Authorization" - "Cookie"
                    }
                    previousUrl = currentUrl
                    currentUrl = next
                    return@repeat
                }
                if (status == 405) {
                    return headFallback(currentUrl, trail, currentHeaders)
                }
                return buildResult(currentUrl, trail, res)
            }
        }
        return failureResult(currentUrl, trail, "TOO_MANY_REDIRECTS")
    }

    /**
     * HEAD fallback: headers only, range support never proven by HEAD.
     *
     * CI-fix-32 (F09): the fallback used to build a BARE request — no
     * User-Agent, no Referer, no Accept — so a host that 403s bare
     * requests (thinkbroadband: UA-less → 403) failed the fallback
     * even when the ranged GET's headers would have succeeded. The
     * caller's headers travel here too (already stripped of
     * Authorization/Cookie on cross-host hops by the caller).
     */
    private fun headFallback(url: String, trail: List<RedirectHop>, headers: Map<String, String>): ProbeResult {
        val builder = Request.Builder().url(url).head()
            .header("Accept-Encoding", "identity")
        for ((name, value) in headers) builder.header(name, value)
        val request = builder.build()
        val response = try {
            client.newCall(request).execute()
        } catch (e: ProxyUnreachableException) {
            // Phase 2.10 (FR-1005): see probeWithRedirects — a dead
            // proxy is a clear reason, not a NETWORK_ERROR.
            return failureResult(url, trail, "PROXY_UNREACHABLE")
        } catch (e: SSLException) {
            return failureResult(url, trail, "TLS_ERROR")
        } catch (_: IOException) {
            return failureResult(url, trail, "NETWORK_ERROR")
        }
        return response.use { res ->
            if (res.code !in 200..299) {
                return failureResult(url, trail, reasonForStatus(res.code), httpStatus = res.code)
            }
            buildResult(url, trail, res, rangeProven = false)
        }
    }

    private fun buildProbeRequest(url: String, headers: Map<String, String>): Request {
        val builder = Request.Builder().url(url).get()
            .header("Range", RANGE_HEADER)
            .header("Accept-Encoding", "identity")
        for ((name, value) in headers) builder.header(name, value)
        return builder.build()
    }

    private fun buildResult(
        url: String,
        trail: List<RedirectHop>,
        res: Response,
        rangeProven: Boolean = true,
    ): ProbeResult {
        val status = res.code
        if (status !in 200..299) {
            return failureResult(url, trail, reasonForStatus(status), res.header("Retry-After"), httpStatus = status)
        }
        val contentRange = res.header("Content-Range")
        val is206 = status == 206
        // Chunked responses carry no usable length (research Decision 2):
        // the size is unknown and the download runs in stream mode, even
        // when a Content-Range total is present.
        val chunked = res.header("Transfer-Encoding")
            ?.contains("chunked", ignoreCase = true) == true
        // CI-fix-38 (Fix 4b): a HEAD fallback that advertises
        // `Accept-Ranges: bytes` WITH a `Content-Length` proves ranges
        // — the server states it serves ranges for a known length, so
        // the download may plan segments from it. Without the
        // advertisement (or without a length) the fallback stays
        // range-unproven, exactly as before.
        val acceptRangesBytes = res.header("Accept-Ranges")
            ?.equals("bytes", ignoreCase = true) == true
        val totalBytesFromLength = res.header("Content-Length")?.toLongOrNull()
        val rangeSupported = !chunked && (
            (rangeProven && is206 && parseContentRangeTotal(contentRange) != null) ||
                (!rangeProven && !is206 && acceptRangesBytes && totalBytesFromLength != null)
            )
        val totalBytes = when {
            chunked -> null
            rangeSupported -> parseContentRangeTotal(contentRange) ?: totalBytesFromLength
            else -> totalBytesFromLength
        }
        val etagHeader = res.header("ETag")
        val (etag, etagWeak) = when {
            etagHeader == null -> null to null
            etagHeader.startsWith("W/") -> null to etagHeader
            else -> etagHeader to null
        }
        // Whole-file content hash — 200 ONLY. On a 206 the same
        // header would describe the range, not the file (a range hash
        // compared against a stored whole-file hash would
        // false-mismatch on every resume). `X-Goog-Hash` is Google's
        // whole-file hash (crc32c=/md5=); `Content-MD5` is the same
        // idea on other hosts. Engine-power fix 2026-12-05: Google
        // Drive video-download links send no ETag/Last-Modified —
        // this hash is their only validator.
        val contentHash = if (status == 200) {
            res.header("X-Goog-Hash") ?: res.header("Content-MD5")
        } else {
            null
        }
        val contentType = res.header("Content-Type")
        val mimeType = contentType?.substringBefore(';')?.trim()
        val isTrap = mimeType?.equals("text/html", ignoreCase = true) == true
        val fileName = deriveFileName(res, url, mimeType)
        return ProbeResult(
            finalUrl = url,
            redirectTrail = trail,
            totalBytes = totalBytes,
            rangeSupported = rangeSupported,
            etag = etag,
            etagWeak = etagWeak,
            lastModified = res.header("Last-Modified"),
            contentHash = contentHash,
            fileName = fileName,
            mimeType = mimeType,
            isTrap = isTrap,
            failureReason = null,
            // CI-fix-30 (F09): the exact status, for the engine's
            // redacted probe logging (run 5 must prove it from logcat).
            httpStatus = status,
            // CI-fix-38 (B1): chunked + raw Content-Range for the probe diagnostic.
            chunked = chunked,
            contentRange = contentRange,
        )
    }

    private fun deriveFileName(res: Response, url: String, mimeType: String?): String {
        val fromHeader = ContentDisposition.parseFileName(res.header("Content-Disposition"))
        val ext = mimeType?.let { mimeToExtension(it) }
        val raw = fromHeader ?: url.substringAfterLast('/').substringBefore('?')
            .takeIf { it.isNotEmpty() } ?: "download"
        // Percent-decode without form-encoding '+' → ' ' conversion.
        val decoded = try {
            java.net.URLDecoder.decode(raw.replace("+", "%2B"), "UTF-8")
        } catch (_: Exception) {
            raw
        }
        return FileNameSanitizer.sanitize(decoded, ext)
    }

    private fun failureResult(
        url: String,
        trail: List<RedirectHop>,
        reason: String,
        retryAfterHeader: String? = null,
        httpStatus: Int? = null,
    ): ProbeResult =
        ProbeResult(
            finalUrl = url,
            redirectTrail = trail,
            totalBytes = null,
            rangeSupported = false,
            etag = null,
            etagWeak = null,
            lastModified = null,
            fileName = "download",
            mimeType = null,
            isTrap = false,
            failureReason = reason,
            httpStatus = httpStatus,
            retryAfterMs = if (reason == "RATE_LIMITED" || reason == "SERVICE_UNAVAILABLE") {
                RetryAfter.parse(retryAfterHeader, System.currentTimeMillis())
            } else {
                null
            },
        )

    companion object {
        const val MAX_REDIRECTS = 20
        const val RANGE_HEADER = "bytes=0-0"

        private val REDIRECT_STATUSES = setOf(301, 302, 303, 307, 308)

        /** `Content-Range: bytes 0-0/TOTAL` → TOTAL, else null. */
        fun parseContentRangeTotal(header: String?): Long? {
            if (header == null) return null
            val match = Regex("""bytes\s+\d+-\d+/(\d+)""").find(header.trim()) ?: return null
            return match.groupValues[1].toLongOrNull()
        }

        /** Probe-level reason for an HTTP status (engine maps retryability from it). */
        fun reasonForStatus(status: Int): String = when (status) {
            // Phase 2.4 (FR-006/contract §2): a first-request 403 is
            // AUTH_EXPIRED — the engine recognises "FORBIDDEN" (the
            // ErrorClassifier vocabulary), not "HTTP_403", so the probe
            // must emit the canonical name or the refresh flow never fires.
            403 -> "FORBIDDEN"
            404 -> "NOT_FOUND"
            // Phase 2.10 (FR-1004, contracts §6.4): a 407 from the
            // proxy is a proxy-auth failure — never retried, and the
            // engine recognises "PROXY_AUTH_FAILED", not "HTTP_407".
            407 -> "PROXY_AUTH_FAILED"
            410 -> "LINK_EXPIRED"
            429 -> "RATE_LIMITED"
            503 -> "SERVICE_UNAVAILABLE"
            507 -> "SERVER_STORAGE_FULL"
            else -> "HTTP_$status"
        }

        fun resolve(base: String, location: String): String =
            URL(URL(base), location).toString()

        fun isCrossHost(from: String, to: String): Boolean {
            val a = URL(from)
            val b = URL(to)
            val aPort = if (a.port == -1) a.defaultPort else a.port
            val bPort = if (b.port == -1) b.defaultPort else b.port
            return !a.protocol.equals(b.protocol, ignoreCase = true) ||
                !a.host.equals(b.host, ignoreCase = true) ||
                aPort != bPort
        }

        private fun mimeToExtension(mime: String): String? = when (mime.lowercase()) {
            "application/pdf" -> "pdf"
            "application/zip" -> "zip"
            "video/mp4" -> "mp4"
            "audio/mpeg" -> "mp3"
            "image/jpeg" -> "jpg"
            "image/png" -> "png"
            else -> null
        }
    }
}
