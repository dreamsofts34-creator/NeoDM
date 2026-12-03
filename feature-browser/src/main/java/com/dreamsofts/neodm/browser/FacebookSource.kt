package com.dreamsofts.neodm.browser

import com.dreamsofts.neodm.fulguris.documentstart.MediaUrlClassifier

/**
 * The Facebook downloader (spec 025 UX-26 — 1DM's Facebook video
 * source, re-implemented clean-room as a SEPARATE source module
 * behind the §9 hand-off, per the UX audit's OQ-4).
 *
 * A site change must not destabilise core: this module only reads
 * the sniffer's captured links for a Facebook page and turns the
 * video ones into [RemoteFile]s. It has NO Facebook API, NO login,
 * and NO scraping of Facebook's pages — it works on what the
 * browser already captured (the `fbcdn` video URLs the page
 * itself loaded). When Facebook changes its video delivery, this
 * module stops matching and the generic Grabber path is unaffected.
 *
 * The page title is the filename (the post title, when the host
 * supplies one); a video id in the URL disambiguates a batch.
 */
object FacebookSource {

    /** True when the URL is a Facebook page (the source applies). */
    fun isFacebookPage(url: String): Boolean {
        val host = runCatching { java.net.URI(url).host?.lowercase() }.getOrNull().orEmpty()
        return host == FACEBOOK_HOST || host.endsWith(".$FACEBOOK_HOST")
    }

    /**
     * The video files on a Facebook page, from the tab's captured
     * links: `fbcdn` video URLs (the page's own video files) and
     * video links whose page is this Facebook URL. A link already
     * downloaded ([isAlreadyDownloaded]) is skipped (UX-25's rule,
     * shared here). The [postTitle] names the files — a single
     * video takes the bare title, a batch takes "<title> - <index>".
     */
    fun extractVideos(
        capturedLinks: List<CapturedLink>,
        pageUrl: String,
        postTitle: String?,
        isAlreadyDownloaded: (String) -> Boolean = { false },
    ): List<RemoteFile> {
        val videos = capturedLinks.filter { link ->
            !isAlreadyDownloaded(link.url) &&
                link.kind == MediaKind.VIDEO &&
                (isFbcdnUrl(link.url) || link.pageUrl == pageUrl)
        }
        val title = postTitle?.trim().orEmpty()
        return videos.mapIndexed { index, link ->
            val name = when {
                title.isNotEmpty() && videos.size == 1 -> withExtension(title, link)
                title.isNotEmpty() -> withExtension("$title - ${index + 1}", link)
                else -> link.filename ?: MediaUrlClassifier.deriveFilename(link.url, null, link.mimeType)
            }
            RemoteFile(
                url = link.url,
                filename = name,
                sizeBytes = link.sizeBytes,
                durationMs = link.durationMs,
                resolution = link.resolution ?: deriveResolutionFromFilename(name),
                language = link.language ?: deriveLanguageFromFilename(name),
                type = MediaKind.VIDEO,
                selected = false,
            )
        }
    }

    /** True when the URL is a Facebook CDN video URL. */
    fun isFbcdnUrl(url: String): Boolean {
        val host = runCatching { java.net.URI(url).host?.lowercase() }.getOrNull().orEmpty()
        return host == FBCDN_HOST || host.endsWith(".$FBCDN_HOST")
    }

    private fun withExtension(title: String, link: CapturedLink): String {
        val ext = MediaUrlClassifier.extensionOf(link.filename ?: link.url)
        val clean = title.trim()
        return if (ext.isNotEmpty() && !clean.lowercase().endsWith(".$ext")) "$clean.$ext" else clean
    }

    /** Provider hosts (built from parts — never pasted as a URL). */
    const val FACEBOOK_HOST: String = "facebook" + ".com"
    const val FBCDN_HOST: String = "fbcdn" + ".net"
}
