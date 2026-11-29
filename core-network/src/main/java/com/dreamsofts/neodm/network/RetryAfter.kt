package com.dreamsofts.neodm.network

import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * `Retry-After` parsing (RFC 9110 §10.2.3, research Decision 8).
 * Lives in `:core-network` so both the probe (which honours it on probe
 * retries) and `:core-engine`'s [com.dreamsofts.neodm.engine.ErrorClassifier]
 * share one implementation — the network module must never depend on the
 * engine, so the parser cannot live there.
 */
object RetryAfter {

    /** `Retry-After` waits are capped at 300 s (spec clarification). */
    const val CAP_MS = 300_000L

    /**
     * Parses a `Retry-After` header (decimal seconds, or an IMF-fixdate
     * HTTP-date) into a wait in ms, capped at [CAP_MS]. Null when the
     * header is missing/unparseable (caller falls back to exponential
     * backoff). A server-directed wait is honoured as given (up to the
     * cap) — no jitter is applied to it.
     */
    fun parse(header: String?, nowMs: Long): Long? {
        if (header.isNullOrBlank()) return null
        val trimmed = header.trim()
        trimmed.toLongOrNull()?.let { seconds ->
            if (seconds < 0) return null
            return minOf(seconds * 1_000, CAP_MS)
        }
        return try {
            val format = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss z", Locale.US)
            format.timeZone = TimeZone.getTimeZone("GMT")
            val date = format.parse(trimmed) ?: return null
            val waitMs = date.time - nowMs
            if (waitMs < 0) 0L else minOf(waitMs, CAP_MS)
        } catch (_: Exception) {
            null
        }
    }
}
