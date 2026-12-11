package com.dreamsofts.neodm.neo

import com.dreamsofts.neodm.browser.BrowserDownloadInfo
import com.dreamsofts.neodm.browser.BrowserLinkRefresher
import com.dreamsofts.neodm.browser.CapturedDownload
import com.dreamsofts.neodm.browser.DownloadHandoff
import com.dreamsofts.neodm.browser.DownloadRefresh
import com.dreamsofts.neodm.data.DownloadEntity
import com.dreamsofts.neodm.data.SourceType
import com.dreamsofts.neodm.engine.LinkRefresher
import com.dreamsofts.neodm.engine.RefreshedLink
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Spec 025 Batch G1 (§10): the browser refresh coordinator — the
 * production `LinkRefresher` for BROWSER rows (the slot
 * `CompositeLinkRefresher` held as `browser = null` until this batch).
 * Runs in the MAIN process (the browser UI lives in MainActivity, not
 * the `:browser`-process placeholder activity — the expired-link tap
 * used to open that placeholder, see `MainActivity.handleExpiredLinkIntent`).
 *
 * Two refresh paths share it:
 * - AUTO (engine-driven): the engine parks the row at REFRESHING_LINK
 *   and calls [refresh]; the coordinator opens the referer tab with
 *   the row's DownloadInfo attached (position 0 — the §10 launch
 *   intent) and suspends on the next capture from that tab. The
 *   engine validates name + size + ETag (match → resume at the same
 *   offset, mismatch → restart with `REFRESHED_FILE_CHANGED`).
 * - MANUAL (user-driven): the user taps "Refresh link" on a FAILED
 *   (LINK_EXPIRED) row; [openRefreshTabManually] opens the referer
 *   tab with the same attachment. The hand-off sees the session and
 *   opens the editor pre-filled (old folder/filename, NEW URL); the
 *   confirm replaces the URL on the SAME row and resumes.
 *
 * Both paths close the referer tab after the capture (§10: "the tab
 * closes"). A capture from a tab with no session is a normal download
 * (the hand-off's editor / direct start). A blocked capture ends the
 * session with null (the row stays FAILED LINK_EXPIRED) — the
 * ad-block check gates the capture BEFORE it is emitted to the
 * engine, so a blocked link never becomes the row's new URL.
 *
 * Build-13 phone verdict (2026-12-11): a session that ends WITHOUT a
 * capture (timeout, tab closed, cancel) also closes its tab — the old
 * code left those tabs open forever, so the log's refresh tabs piled
 * up to 10. A capture never closes here: the hand-off closes a plain
 * capture's tab, and a worker-served capture keeps its tab until the
 * drain ends (RefreshSwDrain closes it).
 *
 * Sessions are keyed by the ENGINE tab id (`WebPageTab.id` as a
 * string). The hand-off peeks with [sessionForTab] and consumes with
 * [onCapture] / [cancelSession]; the engine's `refresh()` cleans its
 * own session up in `finally` when the tab closes with no capture.
 */
@Singleton
class BrowserRefreshCoordinator @Inject constructor() : LinkRefresher {

    /** One capture, tagged with the engine tab it came from. */
    data class TabCapture(val tabId: String, val captured: CapturedDownload)

    /** A refresh session: a referer tab opened with a DownloadInfo attached. */
    data class RefreshSession(
        val downloadId: Long,
        val tabId: String,
        val info: BrowserDownloadInfo,
        /**
         * True when the engine parked the row and awaits the capture
         * (auto — the hand-off consumes it silently); false when the
         * user tapped Refresh link (manual — the hand-off opens the
         * editor pre-filled).
         */
        val auto: Boolean,
    )

    private val captureEvents = MutableSharedFlow<TabCapture>(extraBufferCapacity = 64)
    private val tabClosedEvents = MutableSharedFlow<String>(extraBufferCapacity = 64)
    private val sessions = mutableMapOf<String, RefreshSession>()

    /**
     * Opens the referer tab with the DownloadInfo attached and returns
     * the engine tab id (null when it could not open). Set by
     * MainActivity once the host exists — the coordinator is created
     * by Hilt before MainActivity, so the callback is a `var` (the
     * same late-binding shape as `NeoState.browserBridge`).
     *
     * CI-fix-30 (F11): SUSPEND — the opener runs tab creation on the
     * Main thread (see `FulgurisBrowserHost.openRefreshTab`), and the
     * engine drives this from a worker thread, so the open must be
     * able to suspend onto Main instead of constructing a WebView
     * on the caller's thread.
     */
    var openReferrerPage: (suspend (DownloadEntity, BrowserDownloadInfo) -> String?)? = null

    /**
     * Closes a refresh tab whose session ended without a capture
     * (build-13 phone verdict, 2026-12-11). Set by MainActivity once
     * the host exists, next to [openReferrerPage] — the same
     * late-binding shape. Null = no close (the tab stays open).
     */
    var closeRefreshTab: ((String) -> Unit)? = null

    /**
     * The attachment for a refresh tab — the OLD row's info (url = the
     * expired URL, fileName/folder = the old ones, referer = where the
     * fresh link lives). The hand-off replaces the URL with the
     * captured one and keeps the old folder/filename.
     */
    fun attachmentFor(download: DownloadEntity): BrowserDownloadInfo = BrowserDownloadInfo(
        url = download.url,
        fileName = download.fileName,
        mimeType = null,
        contentLength = download.totalBytes ?: -1,
        userAgent = download.userAgent,
        referer = DownloadRefresh.refererFor(download),
        refererOriginal = download.refererOriginal,
        contentDisposition = null,
        additionalHeaders = emptyMap(),
        cookies = null,
        isBlob = false,
        isMagnet = false,
        isOverlay = false,
        // Spec 025 §10 (final re-audit F-1, 2026-12-03): the
        // attachment describes the OLD download — its SW flag is
        // the old row's source, not a guess about the fresh URL.
        // No live Prepared exists when the tab opens (the capture
        // has not happened yet), so preparedId stays null — the
        // hand-off attaches the live Prepared at capture time
        // (see FulgurisBrowserHost.resolveRefreshCapture).
        isServiceWorker = download.sourceType == SourceType.SERVICE_WORKER,
        linkType = DownloadHandoff.deriveLinkType(download.url, download.mimeType),
        audioUrl = download.audioUri,
        preparedId = null,
        refreshDownloadId = download.id,
        systemDownload = download.systemDownload,
        hidden = download.hidden,
        folder = download.destination,
    )

    /**
     * The engine's refresh: opens the referer tab with the attachment
     * (position 0) and suspends on the next capture from that tab (or
     * the tab closing). The tab opening is this method's job — the
     * engine's `refresh()` only suspends (the internal refresher's
     * `openReferrerPage` is a no-op here; the notification tap's
     * `handleExpiredLinkTap` is the other opener and goes through
     * MainActivity, not this method).
     */
    override suspend fun refresh(download: DownloadEntity): RefreshedLink? {
        val info = attachmentFor(download)
        val tabId = openReferrerPage?.invoke(download, info) ?: return null
        sessions[tabId] = RefreshSession(download.id, tabId, info, auto = true)
        val refresher = BrowserLinkRefresher(
            captureEvents.filter { it.tabId == tabId }.map { it.captured },
            tabClosedEvents.filter { it == tabId }.map { },
        ) { /* the tab is already open — see above */ }
        // Build-13 phone verdict (2026-12-11): the refresh tab closes
        // when the session ends WITHOUT a capture (timeout, tab closed,
        // cancel) — the old code left it open forever, so the log's
        // refresh tabs piled up to 10. A capture owns its own close and
        // must NOT be closed here: the hand-off closes a plain
        // capture's tab, and a worker-served capture keeps its tab
        // until the drain ends (RefreshSwDrain closes it) — closing
        // here would kill the stream.
        var captured = false
        return try {
            val result = refresher.refresh(download)
            captured = result != null
            result
        } finally {
            sessions.remove(tabId)
            if (!captured) closeRefreshTab?.invoke(tabId)
        }
    }

    /**
     * The MANUAL refresh: the user tapped "Refresh link" on a FAILED
     * row. Opens the referer tab with the attachment and records a
     * manual session (the hand-off opens the editor pre-filled when
     * the capture arrives). Returns the engine tab id, null when it
     * could not open.
     */
    suspend fun openRefreshTabManually(download: DownloadEntity): String? {
        val info = attachmentFor(download)
        val tabId = openReferrerPage?.invoke(download, info) ?: return null
        sessions[tabId] = RefreshSession(download.id, tabId, info, auto = false)
        return tabId
    }

    /**
     * Spec 025 §4/§9 (gap fix 2026-12-03, Gap 15 — the batch
     * launch intent): opens one referer tab per expired download
     * (each at position 0, each with its own manual session, the
     * hand-off opening the editor pre-filled when the capture
     * arrives). A tab that could not open contributes null in its
     * slot — the caller keeps the positions aligned with the
     * input, so a failed open never shifts the remaining items.
     * Returns the engine tab id per input download, in order.
     */
    suspend fun openRefreshTabsForBatch(downloads: List<DownloadEntity>): List<String?> =
        downloads.map { download ->
            val info = attachmentFor(download)
            val tabId = openReferrerPage?.invoke(download, info) ?: return@map null
            sessions[tabId] = RefreshSession(download.id, tabId, info, auto = false)
            tabId
        }

    /** Peeks at the session on a tab (null = a normal download). The hand-off peeks before the ad-block check. */
    fun sessionForTab(tabId: String): RefreshSession? = sessions[tabId]

    /**
     * CI-fix-31 (F12-P0): the session whose attachment is THIS url,
     * on any tab. The hand-off falls back to this when the tab lookup
     * misses: the refresh tab loads the file URL the moment it is
     * created, and its DownloadListener can fire before the tab
     * switch lands (or while currentTab() still points at the old
     * tab) — routing by URL closes that race deterministically. The
     * attachment URL is the OLD row's URL, so a capture for it on
     * the refresh tab is the refresh re-capture, never a fresh user
     * download. Returns the session (whose [RefreshSession.tabId] is
     * the tab the hand-off must use), or null.
     */
    fun sessionForUrl(url: String): RefreshSession? =
        sessions.values.firstOrNull { it.info.url == url }

    /**
     * Consumes a capture for a refresh session: emits it to the auto
     * session's flow (the engine's `refresh()` returns the
     * RefreshedLink) and drops the session. Called by the hand-off
     * ONLY when the capture passed the ad-block check — a blocked
     * capture never reaches the engine. Returns the session, or null
     * when the tab has none.
     */
    fun onCapture(tabId: String, captured: CapturedDownload): RefreshSession? {
        val session = sessions.remove(tabId) ?: return null
        if (session.auto) captureEvents.tryEmit(TabCapture(tabId, captured))
        return session
    }

    /**
     * Cancels a session (a blocked capture): drops it and ends the
     * engine's wait with null (the row stays FAILED LINK_EXPIRED).
     */
    fun cancelSession(tabId: String) {
        if (sessions.remove(tabId) != null) tabClosedEvents.tryEmit(tabId)
    }

    /**
     * The host calls this when a tab closes; ends the session (the
     * engine's `refresh()` returns null) and drops it.
     */
    fun onTabClosed(tabId: String) {
        if (sessions.remove(tabId) != null) tabClosedEvents.tryEmit(tabId)
    }
}
