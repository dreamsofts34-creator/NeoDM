package com.dreamsofts.neodm.network

/**
 * File-name sanitizer (research Decision 6, FR-006). Pure Kotlin with no
 * storage access: strips `/`, `\`, NUL + all control chars (U+0000–U+001F,
 * U+007F), `: * ? " < > |`, leading dots, trailing spaces/dots, and
 * Windows reserved stems (`CON PRN AUX NUL COM1–9 LPT1–9`,
 * case-insensitive — the file may later be shared to Windows). Empty
 * result → `download` (+ extension). Length cap **255 UTF-8 bytes**,
 * truncating the *base* name while preserving the extension (truncate on
 * a UTF-8 boundary, never split a code point).
 *
 * Collision resolution is NOT this class's job: the Publisher owns
 * collisions at publish time (`name (1).ext`) — this class ships no
 * collision helper. A server-supplied name is never used directly as a path.
 */
object FileNameSanitizer {

    private const val MAX_UTF8_BYTES = 255

    private val RESERVED_STEMS = setOf(
        "CON", "PRN", "AUX", "NUL",
        "COM1", "COM2", "COM3", "COM4", "COM5", "COM6", "COM7", "COM8", "COM9",
        "LPT1", "LPT2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8", "LPT9",
    )

    private val ILLEGAL = setOf('/', '\\', ':', '*', '?', '"', '<', '>', '|')

    /** Sanitizes [raw] (which may be a traversal/absolute path) into a safe file name. */
    fun sanitize(raw: String, fallbackExtension: String? = null): String {
        // A traversal or absolute path collapses to its leaf name
        // ("../etc/file.bin" → "file.bin"); any other name keeps its text
        // with separators replaced by '_' ("a/b\c.txt" → "a_b_c.txt").
        // A drive-letter prefix ("a:...") is NOT a path here — it stays in
        // replace mode, so ':' still becomes '_'.
        val isPathLike = raw.startsWith('/') || raw.startsWith('\\') ||
            raw.split('/', '\\').any { it == ".." }
        val leaf = if (isPathLike) {
            raw.substringAfterLast('/').substringAfterLast('\\')
        } else {
            raw.replace('/', '_').replace('\\', '_')
        }
        var name = leaf
        val sb = StringBuilder(name.length)
        for (ch in name) {
            when {
                ch.code <= 0x1F || ch.code == 0x7F -> Unit // control chars dropped
                ch in ILLEGAL -> sb.append('_')
                else -> sb.append(ch)
            }
        }
        name = sb.toString()
            .trim()
            .trimStart('.')
            .trimEnd(' ', '.')
        if (name.isEmpty()) {
            name = "download" + (fallbackExtension?.let { ".$it" } ?: "")
            return name
        }
        val (base, ext) = splitExtension(name)
        var cleanBase = base
        if (cleanBase.uppercase() in RESERVED_STEMS) cleanBase = "_$cleanBase"
        val cleanExt = ext.filter { it.code > 0x1F && it.code != 0x7F && it !in ILLEGAL }
        name = if (cleanExt.isEmpty()) cleanBase else "$cleanBase.$cleanExt"
        return truncateUtf8(name, cleanExt)
    }

    private fun splitExtension(name: String): Pair<String, String> {
        val dot = name.lastIndexOf('.')
        if (dot <= 0) return name to ""
        return name.substring(0, dot) to name.substring(dot + 1)
    }

    /**
     * Caps [name] at 255 UTF-8 bytes, truncating the base while preserving
     * the extension, never splitting a UTF-8 code point.
     */
    private fun truncateUtf8(name: String, ext: String): String {
        val bytes = name.toByteArray(Charsets.UTF_8)
        if (bytes.size <= MAX_UTF8_BYTES) return name
        val suffix = if (ext.isEmpty()) "" else ".$ext"
        val suffixBytes = suffix.toByteArray(Charsets.UTF_8).size
        val baseBudget = (MAX_UTF8_BYTES - suffixBytes).coerceAtLeast(1)
        val (base, _) = splitExtension(name)
        val baseBytes = base.toByteArray(Charsets.UTF_8)
        // Walk back from the budget to a UTF-8 lead byte (never split a point).
        var cut = baseBudget.coerceAtMost(baseBytes.size)
        while (cut > 0 && baseBytes[cut - 1].toInt() and 0xC0 == 0x80) cut--
        // If we backed onto a lead byte of a multi-byte sequence, check the
        // sequence fits; otherwise drop the partial sequence.
        val truncated = String(baseBytes.copyOfRange(0, cut), Charsets.UTF_8)
            .replace("\uFFFD", "")
            .trimEnd(' ', '.')
            .ifEmpty { "download" }
        return truncated + suffix
    }
}
