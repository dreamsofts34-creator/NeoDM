package com.dreamsofts.neodm.engine

import com.dreamsofts.neodm.data.CategoryEntity
import com.dreamsofts.neodm.network.ContentDisposition
import java.net.URLDecoder

/**
 * Phase 6.2 (T024, FR-621–FR-624, contract §3): the pure suggestion
 * engine. Rules-based only — no model, no network beyond the probe,
 * no I/O, no Room. A pure function of (URL, Content-Disposition, page
 * title?, MIME, extension, domain) → [Suggestion]; the add dialog
 * shows it, the user edits or ignores it, nothing is auto-applied
 * (FR-625, contract §3.3).
 *
 * Name derivation (FR-623): Content-Disposition → URL → page title,
 * never invented. The probe's already-resolved file name ([rawName])
 * wins over re-deriving from the URL — the probe parsed the header
 * already, so the engine cleans that name instead of redoing the
 * parse. When [rawName] is null the engine derives the name itself
 * (CD via [ContentDisposition], then the URL's last path segment,
 * then the title).
 *
 * Cleaning: site spam suffixes are stripped from the end of the name
 * only (contract §3.1) — bracketed `[Official Video]` / `[www.site]`
 * groups anywhere, and release-tag dot-tokens (`1080p`, `x264`,
 * `WEB-DL`, `-WatchOnlineFree`, …) after the title. `S01E02`, years,
 * versions and numbers are recognised and preserved, never mangled
 * (FR-622). A bare domain / id-only URL keeps its segment as the name
 * and withholds the category — no title is ever invented.
 *
 * Category (FR-624, contract §3.2): extension first (mirroring
 * `CategoryResolver`'s rule — the engine cannot depend on
 * `:feature-downloads`, so the rule is duplicated here and pinned by
 * the T022 test), then MIME, then nothing — a name with no extension
 * and no mappable MIME withholds the category (FR-627).
 * There is deliberately NO name-hint override: a `.zip` is
 * Compressed even when its name says "Album" (the category comes
 * from extension/MIME/domain only, per the contract — see the
 * `filename-test-set.md` correction note, Chunk 3).
 *
 * The one-line [Suggestion.reason] names the salient transformation
 * ("removed site suffix", "episode pattern kept", "year kept", …) so
 * the dialog can show it (FR-605, T026).
 */
data class Suggestion(
    val suggestedName: String?,
    val suggestedFolder: String?,
    val suggestedCategory: CategoryEntity?,
    val reason: String,
)

object SuggestionEngine {

    private val yearRegex = Regex("^(19|20)\\d\\d$")
    private val seasonEpisodeRegex = Regex("^[Ss]\\d+[Ee]\\d+$")
    private val episodeNumberRegex = Regex("^[Ee]\\d+$")
    private val seasonOnlyRegex = Regex("^[Ss]\\d+$")
    private val episodeWordRegex = Regex("^(?i)(episode|ep|lecture)$")
    private val versionRegex = Regex("^[Vv]\\d+$")
    private val bareNumberRegex = Regex("^\\d+$")
    private val pureWordRegex = Regex("^[A-Za-z]+$")
    private val compoundExtensions = listOf("tar.gz", "tar.bz2", "tar.xz")

    /**
     * Release-tag dot-tokens, dropped after the title (case-insensitive).
     * Resolutions, codecs, sources, audio, quality and site/platform
     * words — the tokens a release name carries after its title.
     */
    private val releaseTags = setOf(
        "480p", "720p", "1080p", "2160p", "4k", "8k",
        "x264", "x265", "h264", "h265", "h_264", "h_265", "hevc", "avc", "xvid", "divx",
        "web-dl", "webdl", "webrip", "blu-ray", "bluray", "brrip", "hdrip", "dvdrip", "hdtv",
        "amzn", "nf", "hbo", "atmos", "dts", "truehd", "aac", "ac3", "flac",
        "remastered", "remux", "proper", "repack", "subbed", "dubbed", "draft",
        "imax", "hdr", "dolby", "extended", "unrated",
        "watchonlinefree", "downloadhub", "freehd", "psa", "tiktok", "youtube",
    )
    private val releaseTagRegexes = listOf(
        Regex("^\\d+x\\d+$"), // 3840x2160
        Regex("^\\d+bit$"), // 10bit
        Regex("^\\d+khz$"), // 96kHz
        Regex("^ddp\\d+(_\\d+)?$"), // DDP5_1 (dotted DDP5.1 protected before the split)
        Regex("^dd\\d+(_\\d+)?$"),
    )

