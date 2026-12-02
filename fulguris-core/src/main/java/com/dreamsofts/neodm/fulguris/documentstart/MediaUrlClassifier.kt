package com.dreamsofts.neodm.fulguris.documentstart

import java.net.URI

/**
 * The Cloudflare-challenge URL check (spec 025 Batch D, §3.1 —
 * 1DM's `isDDOSCheckQueryParam`, best-effort).
 *
 * The exact 1DM check is undecoded (FEATURE_MAP §28.2), so this
 * is the observable behaviour: a URL is a DDOS-check URL when it
 * carries a Cloudflare challenge marker. Challenge URLs bypass
 * the AJAX allow check (the challenge must be allowed to load or
 * the page can never pass it) and are excluded from media capture.
 * Do not chase the exact 1DM predicate — if a challenge URL is
 * missed, the only consequence is that the challenge request is
 * ad-block-checked like any other request.
 */
object DdosCheckUrls {

    /** Cloudflare challenge markers (path fragments / param prefixes). */
    private val MARKERS = listOf(
        "/cdn-cgi/challenge-platform/",
        "/cdn-cgi/l/chk_",
        "__cf_chl_",
        "/orchestrate/",
    )

    /**
     * True when [url] is a Cloudflare DDOS-challenge URL.
     * [pageUrl] is accepted for the 1DM signature shape (the check
     * is URL-only in this implementation).
     */
    fun isDdosCheckQueryParam(pageUrl: String, url: String): Boolean {
        val lower = url.lowercase()
        return MARKERS.any { lower.contains(it) }
    }
}

/**
 * The media/downloadable URL classifier (spec 025 Batch D, §6 —
 * 1DM's `i.oj7.m7041` / `m9179` / `m7092`, folded into one
 * classifier in our words).
 *
 * 1DM splits the decision into three functions (is a
 * downloadable/media URL; is a known media/downloadable type;
 * is a downloadable file). Batch D folds them into one table —
 * the observable behaviour is the same: fragments (`.ts`/`.m4s`)
 * are never listed individually, playlists become playlist
 * captures, and standalone media/downloadable files become
 * captured links. Batch F (the sniffer) owns the final
 * media-classification table and refines the stream/fragment
 * distinction when it has the playlist context.
 */
object MediaUrlClassifier {

    /** Video extensions (a captured link, not a fragment). */
    val VIDEO_EXTENSIONS: Set<String> = setOf(
        "mp4", "m4v", "mkv", "webm", "avi", "mov", "flv", "wmv",
        "mpg", "mpeg", "3gp", "3g2", "m2ts", "mts", "f4v", "rm",
        "rmvb", "asf", "vob", "ogv",
    )

    /** Audio extensions. */
    val AUDIO_EXTENSIONS: Set<String> = setOf(
        "mp3", "m4a", "aac", "ogg", "opus", "wav", "flac", "wma",
        "oga", "mka",
    )

    /** Archive extensions (a downloadable file). */
    val ARCHIVE_EXTENSIONS: Set<String> = setOf(
        "zip", "rar", "7z", "tar", "gz", "bz2", "xz",
    )

    /** Document extensions (a downloadable file). */
    val DOCUMENT_EXTENSIONS: Set<String> = setOf(
        "pdf", "epub", "doc", "docx", "xls", "xlsx", "ppt", "pptx",
    )

    /** Installer / image extensions (a downloadable file). */
    val INSTALLER_EXTENSIONS: Set<String> = setOf(
        "apk", "exe", "msi", "dmg", "iso", "img", "torrent",
    )

    /** Stream-fragment extensions — never listed individually. */
    val FRAGMENT_EXTENSIONS: Set<String> = setOf("ts", "m4s")

    /** Playlist extensions. */
    val PLAYLIST_EXTENSIONS: Set<String> = setOf("m3u8", "mpd")

    /** Playlist MIME types. */
    val PLAYLIST_MIMES: Set<String> = setOf(
        "application/x-mpegurl",
        "application/vnd.apple.mpegurl",
        "application/dash+xml",
        "application/vnd.ms-sstr+xml",
    )

    /** All extensions that make a URL a media/downloadable URL. */
    val DOWNLOADABLE_EXTENSIONS: Set<String> =
        VIDEO_EXTENSIONS + AUDIO_EXTENSIONS + ARCHIVE_EXTENSIONS +
            DOCUMENT_EXTENSIONS + INSTALLER_EXTENSIONS + PLAYLIST_EXTENSIONS

    /** The extension of a URL (query stripped, lowercased), or "". */
    fun extensionOf(url: String): String {
        val noQuery = url.substringBefore('?').substringBefore('#')
        val lastSlash = noQuery.lastIndexOf('/')
        val lastDot = noQuery.lastIndexOf('.')
        if (lastDot <= lastSlash) return ""
        return noQuery.substring(lastDot + 1).lowercase()
    }

    /** True when the URL is a playlist (`.m3u8`/`.mpd`). */
    fun isPlaylistUrl(url: String): Boolean = extensionOf(url) in PLAYLIST_EXTENSIONS

