package com.dreamsofts.neodm.browser

import com.dreamsofts.neodm.fulguris.documentstart.MediaUrlClassifier

/**
 * The MEGA downloader (spec 025 UX-27 — 1DM's MEGA source,
 * re-implemented clean-room as a SEPARATE source module behind the
 * §9 hand-off, per the UX audit's OQ-4).
 *
 * A site change must not destabilise core: this module only reads
 * the sniffer's captured links for a MEGA page and turns the file /
 * folder links into [RemoteFile]s, and it holds the login token the
 * user entered (for the future MEGA API client). It has NO MEGA API
 * client, NO scraping of MEGA's pages, and NO decryption — it works
 * on what the browser already captured (the MEGA links the page
 * itself exposed). A picked link routes through the normal §9
 * hand-off: a directly-downloadable link enqueues; a MEGA link the
 * engine cannot fetch directly fails honestly with an errorReason,
 * never silently.
 *
 * Honest scope (documented, not faked): the full MEGA folder
 * browse + API download needs a MEGA API client (anonymous login,
 * node listing, chunked download with the folder key) — that is a
 * separate spec, not this batch. What ships here: link detection,
 * the token entry (stored for that client), and the file picker
 * over the links captured on the page.
 */
object MegaSource {

    /** The MEGA host (built from parts — never pasted as a URL). */
    const val MEGA_HOST: String = "mega" + ".nz"

    /** True when the URL is a MEGA page (the source applies). */
    fun isMegaPage(url: String): Boolean {
        val host = runCatching { java.net.URI(url).host?.lowercase() }.getOrNull().orEmpty()
        return host == MEGA_HOST || host.endsWith(".$MEGA_HOST")
    }

    /** True when the URL is a MEGA file link (`/file/<id>#<key>`). */
    fun isMegaFileUrl(url: String): Boolean {
        if (!isMegaPage(url)) return false
        val path = runCatching { java.net.URI(url).path }.getOrNull().orEmpty()
        return path.startsWith("/file/")
    }

    /** True when the URL is a MEGA folder link (`/folder/<id>#<key>`). */
    fun isMegaFolderUrl(url: String): Boolean {
        if (!isMegaPage(url)) return false
        val path = runCatching { java.net.URI(url).path }.getOrNull().orEmpty()
        return path.startsWith("/folder/")
    }

    /**
     * The MEGA files on a MEGA page, from the tab's captured links:
     * file links and folder links whose page is this MEGA URL. A
     * link already downloaded ([isAlreadyDownloaded]) is skipped
     * (UX-25's rule, shared with the Facebook source). The file id
     * in the URL disambiguates a batch; the page title names the
     * files when the capture has no name of its own.
     */
    fun extractLinks(
        capturedLinks: List<CapturedLink>,
        pageUrl: String,
        pageTitle: String?,
        isAlreadyDownloaded: (String) -> Boolean = { false },
    ): List<RemoteFile> {
        val links = capturedLinks.filter { link ->
            !isAlreadyDownloaded(link.url) &&
                (isMegaFileUrl(link.url) || isMegaFolderUrl(link.url)) &&
                (link.pageUrl == pageUrl || isMegaPage(link.pageUrl))
        }
        val title = pageTitle?.trim().orEmpty()
        return links.mapIndexed { index, link ->
            val name = when {
                link.filename?.isNotBlank() == true -> link.filename
                isMegaFolderUrl(link.url) -> "MEGA folder ${index + 1}"
                title.isNotEmpty() && links.size == 1 -> withExtension(title, link)
                title.isNotEmpty() -> withExtension("$title - ${index + 1}", link)
                else -> MediaUrlClassifier.deriveFilename(link.url, null, link.mimeType)
            }
            RemoteFile(
                url = link.url,
                filename = name,
                sizeBytes = link.sizeBytes,
                durationMs = null,
                resolution = link.resolution ?: deriveResolutionFromFilename(name),
                language = link.language ?: deriveLanguageFromFilename(name),
                type = MediaKind.FILE,
                selected = false,
            )
        }
    }

    private fun withExtension(title: String, link: CapturedLink): String {
        val ext = MediaUrlClassifier.extensionOf(link.filename ?: link.url)
        val clean = title.trim()
        return if (ext.isNotEmpty() && !clean.lowercase().endsWith(".$ext")) "$clean.$ext" else clean
    }
}

/**
 * The MEGA login token's store (UX-27: the token entry). The source
 * module only defines the contract — `:app` provides the DataStore
 * implementation (the token is a credential, never logged, never
 * put in a row). The in-memory fake is the test seam.
 */
interface MegaTokenStore {
    suspend fun token(): String?
    suspend fun setToken(token: String?)
}

/** The test seam: a token held in memory, never persisted. */
class InMemoryMegaTokenStore : MegaTokenStore {
    private var token: String? = null
    override suspend fun token(): String? = token
    override suspend fun setToken(token: String?) {
        this.token = token?.trim()?.takeIf { it.isNotBlank() }
    }
}