    /** Bracket-group contents that are site spam, not part of the title. */
    private val bracketSpamRegexes = listOf(
        Regex("(?i)official\\s+(video|audio|music|lyric|lyrics)"),
        Regex("(?i)www\\."),
        Regex("\\.(com|net|org|io)\\b", RegexOption.IGNORE_CASE),
        Regex("(?i)^(tiktok|youtube|instagram|facebook|twitter|x)$"),
    )

    /** MIME → category name, used only when the name has no extension. */
    private val mimeCategories = mapOf(
        "video/" to "Video",
        "audio/" to "Music",
        "application/pdf" to "Documents",
        "text/" to "Documents",
        "application/epub+zip" to "Documents",
        "application/msword" to "Documents",
        "application/vnd.openxmlformats-officedocument." to "Documents",
        "application/vnd.android.package-archive" to "Programs",
        "application/x-msdownload" to "Programs",
        "application/zip" to "Compressed",
        "application/x-tar" to "Compressed",
        "application/gzip" to "Compressed",
        "application/x-7z-compressed" to "Compressed",
        "application/x-rar-compressed" to "Compressed",
    )

    fun suggest(
        url: String,
        contentDisposition: String?,
        pageTitle: String?,
        mimeType: String?,
        categories: List<CategoryEntity>,
        rawName: String? = null,
    ): Suggestion {
        val derived = deriveName(url, contentDisposition, pageTitle, rawName)
        val cleaned = derived?.let { cleanName(it.text) }
        val name = cleaned?.text
        val category = categoryFor(name, derived?.isBareHost == true, mimeType, categories)
        val reason = reasonFor(derived, cleaned)
        return Suggestion(
            suggestedName = name,
            suggestedFolder = category?.targetFolder,
            suggestedCategory = category,
            reason = reason,
        )
    }

    private data class DerivedName(val text: String, val isBareHost: Boolean, val source: Source) {
        enum class Source { RAW_NAME, CONTENT_DISPOSITION, RFC_5987, URL, TITLE }
    }

    private fun deriveName(
        url: String,
        contentDisposition: String?,
        pageTitle: String?,
        rawName: String?,
    ): DerivedName? {
        if (!rawName.isNullOrBlank()) return DerivedName(rawName.trim(), false, DerivedName.Source.RAW_NAME)
        if (contentDisposition != null) {
            ContentDisposition.parseFileName(contentDisposition)?.let { name ->
                val source = if (contentDisposition.contains("filename*=")) DerivedName.Source.RFC_5987
                else DerivedName.Source.CONTENT_DISPOSITION
                return DerivedName(name.trim(), false, source)
            }
        }
        urlSegment(url)?.let { segment ->
            return DerivedName(segment, false, DerivedName.Source.URL)
        }
        // The title beats the host: a bare domain is not a file name —
        // it is the last resort, only when no title is available
        // (portal diagnostic 2b: "https://example.com/" + title
        // "Some Page" returned the host instead of the title).
        if (!pageTitle.isNullOrBlank()) return DerivedName(pageTitle.trim(), false, DerivedName.Source.TITLE)
        urlHost(url)?.let { host ->
            return DerivedName(host, true, DerivedName.Source.URL)
        }
        return null
    }

    /** Last path segment, percent-decoded; null when the path has none. */
    private fun urlSegment(url: String): String? {
        val path = try {
            java.net.URI(url).rawPath
        } catch (_: Exception) {
            url.substringBefore('#').substringBefore('?')
                .substringAfter("://", "").substringAfter('/', "")
        } ?: return null
        val segment = path.trim('/').substringAfterLast('/')
        // NOTE: no missingDelimiterValue — `substringAfterLast('/', "")`
        // returns "" when the path is a single segment ("get", "file.mkv"),
        // which dropped every single-segment URL to the host fallback
        // (portal diagnostic 2b: 15 set rows + 2 unit legs failed on it).
        if (segment.isBlank()) return null
        return runCatching {
            URLDecoder.decode(segment.replace("+", "%2B"), "UTF-8")
        }.getOrNull()?.trim()?.takeUnless { it.isBlank() }
    }

