package com.dreamsofts.neodm.downloads

/**
 * Phase 3.1 (FR-3.1-01): the first URL in a piece of shared or
 * pasted text. Schemes are the same set the engine probes —
 * http/https/ftp/ftps (see `DownloadValidation.isValidUrl`).
 * Pure and JVM-testable; the add sheet and the share-intent path
 * share this one rule.
 */
object UrlExtractor {

    private val URL_PATTERN = Regex("""(https?|ftp|ftps)://[^\s<>"']+""")

    /**
     * Returns the first URL in [text], or null when there is none.
     * Trailing sentence punctuation (`.,;:!?`) is stripped, as is a
     * closing paren with no matching opener — so "see
     * https://example.com/file.zip." and "(https://example.com/a.zip)"
     * both yield the bare URL, while a balanced paren inside a real
     * URL (…/wiki/Download_(computing)) is kept.
     */
    fun extractFirstUrl(text: String): String? {
        val raw = URL_PATTERN.find(text)?.value ?: return null
        var url = raw.trimEnd('.', ',', ';', ':', '!', '?')
        var open = url.count { it == '(' }
        var close = url.count { it == ')' }
        while (url.endsWith(')') && close > open) {
            url = url.dropLast(1)
            close--
        }
        return url.ifEmpty { null }
    }
}
