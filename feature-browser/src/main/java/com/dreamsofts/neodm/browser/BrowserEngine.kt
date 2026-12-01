package com.dreamsofts.neodm.browser

/**
 * Browser engine seam (Phase 4.1, FR-401, contracts §1.1): every browser
 * behaviour goes through this interface. The implementation behind it is
 * the forked Fulguris core (`:fulguris-core` — spec 019; the old
 * `SystemWebViewEngine` is deleted); no other file creates a WebView
 * (enforced by `BrowserArchitectureTest`, which also allows
 * [IncognitoManager] the profile machinery).
 *
 * DESIGN PIN: the interface references no `android.webkit` type — tabs
 * are ids ([String]), profiles are [BrowserProfile], media entries are
 * plain data classes. The WebView engine lives only inside the
 * Fulguris core. Phase 7's MCP browser tools drive this interface
 * (handoff H-1).
 */
interface BrowserEngine {
    /** Opens a tab (optionally at [url]) and returns its id. */
    fun openTab(url: String? = null, profile: BrowserProfile = BrowserProfile.NORMAL): String

    /** Navigates the tab to [url]. */
    fun loadUrl(tabId: String, url: String)

    /** Registers the download-capture listener (4.2); null clears it. */
    fun setDownloadListener(listener: BrowserDownloadListener?)

    /**
     * The cookie header for [url] from the correct profile's
     * `CookieManager`, or null when there is none. In-memory only —
     * the handoff converts it to an opaque [com.dreamsofts.neodm.runtime.CredentialRef];
     * the value is never persisted or logged. (Spec 015: this is now
     * the REAL cookie — the old GeckoView engine returned null here.)
     */
    fun cookiesFor(url: String): String?

    /** Media the sniffer observed on this tab (4.3); empty when none. */
    fun sniffedMedia(tabId: String): List<SniffedMedia>

    /**
     * Phase 7.6 (T084, GO decision): the hyperlinks on the tab's
     * page, harvested by JS evaluation (`<a href>` + link text).
     * The ONLY JS-evaluation surface on this interface — a narrow
     * link harvest, not a general `evaluateJs` (FR-757 forbids
     * page-text extraction as a tool). Suspends: `evaluateJavascript`
     * answers by callback. Empty when the tab has no WebView, the
     * page has no links, or JS is off for the site — never an error.
     */
    suspend fun extractLinks(tabId: String): List<PageLink>

    /** Suspends a live tab (WebView destroyed, snapshot + state saved). */
    fun suspendTab(tabId: String)

    /** Closes the tab (and its live WebView, if any). */
    fun closeTab(tabId: String)

    /** Restores a suspended tab to a live WebView (URL + scroll/form state). */
    fun restoreTab(tabId: String)

    /** Navigates back in the tab; false when there is no back history. */
    fun goBack(tabId: String): Boolean

    /** Navigates forward in the tab; false when there is no forward history. */
    fun goForward(tabId: String): Boolean

    /** Reloads the tab. */
    fun reload(tabId: String)

    /** Finds [query] in the tab's page. */
    fun findInPage(tabId: String, query: String)

    /** Moves to the next match of the tab's last find query (spec 013, A5). */
    fun findNext(tabId: String)

    /** Moves to the previous match of the tab's last find query (spec 013, A5). */
    fun findPrevious(tabId: String)

    /** Clears the find highlight and forgets the tab's last query (spec 013, A5). */
    fun clearFind(tabId: String)

    /** Toggles desktop mode for the tab (remembered per site). */
    fun setDesktopMode(tabId: String, enabled: Boolean)
}

/** A browsing profile: normal, or one incognito session (multi-profile). */
enum class BrowserProfile {
    NORMAL,
    INCOGNITO,
}

/** One hyperlink on the page (7.6 link harvest). */
data class PageLink(
    val url: String,
    val text: String,
)

/** One media resource the sniffer observed on a page (4.3). */
data class SniffedMedia(
    val url: String,
    val mimeType: String?,
    val contentLength: Long?,
    /** Where the entry came from: direct file, playlist, or unknown. */
    val source: SniffedMediaSource,
)

enum class SniffedMediaSource {
    DIRECT,
    PLAYLIST,
    UNKNOWN,
}

/**
 * The browser's download-capture callback (4.2, contracts §2.1): mirrors
 * `DownloadListener.onDownloadStart` — URL, user-agent,
 * content-disposition, MIME, length. Cookies and referrer arrive through
 * [BrowserEngine.cookiesFor] and the browser's referrer tracking, never
 * through this callback.
 */
fun interface BrowserDownloadListener {
    fun onDownloadStart(
        url: String,
        userAgent: String?,
        contentDisposition: String?,
        mimeType: String?,
        contentLength: Long,
    )
}