    private fun urlHost(url: String): String? = try {
        java.net.URI(url).host?.takeUnless { it.isBlank() }
    } catch (_: Exception) {
        null
    }

    /** Splits "name.tar.gz" / "name.mp4" into (stem, extension incl. dot or ""). */
    private fun splitExtension(name: String): Pair<String, String> {
        val lower = name.lowercase()
        for (compound in compoundExtensions) {
            if (lower.endsWith(".$compound")) {
                return name.dropLast(compound.length + 1) to name.takeLast(compound.length + 1)
            }
        }
        val dot = name.lastIndexOf('.')
        if (dot <= 0) return name to ""
        return name.substring(0, dot) to name.substring(dot)
    }

    /** What the cleaning did — the dialog's one-line reason is read off this, never guessed. */
    private data class CleanedName(
        val text: String,
        val removedBrackets: Boolean,
        val droppedTags: Boolean,
        val convertedDots: Boolean,
        val keptYear: Boolean,
        val keptEpisode: Boolean,
        val keptVersion: Boolean,
    )

    private fun cleanName(rawName: String): CleanedName {
        val (stem, ext) = splitExtension(rawName)
        val (deBracketed, removedBrackets) = removeBracketSpam(stem)
        val cleaned = if (' ' in deBracketed) cleanSpacedStem(deBracketed) else cleanDottedStem(deBracketed)
        return CleanedName(
            text = (cleaned.text + ext).trim(),
            removedBrackets = removedBrackets,
            droppedTags = cleaned.droppedTags,
            convertedDots = cleaned.convertedDots,
            keptYear = cleaned.keptYear,
            keptEpisode = cleaned.keptEpisode,
            keptVersion = cleaned.keptVersion,
        )
    }

    /** Removes bracketed site-spam groups anywhere in the stem, then tidies separators. */
    private fun removeBracketSpam(stem: String): Pair<String, Boolean> {
        var removed = false
        val groupRegex = Regex("\\[[^\\]]*\\]|\\([^\\)]*\\)")
        var out = groupRegex.replace(stem) { match ->
            val inner = match.value.drop(1).dropLast(1)
            if (bracketSpamRegexes.any { it.containsMatchIn(inner) }) {
                removed = true
                ""
            } else {
                match.value
            }
        }
        // Collapse the gaps a removal leaves ("A  -  B" → "A - B", "A  B" → "A B").
        out = out.replace(Regex("\\s+"), " ")
            .replace(Regex("\\s+-\\s+"), " - ")
            .replace(Regex("^\\s+-\\s+|\\s+-\\s+$"), "")
            .trim()
        return out to removed
    }

    /**
     * A stem that already reads like a human name (spaces, hyphens):
     * only the "Ep.123" micro-fix — a dot between a word and a number
     * takes a space ("Ep. 123"). Nothing else is touched.
     */
    private fun cleanSpacedStem(stem: String): CleanedName {
        val fixed = stem.replace(Regex("([A-Za-z])\\.(\\d)"), "$1. $2")
        return CleanedName(
            text = fixed,
            removedBrackets = false,
            droppedTags = false,
            convertedDots = fixed != stem,
            keptYear = false,
            keptEpisode = Regex("(?i)\\bEp\\. \\d+\\b").containsMatchIn(fixed),
            keptVersion = Regex("(?i)\\bv\\d+").containsMatchIn(fixed),
        )
    }

