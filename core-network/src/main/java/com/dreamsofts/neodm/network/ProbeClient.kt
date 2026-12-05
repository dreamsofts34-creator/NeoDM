package com.dreamsofts.neodm.network

/**
 * Probe contract (`:core-network`, contracts/probe.md, FR-001–FR-010).
 * The probe never throws for HTTP-level outcomes — failures are in
 * [ProbeResult.failureReason].
 */
interface ProbeClient {
    /**
     * Phase 3.14 (T097): per-request headers (Referer, User-Agent,
     * Cookie, Authorization) from the download's row + site rule.
     * Default empty keeps every existing caller compiling; the probe
     * strips Authorization/Cookie on cross-host redirect hops.
     */
    suspend fun probe(url: String, headers: Map<String, String> = emptyMap()): ProbeResult
}

data class RedirectHop(val url: String, val status: Int)

data class ProbeResult(
    /** URL after redirects. */
    val finalUrl: String,
    val redirectTrail: List<RedirectHop>,
    /** From `Content-Range` on a 206; null = unknown / chunked. */
    val totalBytes: Long?,
    /** True ONLY on 206 + valid `Content-Range`. */
    val rangeSupported: Boolean,
    /** Strong ETag only (no `W/` prefix). */
    val etag: String?,
    /** `W/` ETag, diagnostics only — never a resume validator. */
    val etagWeak: String?,
    /** Raw `Last-Modified` header. */
    val lastModified: String?,
    /** Sanitized file name. */
    val fileName: String,
    val mimeType: String?,
    /** True when `Content-Type: text/html` and a file was expected. */
    val isTrap: Boolean,
    /** Null on success, e.g. `TOO_MANY_REDIRECTS`, `TLS_ERROR`. */
    val failureReason: String?,
    /**
     * Parsed `Retry-After` wait in ms when the probe itself was rate
     * limited (429/503), capped at 300 s — the engine honours it on
     * probe retries (FR-031/FR-032). Null otherwise.
     */
    val retryAfterMs: Long? = null,
    /**
     * CI-fix-30 (F09): the final response's HTTP status (200/206 on
     * success, the failing status otherwise), so the engine can log
     * the exact status instead of inferring it from the reason.
     * Null when no response arrived (transport failure, TLS error,
     * proxy failure) or the probe implementation predates it.
     */
    val httpStatus: Int? = null,
    /**
     * CI-fix-38 (Fix 4b / B1): whether the final response was
     * chunked (`Transfer-Encoding: chunked`), and the raw
     * `Content-Range` header when the server sent one. The engine's
     * probe diagnostic logs both (redacted, host-only context).
     */
    val chunked: Boolean = false,
    val contentRange: String? = null,
)
