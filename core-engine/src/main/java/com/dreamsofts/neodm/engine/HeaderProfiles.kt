package com.dreamsofts.neodm.engine

import com.dreamsofts.neodm.data.DownloadEntity
import com.dreamsofts.neodm.data.SiteRuleEntity
import com.dreamsofts.neodm.runtime.CredentialRef
import com.dreamsofts.neodm.runtime.CredentialStore

/**
 * Per-site request headers (Phase 3.14, T097, FR-3.14-05/06).
 *
 * One place builds the headers every request carries, so the probe
 * and every segment request send the same values: the row's Referer
 * and User-Agent, the row's cookie (resolved from its alias), the
 * site's extra headers, and the site credential as a preemptive Basic
 * `Authorization` header.
 *
 * Rules:
 * - The row wins over the site rule (an explicit per-download Referer
 *   or UA beats the site's profile).
 * - No credential value is ever logged or stored in Room — only the
 *   alias travels in the row/rule; the value is resolved here, used
 *   for one header, and the resolved array is wiped.
 * - Basic auth only in this chunk: the stored value is `user:pass`.
 *   Digest (RFC 7616 challenge-response) needs a 401 authenticator on
 *   the download client and is a follow-up — the credential plumbing
 *   (alias + store) already supports it.
 * - A site credential that answers 401 fails fast: the engine never
 *   retries an auth failure (2.4 rule), so a wrong credential costs
 *   exactly one request.
 */
object HeaderProfiles {

    /** The per-site rule source, looked up by host. Null = no rules. */
    fun interface SiteRuleProvider {
        suspend fun ruleFor(host: String): SiteRuleEntity?
    }

    /**
     * Builds the request headers for [row].
     *
     * @param row the download row (referrer, userAgent, cookieRef).
     * @param rule the site rule for the row's host, or null.
     * @param credentialStore resolves aliases to values, or null when
     *   no store is available (credential headers are then skipped —
     *   never faked).
     * @param fallbackUserAgent the browser UA sent only when neither
     *   the row, the site rule, nor the page's stored headers carry
     *   one (CI-fix-30, F09 — a host that 403s UA-less clients must
     *   never see a request with no User-Agent).
     */
    suspend fun headersFor(
        row: DownloadEntity,
        rule: SiteRuleEntity?,
        credentialStore: CredentialStore?,
        fallbackUserAgent: String? = null,
    ): Map<String, String> {
        val headers = LinkedHashMap<String, String>()
        // Spec 025 §9.1 (gap fix 2026-12-03, Gap 2): the page's
        // request headers for this URL (the row's
        // `additionalHeadersJson`, stored at enqueue) go in FIRST —
        // the page saw these headers, so the download sends them.
        // The row's canonical values below overwrite same-name
        // entries (a stale page `Referer` / `User-Agent` / `Cookie`
        // never beats the hand-off's own values). Credential-bearing
        // headers are NEVER taken from the stored map — the session
        // cookie travels only via the row's `cookieRef` (resolved
        // from the credential store below) and site auth only via
        // the site rule; a `Cookie` / `Authorization` entry in the
        // stored JSON is dropped, never sent (defence in depth —
        // the hand-off strips them before storing, see
        // `DownloadHandoff.stripSensitiveHeaders`).
        for ((name, value) in decodeAdditionalHeaders(row.additionalHeadersJson)) {
            if (name.isBlank() || value.isBlank()) continue
            if (name.lowercase() in SENSITIVE_HEADER_NAMES) continue
            headers[name] = value
        }
        val referrer = row.referrer?.takeIf { it.isNotBlank() }
        if (referrer != null) headers["Referer"] = referrer
        val userAgent = row.userAgent?.takeIf { it.isNotBlank() }
            ?: rule?.uaProfile?.takeIf { it.isNotBlank() }
        if (userAgent != null) {
            headers["User-Agent"] = userAgent
        } else if (headers.keys.none { it.equals("User-Agent", ignoreCase = true) }) {
            // CI-fix-30 (F09): no UA from the row, the rule, or the
            // page's stored headers — fall back to the browser UA so
            // the request never goes out UA-less to a host that 403s
            // such clients. The stored page UA (when present) is a
            // real browser UA, so it is kept over the fallback.
            fallbackUserAgent?.takeIf { it.isNotBlank() }?.let { headers["User-Agent"] = it }
        }
        // CI-fix-32 (F09): a browser-like Accept — OkHttp sends none,
        // and a host that 403s bare requests (thinkbroadband: UA-less
        // → 403 from this VM) may also key on Accept; the WebView's own
        // request (full browser header set) succeeds. Only when neither
        // the page's stored headers nor the row/rule carry one — an
        // explicit value is never overwritten. "*/*" is the honest
        // generic value for a download (any bytes).
        if (headers.keys.none { it.equals("Accept", ignoreCase = true) }) {
            headers["Accept"] = "*/*"
        }
        val cookieRef = row.cookieRef?.takeIf { it.isNotBlank() }
        if (cookieRef != null && credentialStore != null) {
            val value = credentialStore.resolve(CredentialRef(cookieRef))
            if (value != null) {
                try {
                    val cookie = String(value).trim()
                    if (cookie.isNotEmpty()) headers["Cookie"] = cookie
                } finally {
                    value.fill('\u0000')
                }
            }
        }
        val siteCredential = rule?.credentialRef?.takeIf { it.isNotBlank() }
        if (siteCredential != null && credentialStore != null) {
            val value = credentialStore.resolve(CredentialRef(siteCredential))
            if (value != null) {
                try {
                    val plain = String(value)
                    if (plain.contains(':')) {
                        // Gate fix 2026-11-28: java.util.Base64, not
                        // android.util.Base64 — the engine's unit tests
                        // run on the JVM (isReturnDefaultValues=false),
                        // where the Android stub throws "not mocked".
                        // The standard encoder never line-wraps, which
                        // is exactly Base64.NO_WRAP.
                        val encoded = java.util.Base64.getEncoder()
                            .encodeToString(plain.toByteArray(Charsets.UTF_8))
                        headers["Authorization"] = "Basic $encoded"
                    }
                } finally {
                    value.fill('\u0000')
                }
            }
        }
        return headers
    }

