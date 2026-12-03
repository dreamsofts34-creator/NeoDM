package com.dreamsofts.neodm.fulguris.download

/**
 * A download the browser core asks the host to start.
 *
 * The core fills in everything the WebView session knows (URL, the
 * filename the site suggested, the session's user-agent / cookies /
 * referer) so the host can hand the download to NeoDM's engine with
 * the same identity the page saw — no re-fetch without cookies, no
 * lost referer.
 *
 * NeoDM code; not forked from Fulguris.
 */
data class BrowserDownloadRequest(
    /** The URL to download. Never a `blob:` URL (see [isBlob]). */
    val url: String,
    /** Filename the site suggested (Content-Disposition / `download`
     *  attribute / URL basename). When the server's MIME type
     *  disagrees with the extension, the corrected name rides in
     *  [correctedFilename] and the host's dialog offers it. */
    val filename: String,
    /** MIME type from the response headers, if known. */
    val mimeType: String?,
    /** Content length from the response headers, -1 if unknown. */
    val contentLength: Long = -1L,
    /** The WebView session's user-agent (may be desktop UA). */
    val userAgent: String?,
    /** The page that linked to the download. */
    val referer: String?,
    /** Cookies for the download's domain, from the WebView session. */
    val cookies: String?,
    /** True when the source was a `blob:` URL. Blob downloads are
     *  read out of the page by the core's JS bridge and arrive via
     *  [com.dreamsofts.neodm.fulguris.FulgurisHost.onBlobDownloadSaved]
     *  instead — never as a request. */
    val isBlob: Boolean = false,
    /** When the server's MIME type disagrees with the filename's
     *  extension, the corrected filename (same name, right
     *  extension). The host's download dialog offers it as
     *  "Download as". Null when there is no mismatch. */
    val correctedFilename: String? = null,
    /** The raw Content-Disposition header the server sent (gap fix
     *  2026-12-03, Gap 17): the hand-off carries it through the
     *  editor into the enqueue, where the engine uses its filename
     *  when the probe yields none. Null when the server sent none. */
    val contentDisposition: String? = null
)
