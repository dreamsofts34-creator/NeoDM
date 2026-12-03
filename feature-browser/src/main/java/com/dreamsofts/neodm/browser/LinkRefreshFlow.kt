package com.dreamsofts.neodm.browser

import com.dreamsofts.neodm.data.DownloadEntity
import com.dreamsofts.neodm.engine.LinkRefresher
import com.dreamsofts.neodm.engine.RefreshedLink
import com.dreamsofts.neodm.network.ContentDisposition
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge

/**
 * One `DownloadListener` capture, as forwarded from the `:browser`
 * process into the main process (contracts §2.1, §2.6).
 *
 * This is the plain-data shape the refresh session consumes. The
 * production `BrowserBridge` (lane 4A, T031) forwards the framework
 * `DownloadListener.onDownloadStart` parameters into this shape — the
 * mapping is a one-line adapter at the bridge (`url`, `userAgent`,
 * `contentDisposition`, `mimeType`, `contentLength`), applied where the
 * bridge's event type lands. No credential value ever crosses here:
 * cookies travel as an opaque `CredentialRef` on the row, never in this
 * event (contracts §12.3).
 */
data class CapturedDownload(
    val url: String,
    // Lane-4B fix 2026-11-28 ~04:40 PKT: all four nullable fields default
    // to null ("unknown") — the listener often reports only the URL, and
    // every call site (incl. the bridge) passes what it observed.
    val userAgent: String? = null,
    val contentDisposition: String? = null,
    val mimeType: String? = null,
    /** Content-Length as reported; null when unknown (-1). */
    val contentLength: Long? = null,
    /**
     * Spec 025 §10 (final re-audit F-1, 2026-12-03): the
     * service-worker drain for this capture, when the page's
     * worker served the re-captured URL. The hand-off prepares
     * it and hands ownership to whoever consumes the capture —
     * the engine (AUTO, via `RefreshedLink.swPrepared`) or the
     * manual editor (via `DownloadRefresh.buildRefreshInfo`).
     * Null = a plain HTTP capture (unchanged behaviour).
     */
    val swPrepared: com.dreamsofts.neodm.engine.SwPreparedDrain? = null,
)

/**
 * Expired-link refresh, browser side (Phase 4.4, T051–T053; FR-422–FR-428,
 * contracts §4). Runs in the MAIN process (D-4B-4): the engine calls
 * [refresh] from its own scope, and listener events reach the session
 * via `BrowserBridge` forwarding (lane 4A, T031).
 *
 * Flow: the engine parks the download at `REFRESHING_LINK` and calls
 * [refresh] at most once per expiry. The session suspends on the next
 * forwarded listener event from the referrer tab and maps it to a
 * [RefreshedLink]; the ENGINE validates name+size+ETag against the
 * stored row (match → resume at the same offset, 0 bytes re-downloaded;
 * mismatch → restart with `REFRESHED_FILE_CHANGED`, user told why).
 * No matching event → null (the download stays FAILED, FR-426). No
 * silent background WebView refresh ever runs (FR-426, contracts §4.5).
 *
 * The suspension is cancellable: [refresh] never catches
 * `CancellationException` — a user cancel ends the wait (FR-427).
 * The session also ends when the referrer tab closes.
 *
 * Known behaviour, by spec design (T053): if the user taps an unrelated
 * download in the referrer tab first, that event is the session's match
 * candidate — the engine's mismatch path restarts with that URL and
 * tells the user why. The bounded session + engine validation is the
 * guard; this is not a bug to redesign.
 */
class BrowserLinkRefresher(
    /** Forwarded listener events, already scoped to the referrer tab by the bridge. */
    private val captureEvents: Flow<CapturedDownload>,
    /** Emits when the referrer tab closes; ends the session with null. */
    private val referrerTabClosed: Flow<Unit>,
    /** Opens a URL in the browser (production: `BrowserEngine` IPC, lane 4A). */
    private val openReferrerPage: (url: String) -> Unit,
) : LinkRefresher {

    override suspend fun refresh(download: DownloadEntity): RefreshedLink? {
        // Lane-4B fix 2026-11-28 ~04:30 PKT: `Flow.onFirst` does not
        // exist — there is no first-event select clause for Flow. First
        // event wins via merge + first(): the first emission from
        // either flow ends the wait, and the loser is cancelled when
        // first() returns. (Same bounded-session semantics as the
        // select version; `select` needs a ReceiveChannel, not a Flow.)
        val event = merge(
            captureEvents.map { it as CapturedDownload? },
            referrerTabClosed.map { null as CapturedDownload? },
        ).first() ?: return null
        return mapEvent(event)
    }

    /**
     * Notification tap handler (T052, FR-423). The notification itself is
     * posted by the existing 2.4 `LinkExpiredNotifier` — no second post
     * here. The tap intent (`ACTION_LINK_EXPIRED` + `EXTRA_REFERRER_URL`
     * + `EXTRA_DOWNLOAD_ID`) is handled in `MainActivity` (coordinated
     * with lane 4A's T024 host), which calls this with the stored
     * referrer. A null referrer opens nothing.
     */
    fun handleExpiredLinkTap(downloadId: Long, referrerUrl: String?) {
        if (referrerUrl.isNullOrBlank()) return
        openReferrerPage(referrerUrl)
    }

    /**
     * Maps one listener event to the engine's [RefreshedLink] (D-4B-5):
     * file name from Content-Disposition, falling back to the URL's last
     * segment; total size from Content-Length, null when unknown; ETag is
     * NOT observable from `DownloadListener`, so it is always null — the
     * engine treats null as "not observed" and matches on name+size.
     * No extra HEAD fetch is done for the ETag (extra traffic with the
     * user's session, may itself 403/expire).
     */
    fun mapEvent(event: CapturedDownload): RefreshedLink {
        val fileName = ContentDisposition.parseFileName(event.contentDisposition)
            ?: event.url.substringAfterLast('/').substringBefore('?').substringBefore('#')
                .ifEmpty { null }
        val totalBytes = event.contentLength?.takeIf { it >= 0 }
        return RefreshedLink(
            url = event.url,
            fileName = fileName,
            totalBytes = totalBytes,
            etag = null,
            // Spec 025 §10 (final re-audit F-1, 2026-12-03): the
            // drain rides the capture into the engine — the AUTO
            // resume drains the worker's stream, never HTTP.
            swPrepared = event.swPrepared,
        )
    }
}
