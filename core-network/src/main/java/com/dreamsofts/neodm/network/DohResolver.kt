package com.dreamsofts.neodm.network

import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * DNS-over-HTTPS resolver (Phase 3.14, T105, FR-3.14-12).
 *
 * An OkHttp [Dns] that answers from a DoH endpoint (DNS JSON API,
 * `GET {endpoint}?name={host}&type=A`) when DoH is enabled, and
 * delegates to [Dns.SYSTEM] otherwise. The JSON API — not the RFC 8484
 * wire format — is the deliberate choice: it is testable against a
 * local HTTP server with no DNS message codec, and the production
 * endpoints (Cloudflare `https://cloudflare-dns.com/dns-query`,
 * Google `https://dns.google/resolve`) both speak it.
 *
 * Safety rules:
 * - The DoH queries themselves use a dedicated client pinned to
 *   [Dns.SYSTEM] — the resolver never resolves its own endpoint
 *   through itself (no recursion).
 * - A DoH failure, an empty answer, or a lookup that takes too long
 *   falls back to [Dns.SYSTEM] — DoH never breaks a download the
 *   system resolver could serve.
 * - Answers are cached for their TTL (bounded to 100 entries); a
 *   cached answer never outlives its TTL.
 * - Only A records are queried: the download client is IPv4-first
 *   and the system fallback covers IPv6-only hosts.
 * - The endpoint is read live per lookup from [settingsSource], so a
 *   Settings change applies without rebuilding the OkHttp clients
 *   (they are @Singletons built once).
 */
class DohResolver(
    private val httpClient: OkHttpClient,
    private val settingsSource: DohSettingsSource,
) : Dns {

    /** The live DoH configuration, read per lookup. */
    data class DohSettings(val enabled: Boolean, val endpoint: String?)

    /** Supplies the current DoH configuration (null = DoH off). */
    fun interface DohSettingsSource {
        fun current(): DohSettings?
    }

    private data class Cached(val addresses: List<InetAddress>, val expiresAtMs: Long)

    private val cache = ConcurrentHashMap<String, Cached>()

    override fun lookup(hostname: String): List<InetAddress> {
        val settings = try {
            settingsSource.current()
        } catch (_: Exception) {
            null
        }
        val endpoint = settings?.endpoint?.trim()?.takeIf { it.isNotEmpty() }
        if (settings?.enabled != true || endpoint == null) {
            return Dns.SYSTEM.lookup(hostname)
        }
        val now = System.currentTimeMillis()
        cache[hostname]?.let { cached ->
            if (now < cached.expiresAtMs) return cached.addresses
            cache.remove(hostname)
        }
        val doh = runCatching { lookupViaDoh(hostname, endpoint) }.getOrNull()
        if (doh != null) {
            if (cache.size < MAX_CACHE_ENTRIES) {
                cache[hostname] = Cached(doh.addresses, now + doh.ttlMs)
            }
            return doh.addresses
        }
        return Dns.SYSTEM.lookup(hostname)
    }

    // Lane-4B fix 2026-11-28 ~02:00 PKT: was `private`, but the `internal`
    // parseAnswer below returns it — an internal function cannot expose
    // a private-in-class type (EXPOSED_FUNCTION_RETURN_TYPE). `internal`
    // keeps it module-private while letting tests call parseAnswer.
    internal data class DohAnswer(val addresses: List<InetAddress>, val ttlMs: Long)

    private fun lookupViaDoh(hostname: String, endpoint: String): DohAnswer {
        val url = "$endpoint?name=${hostname}&type=A"
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/dns-json")
            .build()
        val body = httpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw UnknownHostException("DoH endpoint HTTP ${response.code}")
            response.body?.string() ?: throw UnknownHostException("DoH empty body")
        }
        return parseAnswer(hostname, body)
    }

    /**
     * Parses the DNS JSON answer. Only `type: 1` (A) answers are kept;
     * the TTL is the smallest answer TTL (clamped 60 s – 1 h). The
     * parse is a small hand-rolled scan, not a JSON library — the
     * response shape is fixed (`{"Status":0,"Answer":[{"type":1,
     * "TTL":300,"data":"1.2.3.4"}]}`) and core-network carries no JSON
     * dependency. A malformed body throws and the caller falls back
     * to the system resolver.
     */
    internal fun parseAnswer(hostname: String, json: String): DohAnswer {
        if (!json.contains("\"Status\":0") && !json.contains("\"Status\": 0")) {
            throw UnknownHostException("DoH error status")
        }
        val answerRegex = Regex("""\{\s*"name"\s*:\s*"[^"]*"\s*,\s*"type"\s*:\s*(\d+)\s*,\s*"TTL"\s*:\s*(\d+)\s*,\s*"data"\s*:\s*"([^"]+)"\s*\}""")
        val addresses = mutableListOf<InetAddress>()
        var minTtlSeconds = Long.MAX_VALUE
        for (match in answerRegex.findAll(json)) {
            val type = match.groupValues[1].toIntOrNull() ?: continue
            if (type != 1) continue
            val ttl = match.groupValues[2].toLongOrNull() ?: continue
            val data = match.groupValues[3]
            val bytes = parseIpv4(data) ?: continue
            addresses.add(InetAddress.getByAddress(hostname, bytes))
            if (ttl < minTtlSeconds) minTtlSeconds = ttl
        }
        if (addresses.isEmpty()) throw UnknownHostException("DoH no A answer for $hostname")
        val ttlMs = minTtlSeconds
            .takeIf { it != Long.MAX_VALUE }
            ?.coerceIn(60, 3_600)
            ?.times(1_000L)
            ?: 300_000L
        return DohAnswer(addresses, ttlMs)
    }

    private fun parseIpv4(text: String): ByteArray? {
        val parts = text.split('.')
        if (parts.size != 4) return null
        val bytes = ByteArray(4)
        for ((i, part) in parts.withIndex()) {
            val n = part.toIntOrNull() ?: return null
            if (n !in 0..255) return null
            bytes[i] = n.toByte()
        }
        return bytes
    }

    companion object {
        const val MAX_CACHE_ENTRIES: Int = 100
    }
}
