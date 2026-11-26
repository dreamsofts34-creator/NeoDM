package com.dreamsofts.neodm.harness

/**
 * Per-run parameters (FR-019, data-model.md §5). Immutable after start.
 * Invalid values fail fast with [IllegalArgumentException] before any
 * listener binds.
 */
data class HarnessConfig(
    val host: String = "0.0.0.0",
    val httpPort: Int = 18080,
    val httpsPort: Int = 18443,
    val h2Port: Int = 18444,
    /** Served file size in bytes; default 10 MiB. */
    val fileSize: Long = 10L * 1024 * 1024,
    /**
     * Fault byte offset; defaults to 50% of [fileSize] when null. The drop,
     * reset, truncation, and mid-download-change faults fire at this
     * offset (FR-015) — never from timing.
     */
    val faultOffset: Long? = null,
    /** Bytes/second for the `slow` scenario; default 256 KiB/s. */
    val slowRate: Long = 256L * 1024,
    /** Max concurrent connections for `connection-limit`; default 2. */
    val connectionLimit: Int = 2,
    /** Seconds a signed URL stays valid; default 30. */
    val signedUrlTtl: Long = 30,
    /** `Retry-After` value (seconds) for 429/503; default 5. */
    val retryAfter: Long = 5,
    /** Reuse a developer-supplied keystore instead of generating one. */
    val keystorePath: String? = null,
    /** Where the exported test-certificate PEM is written. */
    val certOut: String = "harness-cert.pem",
) {
    /** Effective fault offset: the configured value, or 50% of [fileSize]. */
    val effectiveFaultOffset: Long get() = faultOffset ?: fileSize / 2

    /** Startup validation — fails fast, before any listener binds. */
    fun validate() {
        val ports = listOf("http" to httpPort, "https" to httpsPort, "h2" to h2Port)
        for ((name, port) in ports) {
            require(port in 0..65535) { "--$name-port must be 0-65535, got $port" }
        }
        val nonZero = ports.filter { it.second != 0 }
        require(nonZero.map { it.second }.toSet().size == nonZero.size) {
            "listener ports must be distinct among non-zero ports, got $ports"
        }
        require(fileSize > 0) { "--file-size must be > 0, got $fileSize" }
        val offset = effectiveFaultOffset
        require(offset in 0..fileSize) {
            "--fault-offset must be in [0, fileSize], got $offset for fileSize $fileSize"
        }
        require(slowRate > 0) { "--slow-rate must be > 0, got $slowRate" }
        require(connectionLimit >= 1) { "--connection-limit must be >= 1, got $connectionLimit" }
        require(signedUrlTtl > 0) { "--signed-url-ttl must be > 0, got $signedUrlTtl" }
        require(retryAfter >= 0) { "--retry-after must be >= 0, got $retryAfter" }
    }

    companion object {
        /** Parses `10485760`, `10MiB`, `256KiB`, `1GiB` (also `KB`/`MB`/`GB` decimal). */
        fun parseBytes(text: String): Long {
            val value = text.trim()
            require(value.isNotEmpty()) { "empty size value" }
            val (number, suffix) = splitNumberAndSuffix(value)
            val multiplier = when (suffix.uppercase()) {
                "" -> 1L
                "KIB" -> 1024L
                "MIB" -> 1024L * 1024
                "GIB" -> 1024L * 1024 * 1024
                "KB" -> 1000L
                "MB" -> 1000L * 1000
                "GB" -> 1000L * 1000 * 1000
                else -> throw IllegalArgumentException("unknown size suffix '$suffix' in '$text'")
            }
            return number * multiplier
        }

        /** Parses `256 KiB/s`, `262144`, `256KiB/s`. */
        fun parseRate(text: String): Long =
            parseBytes(text.trim().removeSuffix("/s").trim())

        /**
         * Parses a fault offset: `50%` (percent of [fileSize]), a byte
         * count (`5242880`), or a size (`5MiB`).
         */
        fun parseOffset(text: String, fileSize: Long): Long {
            val value = text.trim()
            if (value.endsWith("%")) {
                val percent = value.dropLast(1).trim().toLong()
                require(percent in 0..100) { "--fault-offset percent must be 0-100, got '$text'" }
                return fileSize * percent / 100
            }
            return parseBytes(value)
        }

        private fun splitNumberAndSuffix(value: String): Pair<Long, String> {
            val trimmed = value.trim()
            val split = trimmed.indexOfFirst { !it.isDigit() }
            if (split < 0) return trimmed.toLong() to ""
            return trimmed.substring(0, split).toLong() to trimmed.substring(split).trim()
        }
    }
}
