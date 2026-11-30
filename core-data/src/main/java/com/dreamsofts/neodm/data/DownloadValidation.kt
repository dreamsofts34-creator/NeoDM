package com.dreamsofts.neodm.data

/**
 * Write-path validation for the Room v1 schema (data-model.md).
 * Pure Kotlin so it is unit-testable without a database: Room cannot run
 * in a JVM unit test (no Robolectric in this phase), so the validation
 * rules live here and the repository calls them on every write, while
 * [DataTest] asserts the rules directly and the generated schema JSON
 * proves the tables/columns/indices exist.
 */
object DownloadValidation {

    /**
     * Expected-hash algorithms by length (Phase 2.7, FR-703): 32 hex =
     * MD5, 40 hex = SHA-1, 64 hex = SHA-256. Lowercase hex only — an
     * uppercase hash is malformed, never silently lower-cased (DataTest
     * pins the rejection). The algorithm is decided by length alone, so
     * callers never guess: [algorithmFor] is the single definition, used
     * by the enqueue check ([EngineImpl]) and the repository write path
     * ([validate]) alike — a hash accepted at enqueue is accepted by the
     * repository, and a hash the repository rejects never reaches
     * verification.
     */
    fun algorithmFor(expectedHash: String): String? = when (expectedHash.length) {
        32 -> if (HEX32.matches(expectedHash)) "MD5" else null
        40 -> if (HEX40.matches(expectedHash)) "SHA-1" else null
        64 -> if (HEX64.matches(expectedHash)) "SHA-256" else null
        else -> null
    }

    /** True when [hash] is a well-formed expected hash (any algorithm). */
    fun isValidExpectedHash(hash: String): Boolean = algorithmFor(hash) != null

    /**
     * Phase 3.1 (FR-3.1-01, T006/Q3): URL validation for the add sheet —
     * the same rule the engine's enqueue path enforces, so a URL the
     * sheet accepts is a URL the engine accepts. Returns `null` when
     * the URL is valid, else the reason (plain text, shown inline).
     * Schemes are exactly the engine's transports (http/https/ftp/ftps);
     * a missing scheme or host is malformed. `java.net.URI` parses the
     * scheme — `java.net.URL` rejects `ftps` (unknown protocol).
     */
    fun isValidUrl(url: String): String? {
        if (url.isBlank()) return "empty URL"
        val parsed = try {
            java.net.URI(url.trim())
        } catch (_: Exception) {
            return "malformed URL"
        }
        val scheme = parsed.scheme?.lowercase() ?: return "malformed URL"
        if (scheme !in setOf("http", "https", "ftp", "ftps")) {
            return "unsupported scheme '$scheme'"
        }
        if (parsed.host.isNullOrBlank()) return "missing host"
        return null
    }

    private val HEX32 = Regex("^[0-9a-f]{32}$")
    private val HEX40 = Regex("^[0-9a-f]{40}$")
    private val HEX64 = Regex("^[0-9a-f]{64}$")

    /**
     * Throws [IllegalArgumentException] on the first violated rule:
     * `totalBytes >= 0` when non-null; `expectedHash` is a 32/40/64-char
     * lowercase hex (MD5/SHA-1/SHA-256) when non-null; `fileName`
     * non-empty with no `/` or `\`; `downloadedBytes <= totalBytes` when
     * the total is known.
     */
    fun validate(entity: DownloadEntity) {
        val total = entity.totalBytes
        require(total == null || total >= 0) {
            "totalBytes must be >= 0 when known, was $total"
        }
        val hash = entity.expectedHash
        require(hash == null || isValidExpectedHash(hash)) {
            "expectedHash must be 32/40/64-char lowercase hex (MD5/SHA-1/SHA-256)"
        }
        require(entity.fileName.isNotEmpty()) { "fileName must not be empty" }
        require('/' !in entity.fileName && '\\' !in entity.fileName) {
            "fileName must not contain path separators"
        }
        require(total == null || entity.downloadedBytes <= total) {
            "downloadedBytes (${entity.downloadedBytes}) exceeds totalBytes ($total)"
        }
        require((entity.proxyHost == null) == (entity.proxyPort == null)) {
            "proxyHost and proxyPort must both be set or both null"
        }
    }

    /** Validates a segment row: offsets are sane, progress never exceeds the range. */
    fun validate(segment: SegmentEntity) {
        require(segment.startByte >= 0) { "startByte must be >= 0" }
        val end = segment.endByte
        require(end == null || end >= segment.startByte) {
            "endByte ($end) must be >= startByte (${segment.startByte})"
        }
        require(segment.downloadedBytes >= 0) { "downloadedBytes must be >= 0" }
        if (end != null) {
            val length = end - segment.startByte + 1
            require(segment.downloadedBytes <= length) {
                "segment downloadedBytes (${segment.downloadedBytes}) exceeds segment length ($length)"
            }
        }
    }
}