    /**
     * A dot-separated release-style stem: tokenise on '.', keep the
     * title / marker / subtitle, drop release tags. Runs only when the
     * stem looks release-style (a year, episode marker or release tag
     * is present, or the tokens are words) — a versioned slug such as
     * "Ubuntu-24.04.3-desktop-amd64" is left exactly as-is.
     */
    private fun cleanDottedStem(stem: String): CleanedName {
        // Protect dotted codec/audio patterns so the split keeps them whole.
        val protected = stem
            .replace(Regex("(?i)\\b(ddp\\d+)\\.(\\d+)\\b"), "$1_$2")
            .replace(Regex("(?i)\\b(h|x)\\.(264|265)\\b"), "$1_$2")
        val tokens = protected.split('.').filter { it.isNotEmpty() }
        if (tokens.size < 2) {
            return CleanedName(stem, false, false, false, false, false, false)
        }
        val shouldFire = tokens.any { isYear(it) || isEpisodeMarker(it) || episodeWordRegex.matches(it) || isReleaseTag(it) } ||
            tokens.all { pureWordRegex.matches(it) } ||
            (pureWordRegex.matches(tokens[0]) && tokens.drop(1).any { pureWordRegex.matches(it) })
        if (!shouldFire) {
            return CleanedName(stem, false, false, false, false, false, false)
        }
        val (text, droppedTags, keptYear, keptEpisode, keptVersion) = assemble(tokens)
        return CleanedName(
            text = text,
            removedBrackets = false,
            droppedTags = droppedTags,
            convertedDots = true,
            keptYear = keptYear,
            keptEpisode = keptEpisode,
            keptVersion = keptVersion,
        )
    }

    private fun isYear(token: String): Boolean = yearRegex.matches(token)

    private fun isEpisodeMarker(token: String): Boolean =
        seasonEpisodeRegex.matches(token) || episodeNumberRegex.matches(token) || seasonOnlyRegex.matches(token)

    private fun isReleaseTag(token: String): Boolean {
        val lower = token.lowercase()
        if (lower in releaseTags) return true
        if (releaseTagRegexes.any { it.matches(lower) }) return true
        // A hyphenated token is a tag only when EVERY part is a tag
        // ("x264-WatchOnlineFree", "WEB-DL", "24bit-96kHz"); a title
        // word with a hyphen ("Spider-Man") is kept whole.
        if ('-' in token) {
            val parts = token.split('-').filter { it.isNotEmpty() }
            if (parts.isNotEmpty() && parts.all { isReleaseTag(it) }) return true
        }
        return false
    }

    private sealed interface Marker {
        /** "S01E02" / "Episode 12" / "Lecture 07" — appended after the title. */
        data class Episode(val text: String) : Marker
        /** A year after the title — rendered "(YYYY)". */
        data class Year(val value: String) : Marker
        /** A leading year IS the title ("1984 - George Orwell"). */
        data class YearAsTitle(val value: String) : Marker
    }

    private fun assemble(tokens: List<String>): Assembled {
        val title = mutableListOf<String>()
        val subtitle = mutableListOf<String>()
        var marker: Marker? = null
        var droppedTags = false
        var i = 0
        while (i < tokens.size) {
            val token = tokens[i]
            when {
                marker == null && isYear(token) -> {
                    marker = if (title.isEmpty() && i == 0) Marker.YearAsTitle(token) else Marker.Year(token)
                    i++
                }
                marker == null && isEpisodeMarker(token) -> {
                    marker = Marker.Episode(token)
                    i++
                }
                marker == null && episodeWordRegex.matches(token) -> {
                    // "Episode 12" / "Lecture 07": the number that
                    // follows is the marker; anything else leaves the
                    // word in the title ("Ep.123" never reaches here —
                    // it carries a space, so it takes the spaced path).
                    val next = tokens.getOrNull(i + 1)
                    if (next != null && bareNumberRegex.matches(next)) {
                        val word = if (token.equals("Ep", ignoreCase = true)) "Ep." else token
                        marker = Marker.Episode("$word $next")
                        i += 2
                    } else {
                        title += token
                        i++
                    }
                }
                marker == null && isReleaseTag(token) -> {
                    // A tag ends the name: everything after it is a
                    // release tag too ("1080p.BluRay.x264-…").
                    droppedTags = true
                    break
                }
                marker == null && versionRegex.matches(token) -> {
                    title += token
                    i++
                }
                marker == null -> {
                    title += token
                    i++
                }
                isReleaseTag(token) -> {
                    droppedTags = true
                    break
                }
                else -> {
                    // After a marker, plain words are the subtitle
                    // ("The Beginning", "Quantum Mechanics"); numbers
                    // and versions after a marker are dropped.
                    if (pureWordRegex.matches(token)) subtitle += token
                    i++
                }
            }
        }
        val titleText = title.joinToString(" ")
        val base = when (val m = marker) {
            is Marker.Episode -> listOf(titleText, m.text).filter { it.isNotBlank() }.joinToString(" ")
            is Marker.Year -> listOf(titleText, "(${m.value})").filter { it.isNotBlank() }.joinToString(" ")
            is Marker.YearAsTitle -> m.value
            null -> titleText
        }
        val text = if (subtitle.isNotEmpty()) "$base - ${subtitle.joinToString(" ")}" else base
        return Assembled(
            text = text,
            droppedTags = droppedTags,
            keptYear = marker is Marker.Year || marker is Marker.YearAsTitle,
            keptEpisode = marker is Marker.Episode,
            keptVersion = title.any { versionRegex.matches(it) },
        )
    }

