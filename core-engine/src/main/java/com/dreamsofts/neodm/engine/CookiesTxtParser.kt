package com.dreamsofts.neodm.engine

/**
 * Netscape `cookies.txt` parser (Phase 3.14, T096, FR-3.14-06).
 *
 * Pure: parses the tab-separated Netscape format (the format browsers
 * export) into name/value pairs. One bad line never kills the import:
 * it is reported with its line number and the rest still imports.
 *
 * Format per line (tab-separated):
 * `domain  flag  path  secure  expires  name  value`
 * Lines starting with `#` are comments (the `#HttpOnly_` prefix marks
 * an HttpOnly cookie — the prefix is stripped, the cookie imports).
 */
object CookiesTxtParser {

    /** One imported cookie. */
    data class Cookie(val name: String, val value: String, val domain: String)

    /** One unparseable line, with its 1-based line number. */
    data class BadLine(val lineNumber: Int, val line: String, val reason: String)

    /** The parse result: imported cookies + bad lines (never empty on success). */
    data class ParseResult(val cookies: List<Cookie>, val badLines: List<BadLine>)

    /** Parses [text] (the whole file). Never throws. */
    fun parse(text: String): ParseResult {
        val cookies = mutableListOf<Cookie>()
        val bad = mutableListOf<BadLine>()
        for ((index, rawLine) in text.lineSequence().withIndex()) {
            val lineNumber = index + 1
            val line = rawLine.trimEnd()
            if (line.isBlank()) continue
            if (line.startsWith("#") && !line.startsWith("#HttpOnly_")) continue
            val body = line.removePrefix("#HttpOnly_")
            val parts = body.split('\t')
            if (parts.size < 7) {
                bad.add(BadLine(lineNumber, line, "expected 7 tab-separated fields, got ${parts.size}"))
                continue
            }
            val domain = parts[0].trim()
            val name = parts[5].trim()
            val value = parts[6].trim()
            if (domain.isEmpty() || name.isEmpty()) {
                bad.add(BadLine(lineNumber, line, "empty domain or cookie name"))
                continue
            }
            cookies.add(Cookie(name = name, value = value, domain = domain))
        }
        return ParseResult(cookies, bad)
    }

    /** Renders [cookies] as one `Cookie` request header value. */
    fun toHeaderValue(cookies: List<Cookie>): String =
        cookies.joinToString("; ") { "${it.name}=${it.value}" }
}
