package com.dreamsofts.neodm.browser

/**
 * Media sniffer (Phase 4.3, T039; FR-416–FR-421, contracts §3.1–§3.2).
 *
 * Pure Kotlin — no `android.webkit.*`, no WebView, no network, no body
 * reads. The engine (`SystemWebViewEngine`, lane 4A) calls [observe] from
 * `WebViewClient.shouldInterceptRequest` with the request URL + method;
 * this class only classifies and records.
 *
 * Classification is a suffix → type/MIME table at intercept time
 * (D-4B-2): `shouldInterceptRequest` exposes the URL, method and request
 * headers — NOT the response MIME — so FR-416's "MIME" is satisfied by
 * the extension → MIME table; nothing is fetched to confirm a candidate.
 * Size is "where known" (FR-416): the intercept observation carries no
 * response length, so [MediaObservation.sizeBytes] is always null here;
 * the panel shows a size only when a later `DownloadListener` event
 * supplies one.
 *
 * Exclusions are by construction (FR-417): only GET requests to
 * http(s) URLs with a known media suffix classify. POST, post-redirect
 * targets (the redirect target is a fresh request whose URL is judged on
 * its own suffix), response bodies, and `blob:`/MSE content never
 * classify — the panel states these limits.
 *
 * Observations are per-tab, in-memory only, cleared with the tab, never
 * persisted (FR-420, contracts §3.4).
 *
 * Hot path (FR-421): the suffix table is precomputed; a non-media URL
 * costs one suffix scan and allocates nothing; a media URL allocates
 * exactly one [MediaObservation] (deduped by URL per tab).
 */
enum class MediaKind {
    VIDEO,
    AUDIO,
    PLAYLIST,
}

/** Where a panel entry came from: a direct file, or a playlist URL. */
enum class MediaSource {
    DIRECT,
    PLAYLIST,
}

/**
 * One observed media resource on a page.
 *
 * @param sizeBytes size in bytes where known at intercept time — always
 *  null from the sniffer itself (see class KDoc); the panel fills it in
 *  from a `DownloadListener` event when one arrives.
 */
data class MediaObservation(
    val url: String,
    val kind: MediaKind,
    val source: MediaSource,
    val mimeType: String?,
    val sizeBytes: Long? = null,
)

class MediaSniffer {

    /** Extension (lower-case, no dot) → (kind, MIME type). Precomputed once. */
    private val table: Map<String, Pair<MediaKind, String>> = mapOf(
        "mp4" to (MediaKind.VIDEO to "video/mp4"),
        "webm" to (MediaKind.VIDEO to "video/webm"),
        "mkv" to (MediaKind.VIDEO to "video/x-matroska"),
        "mov" to (MediaKind.VIDEO to "video/quicktime"),
        "avi" to (MediaKind.VIDEO to "video/x-msvideo"),
        "m4v" to (MediaKind.VIDEO to "video/x-m4v"),
        "mp3" to (MediaKind.AUDIO to "audio/mpeg"),
        "ogg" to (MediaKind.AUDIO to "audio/ogg"),
        "wav" to (MediaKind.AUDIO to "audio/wav"),
        "flac" to (MediaKind.AUDIO to "audio/flac"),
        "m4a" to (MediaKind.AUDIO to "audio/mp4"),
        "opus" to (MediaKind.AUDIO to "audio/opus"),
        "m3u8" to (MediaKind.PLAYLIST to "application/vnd.apple.mpegurl"),
        "mpd" to (MediaKind.PLAYLIST to "application/dash+xml"),
    )

    private val tabs = LinkedHashMap<String, MutableList<MediaObservation>>()

    /**
     * Classifies one intercepted request. Returns the media kind, or null
     * when the request is not observable media (non-GET, non-http(s)
     * scheme, unknown suffix). Allocates nothing on the null path.
     */
    fun classify(url: String, method: String): MediaKind? {
        if (!method.equals("GET", ignoreCase = true)) return null
        return extensionOf(url)?.let { table[it]?.first }
    }

    /** MIME type for a URL from the extension table, or null when unknown. */
    fun mimeTypeFor(url: String): String? = extensionOf(url)?.let { table[it]?.second }

    /**
     * Observes one intercepted request for a tab. Returns the observation
     * when it is media (stored once per URL per tab), or null otherwise.
     * Thread-safe: `shouldInterceptRequest` runs on background threads.
     */
    fun observe(tabId: String, url: String, method: String): MediaObservation? {
        val kind = classify(url, method) ?: return null
        val (mappedKind, mime) = table[extensionOf(url)!!]!!
        val observation = MediaObservation(
            url = url,
            kind = mappedKind,
            source = if (kind == MediaKind.PLAYLIST) MediaSource.PLAYLIST else MediaSource.DIRECT,
            mimeType = mime,
        )
        synchronized(tabs) {
            val list = tabs.getOrPut(tabId) { mutableListOf() }
            if (list.none { it.url == url }) list += observation
        }
        return observation
    }

    /** Observations for a tab, in first-seen order; empty when none. */
    fun observationsFor(tabId: String): List<MediaObservation> =
        synchronized(tabs) { tabs[tabId]?.toList().orEmpty() }

    /** Drops a tab's observations — called when the tab closes (FR-420). */
    fun clearTab(tabId: String) {
        synchronized(tabs) { tabs.remove(tabId) }
    }

    /**
     * Lower-case extension of the URL's path, or null when the URL has no
     * http(s) scheme or no extension. Query and fragment are stripped
     * first; `blob:`/`data:` URLs never reach the table.
     */
    private fun extensionOf(url: String): String? {
        val lower = url.lowercase()
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) return null
        val noFragment = lower.substringBefore('#')
        val noQuery = noFragment.substringBefore('?')
        val slash = noQuery.lastIndexOf('/')
        val dot = noQuery.lastIndexOf('.')
        if (dot < 0 || dot < slash) return null
        val ext = noQuery.substring(dot + 1)
        return ext.ifEmpty { null }
    }
}