    /** True when the MIME is playlist-ish. */
    fun isPlaylistMime(mime: String): Boolean {
        val lower = mime.lowercase().substringBefore(';').trim()
        if (lower in PLAYLIST_MIMES) return true
        return lower.contains("mpegurl") || lower.contains("dash")
    }

    /** True when the filename is a stream fragment (`.ts`/`.m4s`). */
    fun isFragment(filename: String): Boolean = extensionOf(filename) in FRAGMENT_EXTENSIONS

    /**
     * True when the URL is a downloadable/media URL (1DM's
     * `m7041`): its extension is a media, archive, document,
     * installer, or playlist extension.
     */
    fun isDownloadableOrMediaUrl(url: String): Boolean =
        extensionOf(url) in DOWNLOADABLE_EXTENSIONS

    /**
     * True when the (filename, MIME) pair is a known media type
     * (1DM's `m9179`): a video/audio MIME, a playlist MIME, or a
     * media extension.
     */
    fun isKnownMediaType(filename: String, mime: String): Boolean {
        val lowerMime = mime.lowercase().substringBefore(';').trim()
        if (lowerMime.startsWith("video/") || lowerMime.startsWith("audio/")) return true
        if (isPlaylistMime(mime)) return true
        return extensionOf(filename) in (VIDEO_EXTENSIONS + AUDIO_EXTENSIONS)
    }

    /**
     * True when the (filename, MIME) pair is a downloadable file
     * (1DM's `m7092`): a known media type, or any downloadable
     * extension.
     */
    fun isDownloadableFile(filename: String, mime: String): Boolean {
        if (isKnownMediaType(filename, mime)) return true
        return extensionOf(filename) in DOWNLOADABLE_EXTENSIONS
    }

    /**
     * Derive a filename for a captured URL (1DM's `m7223`): the
     * `Content-Disposition` filename wins, else the URL's last
     * path segment, else "download" + the MIME's extension.
     */
    fun deriveFilename(url: String, contentDisposition: String?, mime: String?): String {
        contentDisposition?.let { cd ->
            val filenameStar = Regex("filename\\*=UTF-8''([^;]+)").find(cd)?.groupValues?.getOrNull(1)
            if (!filenameStar.isNullOrBlank()) return filenameStar.trim()
            val filename = Regex("filename=\"?([^\";]+)\"?").find(cd)?.groupValues?.getOrNull(1)
            if (!filename.isNullOrBlank()) return filename.trim()
        }
        val noQuery = url.substringBefore('?').substringBefore('#')
        val last = noQuery.substringAfterLast('/')
        if (last.isNotBlank()) return last
        val ext = when {
            mime == null -> ""
            mime.lowercase().contains("mpegurl") -> ".m3u8"
            mime.lowercase().contains("dash") -> ".mpd"
            mime.lowercase().startsWith("video/mp4") -> ".mp4"
            mime.lowercase().startsWith("audio/mpeg") -> ".mp3"
            else -> ""
        }
        return "download$ext"
    }

    /**
     * Parse a content length (1DM's step 7): the `Content-Length`
     * header wins; the fallback is the last segment of
     * `Content-Range` (`bytes 0-1023/2048` → 2048).
     */
    fun parseContentLength(contentLength: String?, contentRange: String?): Long? {
        contentLength?.trim()?.toLongOrNull()?.let { return it }
        contentRange?.let { range ->
            val total = range.substringAfterLast('/', "").trim()
            total.toLongOrNull()?.let { return it }
        }
        return null
    }

    /** True when the body parses as JSON and is under the small-JSON bound. */
    fun isSmallJson(body: String?): Boolean {
        if (body.isNullOrEmpty()) return false
        if (body.length > DocumentStartScripts.FETCH_BODY_MAX_BYTES) return false
        val trimmed = body.trimStart()
        if (!trimmed.startsWith("{") && !trimmed.startsWith("[")) return false
        return try {
            org.json.JSONTokener(body).nextValue()
            true
        } catch (_: Exception) {
            false
        }
    }

    /** The URLs embedded in a small JSON body (the §6.1 step 5 scan). */
    fun scanJsonForUrls(body: String): List<String> {
        val regex = Regex("""https?://[^\s"'\\<>]+""")
        return regex.findAll(body).map { it.value.trimEnd('.', ',', ';') }.distinct().toList()
    }

    /** Resolve [url] against [base] (relative → absolute); absolute URLs pass through. */
    fun resolveUrl(url: String, base: String): String {
        if (url.isBlank()) return url
        return try {
            val baseUri = URI(base)
            baseUri.resolve(URI(url)).toString()
        } catch (_: Exception) {
            url
        }
    }

    /** True when the URL's host is a translate-API host (excluded from the JSON scan). */
    fun isTranslateApiHost(url: String): Boolean {
        return try {
            val host = URI(url).host?.lowercase() ?: return false
            host == "translate.googleapis.com" || host.endsWith(".translate.googleapis.com")
        } catch (_: Exception) {
            false
        }
    }
}