    private data class Assembled(
        val text: String,
        val droppedTags: Boolean,
        val keptYear: Boolean,
        val keptEpisode: Boolean,
        val keptVersion: Boolean,
    )

    private fun categoryFor(
        name: String?,
        isBareHost: Boolean,
        mimeType: String?,
        categories: List<CategoryEntity>,
    ): CategoryEntity? {
        if (name == null || categories.isEmpty()) return null
        if (!isBareHost && extensionOf(name) != null) {
            // Extension present (known or not): the app's own resolver
            // rule, General fallback included (SC-3.2.2).
            return resolveByExtension(name, categories)
        }
        if (!isBareHost) {
            mimeType?.let { mime ->
                val lower = mime.lowercase()
                val categoryName = mimeCategories.entries
                    .firstOrNull { (prefix, _) -> lower.startsWith(prefix) }?.value
                categoryName?.let { wanted ->
                    categories.find { it.name == wanted }?.let { return it }
                }
            }
        }
        // No extension and no mappable MIME (a bare host, an id-only
        // URL, "file"): withhold, never guess.
        return null
    }

    /**
     * Mirrors [CategoryResolver.resolve] (`:feature-downloads`):
     * extension match against each category's comma-separated list,
     * else General, else the first category. The engine cannot depend
     * on `:feature-downloads`, so the rule lives here too — keep the
     * two in sync; the T022 test pins this copy against the seeded
     * category list.
     */
    private fun resolveByExtension(name: String, categories: List<CategoryEntity>): CategoryEntity? {
        val ext = extensionOf(name)
        if (ext != null) {
            categories.firstOrNull { category ->
                category.extensions.split(',').any { it.trim().lowercase() == ext }
            }?.let { return it }
        }
        return categories.find { it.name == CategoryEntity.GENERAL_NAME }
            ?: categories.firstOrNull()
    }

    private fun extensionOf(fileName: String?): String? {
        if (fileName.isNullOrBlank()) return null
        val dot = fileName.lastIndexOf('.')
        if (dot <= 0 || dot == fileName.length - 1) return null
        return fileName.substring(dot + 1).lowercase()
    }

    private fun reasonFor(derived: DerivedName?, cleaned: CleanedName?): String {
        val source = derived?.source
        if (cleaned == null) return "no name found"
        return when (source) {
            DerivedName.Source.RFC_5987 -> "RFC 5987 filename wins"
            DerivedName.Source.CONTENT_DISPOSITION -> "Content-Disposition wins"
            DerivedName.Source.TITLE -> "page title used"
            DerivedName.Source.RAW_NAME, DerivedName.Source.URL, null -> {
                if (derived?.isBareHost == true) return "bare URL, no title invented"
                // The salient cleaning step, most specific first.
                when {
                    cleaned.keptYear -> "year kept"
                    cleaned.keptEpisode -> "episode pattern kept"
                    cleaned.keptVersion -> "version kept"
                    cleaned.droppedTags -> "removed site suffix"
                    cleaned.removedBrackets -> "removed bracketed suffix"
                    cleaned.convertedDots -> "dots to spaces, title kept"
                    else -> "nothing to clean"
                }
            }
        }
    }
}
