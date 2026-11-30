package com.dreamsofts.neodm.network

/**
 * RFC 5987 `Content-Disposition` parser (research Decision 5, FR-005).
 * Pure Kotlin, no Android: prefer `filename*=` — `charset'lang'percent-encoded`
 * (percent-escapes decoded with the named charset, UTF-8 default; unknown
 * charset → fall back to `filename=`); then quoted/unquoted `filename=`.
 * Returns null when no usable name is present — the caller falls back to
 * the URL's last path segment, then `download`.
 */
object ContentDisposition {

    /**
     * Parses a `Content-Disposition` header value and returns the file name,
     * or null when the header carries no usable name.
     */
    fun parseFileName(header: String?): String? {
        if (header.isNullOrBlank()) return null
        // filename*= first (RFC 5987): charset'lang'percent-encoded
        val extended = parseExtended(header)
        if (extended != null) return extended
        return parsePlain(header)
    }

    private fun parseExtended(header: String): String? {
        // filename*=UTF-8''%E2%82%AC%20rates.pdf — value may be quoted.
        val match = Regex(
            """filename\*\s*=\s*"?([^";\s]+)"?""",
            RegexOption.IGNORE_CASE,
        ).find(header) ?: return null
        val raw = match.groupValues[1]
        val firstQuote = raw.indexOf('\'')
        val secondQuote = if (firstQuote >= 0) raw.indexOf('\'', firstQuote + 1) else -1
        if (firstQuote < 0 || secondQuote < 0) return null
        val charsetName = raw.substring(0, firstQuote).ifEmpty { "UTF-8" }
        val encoded = raw.substring(secondQuote + 1)
        if (encoded.isEmpty()) return null
        val charset = try {
            charset(charsetName)
        } catch (_: Exception) {
            return null // Unknown charset → fall back to filename=.
        }
        return try {
            percentDecode(encoded, charset)?.takeIf { it.isNotEmpty() }
        } catch (_: Exception) {
            null
        }
    }

    private fun parsePlain(header: String): String? {
        // filename="name.ext" or filename=name.ext — first match wins.
        val quoted = Regex(
            """filename\s*=\s*"((?:[^"\\]|\\.)*)"""",
            RegexOption.IGNORE_CASE,
        ).find(header)
        if (quoted != null) {
            return quoted.groupValues[1]
                .replace("\\\"", "\"")
                .replace("\\\\", "\\")
                .takeIf { it.isNotEmpty() }
        }
        val bare = Regex(
            """filename\s*=\s*([^";\s]+)""",
            RegexOption.IGNORE_CASE,
        ).find(header)
        return bare?.groupValues?.get(1)?.takeIf { it.isNotEmpty() }
    }

    /** Percent-decodes [encoded] with [charset]; malformed escapes are kept literally. */
    private fun percentDecode(encoded: String, charset: java.nio.charset.Charset): String? {
        val bytes = ArrayList<Byte>(encoded.length)
        var i = 0
        while (i < encoded.length) {
            val c = encoded[i]
            if (c == '%' && i + 2 < encoded.length) {
                val hex = encoded.substring(i + 1, i + 3)
                val byte = hex.toIntOrNull(16)
                if (byte == null) {
                    // Malformed escape: keep the '%' literally.
                    bytes.add('%'.code.toByte())
                    i += 1
                } else {
                    bytes.add(byte.toByte())
                    i += 3
                }
            } else {
                // RFC 5987 attr-char: plain ASCII bytes pass through.
                if (c.code > 127) return null
                bytes.add(c.code.toByte())
                i += 1
            }
        }
        val array = ByteArray(bytes.size) { bytes[it] }
        return try {
            String(array, charset)
        } catch (_: Exception) {
            null
        }
    }
}