    /** The host of [url], or null when unparseable. */
    fun hostOf(url: String): String? = SiteRuleEvaluator.hostOf(url)

    /**
     * Header names that never travel in the stored page-header map
     * (spec 025 §9.1, gap fix 2026-12-03, Gap 2): a credential
     * value must never be stored in Room — the session cookie goes
     * through the credential store (`cookieRef`) and site auth
     * through the site rule, never through `additionalHeadersJson`.
     */
    val SENSITIVE_HEADER_NAMES: Set<String> = setOf(
        "cookie", "cookie2", "authorization", "proxy-authorization",
    )

    /**
     * Encodes the page's request headers as the row's
     * `additionalHeadersJson` (a flat JSON object, insertion order
     * kept). Own minimal codec — no `org.json` on the engine's JVM
     * unit tests. Keys/values are JSON string-escaped; a blank name
     * or value is dropped, never stored.
     */
    fun encodeAdditionalHeaders(headers: Map<String, String>): String? {
        val clean = headers.entries
            .filter { it.key.isNotBlank() && it.value.isNotBlank() }
        if (clean.isEmpty()) return null
        return buildString {
            append('{')
            clean.forEachIndexed { index, (name, value) ->
                if (index > 0) append(',')
                append(jsonString(name))
                append(':')
                append(jsonString(value))
            }
            append('}')
        }
    }

    /**
     * Decodes the row's `additionalHeadersJson` back to a map.
     * Null / blank / malformed input decodes to empty — a corrupt
     * header blob never breaks a request (the canonical headers
     * still apply). Duplicate names keep the last value.
     */
    fun decodeAdditionalHeaders(json: String?): Map<String, String> {
        val raw = json?.trim().orEmpty()
        if (raw.isEmpty() || raw == "null") return emptyMap()
        if (!raw.startsWith("{") || !raw.endsWith("}")) return emptyMap()
        val body = raw.substring(1, raw.length - 1)
        if (body.isBlank()) return emptyMap()
        val out = LinkedHashMap<String, String>()
        var i = 0
        fun readString(): String? {
            while (i < body.length && body[i].isWhitespace()) i++
            if (i >= body.length || body[i] != '"') return null
            i++
            val sb = StringBuilder()
            while (i < body.length) {
                val ch = body[i++]
                when {
                    ch == '\\' && i < body.length -> {
                        when (val esc = body[i++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'u' -> {
                                if (i + 4 <= body.length) {
                                    sb.append(body.substring(i, i + 4).toIntOrNull(16)?.toChar() ?: '?')
                                    i += 4
                                }
                            }
                            else -> sb.append(esc)
                        }
                    }
                    ch == '"' -> return sb.toString()
                    else -> sb.append(ch)
                }
            }
            return null
        }
        while (i < body.length) {
            val name = readString() ?: break
            while (i < body.length && body[i].isWhitespace()) i++
            if (i >= body.length || body[i] != ':') break
            i++
            val value = readString() ?: break
            out[name] = value
            while (i < body.length && body[i].isWhitespace()) i++
            if (i < body.length && body[i] == ',') i++
        }
        return out
    }

    /** JSON-encodes one string (quotes + backslashes + controls). */
    private fun jsonString(value: String): String {
        val out = StringBuilder("\"")
        for (ch in value) {
            when (ch) {
                '"' -> out.append("\\\"")
                '\\' -> out.append("\\\\")
                '\n' -> out.append("\\n")
                '\r' -> out.append("\\r")
                '\t' -> out.append("\\t")
                '\b' -> out.append("\\b")
                '\u000C' -> out.append("\\f")
                else -> if (ch.code < 0x20) out.append("\\u%04x".format(ch.code)) else out.append(ch)
            }
        }
        return out.append('"').toString()
    }
}
