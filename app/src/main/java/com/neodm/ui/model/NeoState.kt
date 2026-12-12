package com.neodm.ui.model

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import com.dreamsofts.neodm.browser.DownloadHandoff
import com.dreamsofts.neodm.browser.adblock.AdBlockController
import com.dreamsofts.neodm.data.DownloadScheduleEntity
import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.data.SourceType
import com.dreamsofts.neodm.data.TransferKind
import com.dreamsofts.neodm.downloads.ui.DownloadsListViewModel
import com.dreamsofts.neodm.engine.EnqueueRequest
import com.dreamsofts.neodm.engine.PlaylistSegmentInput
import com.dreamsofts.neodm.engine.SwPreparedDrain
import com.dreamsofts.neodm.fulguris.AppLaunchOption
import com.dreamsofts.neodm.fulguris.download.BrowserDownloadRequest
import com.dreamsofts.neodm.logging.LogTags
import com.dreamsofts.neodm.logging.NeoLog
import com.dreamsofts.neodm.neo.StoragePermissionGate
import com.dreamsofts.neodm.neo.VsDownloadMapping
import com.dreamsofts.neodm.vsengine.VsResolvedDownload
import com.dreamsofts.neodm.vsengine.VsStream
import com.dreamsofts.neodm.vsengine.VsVideo
import com.neodm.ui.theme.ThemeMode
import java.net.URLEncoder
import java.util.Locale
import kotlin.random.Random

enum class DlStatus { Running, Paused, Waiting, Done }
enum class DlFilter { All, Active, Paused, Done }
/** Spec 025 Batch G1 (UX-13): the v2 list's sort (a presentation sort — the canonical branch sort lives in the VM's SQL ORDER BY; MANUAL = the engine's own order). */
enum class DownloadListSort { DATE, NAME, SIZE, STATUS, MANUAL }
enum class NavTab { Browser, Downloads, Settings }
enum class SubPage { MobileData, About, DebugLogs, AdBlocker }

/**
 * The transport actually carrying traffic (Bug 2 Phase A, spec 016
 * §7). WIFI when the default network is Wi-Fi, CELLULAR when the
 * default is not Wi-Fi but a cellular network is up, NONE when
 * neither transport is available.
 */
enum class ActiveTransport { WIFI, CELLULAR, NONE }

data class Download(
    val id: Long,
    val name: String,
    val ext: String,
    val sizeMb: Float,
    val progress: Float,          // 0..100
    val status: DlStatus,
    val speed: Float = 0f,        // MB/s
    /** Bytes downloaded so far (engine-reported; 0 when unknown). */
    val downloadedBytes: Long = 0L,
    /**
     * B1 (P1-BRW-1): the governing total in bytes, null when the
     * engine does not know it (HLS / playlist downloads). The row
     * must read THIS — not [sizeMb] — to decide whether a total
     * exists: [sizeMb] carries the downloaded-so-far figure when
     * the total is unknown, so rendering "downloaded / sizeMb"
     * printed the lie "0 MB / 12 MB". Null by default: previews,
     * demo rows and tests without a total stay honest.
     */
    val totalBytes: Long? = null,
    /** The engine's failure / wait reason (ROAMING, WIFI_ONLY, ...); null when none. */
    val errorReason: String? = null,
    /** True when the engine failed this row (ERROR / FAILED) — shown as a failure, never as a plain pause. */
    val isFailed: Boolean = false,
    /**
     * Spec 025 Batch G1 (UX-14): the download's URL (the row menu's
     * copy / redownload / refresh actions). Empty in demo mode.
     */
    val url: String = "",
    /**
     * Spec 022 (S-4 / A-02): started from an incognito tab. The list
     * hides such rows once no incognito tab is open (see
     * [NeoState.updateDownloads]); the download itself is unaffected.
     */
    val incognito: Boolean = false,
    /**
     * Spec 025 G2 (§26, Lane G2): the live per-part progress
     * (part index → 0f..1f), 1DM's `DownloadInfo.percents` — the
     * Downloads row's segment bar reads these when non-empty, so the
     * number of boxes IS the actual connection count and the boxes
     * fill in parallel. Empty = no live worker (paused / done /
     * waiting rows, playlist progress) — the row then shows the
     * aggregate 8-segment look instead; never fabricated.
     */
    val perPartPercents: Map<Int, Float> = emptyMap(),
    /**
     * Build 14 phone verdict, Bug 1 (2026-12-11): resume-by-skip
     * progress — how much of the durable prefix the current attempt
     * has re-read (`skippedBytes`, of `skipTotalBytes` total). 0 / 0
     * when not skipping. The row shows "Resuming…" with these
     * numbers while a skip runs, instead of a frozen row at
     * 0.0 MB/s.
     */
    val skippedBytes: Long = 0,
    val skipTotalBytes: Long = 0,
    /**
     * Build 14 phone verdict, improvement 1 (2026-12-11): whether
     * the host supports resume (Range) — from the summary, which
     * mirrors the row's probe-time `acceptRanges` (1DM's
     * `DownloadInfo.resume`). False shows "Resume: No" on the row.
     * Default true: never label a download unresumable without proof.
     */
    val resumeSupported: Boolean = true,
    /**
     * Build 14 phone verdict, improvement 2 (2026-12-11): whether
     * this download is genuinely multithreaded (summary's
     * `isParallel`: `transferKind == RANGE`, >= 2 segments). False
     * shows one straight progress bar; true keeps the segment bar.
     * Default false: unknown means straight, never faked parallel.
     */
    val isParallel: Boolean = false,
    /**
     * B24: the engine's exact status. [status] collapses fourteen
     * engine states into four UI buckets; the card needs the exact
     * one to tell queued from waiting, failed from paused, and
     * cancelled from both. Null in demo/preview rows — the card
     * then derives its state from [status] + [isFailed].
     */
    val engineStatus: DownloadStatus? = null,
    /** B24: stored transfer kind — chooses parts / ticks / plain bar. */
    val transferKind: TransferKind = TransferKind.STREAM,
    /**
     * B24: durable per-part fractions from the segment table, so a
     * paused/failed multithreaded row keeps each part where it
     * stopped. Live [perPartPercents] win while running.
     */
    val partProgress: List<Float> = emptyList(),
    /** B24: playlist segment tally for the tick strip + exact count. */
    val playlistSegmentsDone: Int = 0,
    val playlistSegmentsTotal: Int = 0,
    /** B24: B23 kept-original marker — the card says "Conversion pending". */
    val conversionNeeded: Boolean = false,
    /** B24: display host for the card sub-line; empty when unknown. */
    val host: String = "",
    /** B24: 1-based queue position while QUEUED; null otherwise. */
    val queuePosition: Int? = null,
    /** B24: last update (epoch ms) — a done card dates itself from it. */
    val updatedAt: Long = 0L,
)

/**
 * One browser tab in the v2 UI. [engineTabId] is the real tab id from
 * feature-browser [com.dreamsofts.neodm.browser.TabManager] (a UUID
 * string); null in the engine-less preview, where tabs are local only.
 * [url] is the tab's current URL (null = new tab, no page yet).
 * [suspended] mirrors the engine's suspension state and drives the
 * "(N) inactive items" card in the tab switcher.
 */
data class BrowserTab(
    val id: Long,
    val title: String,
    val engineTabId: String? = null,
    val url: String? = null,
    val isIncognito: Boolean = false,
    val suspended: Boolean = false,
    val groupId: String? = null,
    /**
     * Last time this tab was the shown tab (epoch millis, spec 019
     * §3 / spec 018 §3 — the switcher's inactive group). 0 = never
     * shown (a background-opened tab); the switcher treats 0 as now.
     * Kept on the host (`lastUsedAtByTab`), applied when the tab
     * list is rebuilt.
     */
    val lastUsedAt: Long = 0L,
)

/** One failed main-frame load (spec 016 addendum): the browser shows this instead of a blank white page. */
data class PageErrorInfo(
    val url: String,
    /** The canonical Chromium code (ERR_NAME_NOT_RESOLVED, …). */
    val code: String,
    /** The plain-language message for the card. */
    val friendly: String,
    /** The raw WebView description (shown under Details), or null. */
    val details: String?,
)

/**
 * Maps a WebView load failure to the error card's content (spec 021
 * A-13): a friendly message + the canonical `ERR_` code + the raw
 * description as Details. The canonical code is taken from the
 * WebView description (`net::ERR_…`) when it carries one, and
 * otherwise from the `WebViewClient` error code. Pure — unit-tested.
 */
fun pageErrorFor(url: String, errorCode: Int, description: String?): PageErrorInfo {
    val code = description?.removePrefix("net::")?.takeIf { it.startsWith("ERR_") }
        ?: when (errorCode) {
            android.webkit.WebViewClient.ERROR_HOST_LOOKUP -> "ERR_NAME_NOT_RESOLVED"
            android.webkit.WebViewClient.ERROR_CONNECT -> "ERR_CONNECTION_REFUSED"
            android.webkit.WebViewClient.ERROR_TIMEOUT -> "ERR_CONNECTION_TIMED_OUT"
            android.webkit.WebViewClient.ERROR_IO -> "ERR_INTERNET_DISCONNECTED"
            android.webkit.WebViewClient.ERROR_FILE_NOT_FOUND -> "ERR_FILE_NOT_FOUND"
            android.webkit.WebViewClient.ERROR_TOO_MANY_REQUESTS -> "ERR_TOO_MANY_REQUESTS"
            else -> "ERR_FAILED"
        }
    val friendly = when (code) {
        "ERR_NAME_NOT_RESOLVED" -> "This site can't be reached — the address couldn't be found. Check the spelling, or the site may be down."
        "ERR_CONNECTION_REFUSED" -> "The site refused the connection."
        "ERR_CONNECTION_TIMED_OUT" -> "The site took too long to respond."
        "ERR_INTERNET_DISCONNECTED" -> "No internet connection. Check your network and try again."
        "ERR_FILE_NOT_FOUND" -> "The file couldn't be found."
        "ERR_TOO_MANY_REQUESTS" -> "Too many requests — the site is busy. Try again in a moment."
        else -> "The page couldn't be loaded."
    }
    return PageErrorInfo(url, code, friendly, description?.takeIf { it.isNotBlank() })
}

/**
 * The download editor's target (spec 016, §6 — the 1DM editor):
 * a link the user is about to download, with the name / size /
 * type known for it. The folder and parts are picked in the
 * dialog itself.
 */
data class DownloadEditorTarget(
    val url: String,
    val fileName: String,
    val mimeType: String?,
    val sizeBytes: Long?,
    /** True when the source is a blob: URL (the core reads the bytes
     *  out of the page — no engine enqueue, no folder / parts). */
    val isBlob: Boolean = false,
    /** The corrected filename when the server's MIME type disagrees
     *  with the extension (the dialog offers it as "Download as"). */
    val correctedFileName: String? = null,
    /**
     * Spec 025 UX-23: the separate audio leg for a split A/V media
     * pair (DASH/HLS video + audio). Null = a single-leg download.
     * [url] is the video leg; the editor shows both links and the
     * confirm passes the audio leg as the request's `audioUri`, so
     * the engine's A/V split (§26) can fetch + mux both legs.
     */
    val audioUrl: String? = null,
    /**
     * Spec 025 Batch G1 (§9): the hand-off's fields — the referer
     * the browser captured, the Content-Disposition the server sent,
     * the request headers, the session cookies, and the link type.
     * All travel to the engine's row (referrer / headers / cookies
     * are the session identity the page saw).
     */
    val referer: String? = null,
    val contentDisposition: String? = null,
    val additionalHeaders: Map<String, String> = emptyMap(),
    val cookies: String? = null,
    val linkType: String? = null,
    /**
     * Spec 025 §9 (gap fix 2026-12-03, Gap 17): the user-agent the
     * browser captured for this download (the tab's UA — a desktop
     * UA for a desktop-mode tab). The confirm uses THIS, never the
     * global `browserUserAgent` (which is the CURRENT tab's UA and
     * may have changed since the capture).
     */
    val userAgent: String? = null,
    /** True when the source is the service-worker bridge stream. */
    val isServiceWorker: Boolean = false,
    /** True when the URL is a `magnet:` URI (torrent — not available yet, the editor says so). */
    val isMagnet: Boolean = false,
    /** The SW Prepared's id (the stream the download drains) — null unless [isServiceWorker]. */
    val preparedId: String? = null,
    /**
     * Spec 025 §4/§9 (gap fix 2026-12-03, Gap 1 — the SW drain):
     * the prepared service-worker stream itself. The confirm passes
     * it into the `EnqueueRequest`, so the engine drains the
     * worker's stream instead of fetching the URL over plain HTTP.
     * Null unless [isServiceWorker].
     */
    val swPrepared: SwPreparedDrain? = null,
    /**
     * Lane F (VS Engine): the resolved playlist segments (video legs
     * only, when this target is an HLS/DASH video the VS Engine
     * resolved). Non-null = a playlist target: the confirm enqueues
     * `transferKind = PLAYLIST` with these segments (the engine
     * fetches them itself — the manifest URL is not the file). Null
     * = a normal direct download. B8 (CP-AUDIO): the companion audio
     * legs used to ride inside this list (video first, then audio)
     * and the join wrote both into one `.part` — they now ride in
     * [playlistAudioSegments] and the engine joins + muxes the pair.
     */
    val playlistSegments: List<PlaylistSegmentInput>? = null,
    /**
     * B8 (CP-AUDIO, P0-ENG-3): the companion audio legs for a
     * playlist target — the engine inserts them at the audio index
     * base, joins them into the `<part>.audio` leg, and muxes the
     * pair with the video leg. Null = the variant has no companion
     * audio (video-only — the old path, byte-identical).
     */
    val playlistAudioSegments: List<PlaylistSegmentInput>? = null,
    /**
     * B8 (CP-AUDIO, P1-VS-9): the picked variant declared a
     * companion audio track the resolver could not fetch or parse —
     * the editor warns that the download will have video only.
     * False for video-only variants (a clean resolve, never a
     * warning) and when the audio track resolved fine.
     */
    val audioFetchFailed: Boolean = false,
    /**
     * B18 (CP-VS-7, P2-VS-3): the resolved playlist had no
     * `#EXT-X-ENDLIST` — a live broadcast, so the segments are
     * only the current window and the download captures up to
     * now. The editor says so ("Live — captures up to now")
     * instead of presenting a partial file as complete. False
     * for VOD and for DIRECT targets (live is an HLS playlist
     * property).
     */
    val isLive: Boolean = false,
    /**
     * Lane F (VS Engine): the resolver's estimated total bytes for a
     * playlist target (variant bandwidth × duration) — for the
     * engine's space preflight ONLY, never shown as a total (the
     * editor's `sizeBytes` stays null for playlists). Null = unknown.
     */
    val estimatedTotalBytes: Long? = null,
    /**
     * Spec 025 Batch G1 (§10): the download row being refreshed —
     * the confirm replaces this row's URL instead of enqueuing.
     * Null = a fresh download.
     */
    val refreshDownloadId: Long? = null,
    /** The system-downloader checkbox (eligible direct files only, default OFF). */
    val systemDownload: Boolean = false,
    /** The hidden toggle — the row's `hidden`. */
    val hidden: Boolean = false,
    /**
     * Spec 025 Batch G1 (§10): the OLD folder for a refresh (the
     * editor pre-fills it) — null = the editor's default (Auto).
     * Only a refresh attachment sets it.
     */
    val folder: String? = null,
)

/** A page's permission request (camera / mic / location) — the Chrome-style prompt's content. */
data class PermissionRequestInfo(
    val host: String,
    val url: String,
    val permissions: List<com.dreamsofts.neodm.browser.SitePermission>,
    /** True for a location request (the geolocation callback); false for camera/mic. */
    val isGeolocation: Boolean = false,
    /** The geolocation origin (only for a location request). */
    val origin: String? = null,
)

/** A page's JS dialog (`alert` / `confirm` / `prompt`) — the native dialog's content. */
data class JsDialogInfo(
    val kind: JsDialogKind,
    val host: String,
    val message: String,
    /** The `prompt` default value (empty for alert/confirm). */
    val defaultValue: String = "",
)

enum class JsDialogKind { Alert, Confirm, Prompt }

/** A page's HTTP-auth sign-in request — the dialog's content. */
data class HttpAuthInfo(
    val host: String,
    val realm: String,
)

/** A just-closed tab offered back by the "Tab closed — Undo" snackbar (spec 021 A-18). */
data class ClosedTabUndo(val tab: BrowserTab)

/** A tab whose renderer process died — the "Aw, Snap!" card's content (spec 023 B-04). */
data class TabCrashedInfo(
    /** The crashed page's URL, or null when the tab never committed one. */
    val url: String?,
    /**
     * Spec 025 H (§13): false once the tab has crashed three times
     * since its last successful load — the card then offers no
     * Reload, only Close.
     */
    val canRetry: Boolean = true,
)

/** A page's SSL error — the interstitial's content (Chrome's shape). */
data class SslErrorInfo(
    val domain: String,
    val code: String,
    val message: String,
    /**
     * The full attempted URL (spec 023 B-02): a new tab whose load
     * died on the SSL error never committed a URL, so the omnibox
     * would show nothing — the interstitial keeps this URL visible
     * instead. Empty when the caller does not know it.
     */
    val url: String = "",
)

/** A blob download's progress (spec 021 A-17) — the row under the toolbar. */
data class BlobDownloadProgress(
    val filename: String,
    val phase: String,
    val percent: Int,
)

/** A blob download waiting for confirmation — the dialog's content. */
data class BlobConfirmInfo(
    val filename: String,
    val fileType: String,
    val size: String,
)

/** A detected Cloudflare challenge page — the UX-34 dialog's content (spec 025 Batch D). */
data class CloudflareIssueInfo(
    /** The challenge page's URL (the live preview loads it). */
    val url: String,
    /** The page title, when known. */
    val title: String,
)

/** A picked element awaiting confirm — the hide-element dialog's content (spec 025 Batch D, §19). */
data class HideElementConfirmInfo(
    /** The site the rule applies to. */
    val domain: String,
    /** The picked element's unique CSS selector. */
    val selector: String,
)

/**
 * Bridge from the v2 UI state to the real browser host
 * ([com.dreamsofts.neodm.neo.FulgurisBrowserHost]). Implemented by the host;
 * null in the engine-less preview, where NeoState falls back to its
 * local tab list. The coordinator sets [NeoState.browserBridge] when it
 * creates the host. Navigation itself flows through [NeoState.pageUrl];
 * the bridge owns tab identity, grouping, history and the WebView.
 */
interface BrowserHostBridge {
    /** Opens a tab (optionally at [url]) and returns the UI tab that mirrors it. */
    fun openTab(url: String?, incognito: Boolean): BrowserTab

    /**
     * Spec 025 UX-02: opens a tab at [url] WITHOUT switching to it
     * (the History screen's "open in background tab") — the current
     * page stays put; the tab list gains the new tab after the
     * current one. Returns the UI tab that mirrors it.
     */
    fun openTabInBackground(url: String, incognito: Boolean): BrowserTab

    /**
     * Spec 025 UX-02: shares an arbitrary URL (the History screen's
     * per-row "share") — the system share sheet, with [title] as the
     * subject when set. No-op when the URL is blank.
     */
    fun shareUrl(url: String, title: String?)

    /**
     * Spec 025 UX-02: copies an arbitrary URL to the clipboard (the
     * History screen's per-row "copy link"). No-op when blank.
     */
    fun copyLink(url: String)

    /** Closes the engine tab; returns false when unknown. */
    fun closeEngineTab(engineTabId: String): Boolean

    /** Switches to the engine tab; returns false when unknown. */
    fun switchEngineTab(engineTabId: String): Boolean

    /** Loads [url] in the current tab, opening one when there is none. */
    fun openOrLoadUrl(url: String)

    /**
     * Spec 025 H (§12): the user dismissed the tab-creation error
     * dialog — the host closes the browser when zero tabs remain.
     */
    fun onTabCreateFailedDismissed()

    /** Spec 025 H (§13): closes the browser from the crash card. */
    fun closeBrowser()

    /**
     * Spec 025 H (§14): the user chose "always ignore for this
     * site" on the SSL interstitial — the host persists the
     * per-site `ignoreSSLErrors` flag for [domain] and proceeds.
     */
    fun answerSslErrorAlwaysIgnore(domain: String)

    /** An ask-before-open-new-tab confirm was answered (true = open the tab). */
    fun answerOpenTabConfirm(allow: Boolean)

    /**
     * Groups the current tab into a new group; returns the grouped
     * engine tab id, or null when there is no current tab (spec 013,
     * A5 — the caller needs the id to create the group's metadata).
     */
    fun groupCurrentTab(): String?

    /**
     * Moves an engine tab to a group (or out of all groups when
     * [groupId] is null); false when the engine does not know the tab
     * (spec 013, A5).
     */
    fun setTabGroup(engineTabId: String, groupId: String?): Boolean

    /** Finds [query] on the current tab's page (spec 013, A5). */
    fun findInPage(query: String)

    /** Moves to the next match of the current find query (spec 013, A5). */
    fun findNext()

    /** Moves to the previous match of the current find query (spec 013, A5). */
    fun findPrevious()

    /** Clears the find highlight on the current tab (spec 013, A5). */
    fun clearFind()

    /** True when this device's WebView supports multi-profile incognito. */
    fun isIncognitoAvailable(): Boolean

    /** The user-visible reason incognito is unavailable (IncognitoManager, FR-406). */
    fun incognitoUnsupportedReason(): String

    /** Real clear-data: cookies, cache, WebStorage, form data, HTTP auth. See host KDoc for the browser.db gap. */
    fun clearBrowsingData(history: Boolean, cookies: Boolean, cache: Boolean): Boolean

    fun goBackCurrent(): Boolean
    fun goForwardCurrent(): Boolean
    fun reloadCurrent()
    fun setDesktopSite(enabled: Boolean)

    // ---- Recently closed / tab management (spec 015, §4) ----
    /** The recently closed tabs (most recent first) — kept by the host for the Undo snackbar restore; no screen lists them (closed pages live in History). */
    fun recentlyClosedTabs(): List<BrowserTab>

    /** Restores a closed tab (null = the most recent); returns the restored tab, or null when none. */
    fun restoreClosedTab(engineTabId: String?): BrowserTab?

    /** Opens the held blocked pop-up once (spec 021 B-09); false when none is held. */
    fun showBlockedPopup(): Boolean

    /** Persists a per-site pop-up exception for the held pop-up's site and opens it (spec 021 B-09). */
    fun allowPopupsForSite(): Boolean

    /** Drops the head held blocked pop-up (the snackbar's Dismiss). */
    fun dismissBlockedPopup()

    /**
     * Spec 025 Batch G1 (§9.1): opens the editor for a download the
     * ad-blocker blocked, bypassing the check (the snackbar's
     * "Allow" — the user's explicit override for this one download).
     */
    fun allowBlockedDownload(url: String)

    /**
     * Spec 025 §4 (SW trigger fix 2026-12-03, R-1): opens the
     * download editor for a link the user picked (long-press
     * menu). The host prepares the SW drain
     * FIRST when the tab's worker can serve the URL (installed +
     * controlling + same-origin, bounded by the bridge's 8 s
     * prepare deadline) and the editor opens with the drain
     * attached — a failed / timed-out prepare opens the plain
     * editor instead (HTTP fallback). Async: the editor opens once
     * the prepare resolves (or immediately when the worker cannot
     * serve the URL — the gate never delays a plain download).
     * [mimeType] / [sizeBytes] are the capture's, when known (they
     * tighten the prepare's `ready` validation); null = unknown.
     */
    fun openLinkDownloadEditor(url: String, mimeType: String?, sizeBytes: Long?)

    /**
     * Starts the hide-element picker on the current tab's page
     * (spec 025 Batch D, §19): the user taps an element to hide
     * it; the picked selector arrives as a confirm dialog.
     */
    fun startHideElementPicker()

    /** Stops the hide-element picker (the banner's Cancel). */
    fun stopHideElementPicker()

    /**
     * The user confirmed hiding an element: add the
     * `domain##selector` manual rule (Batch C's composer).
     */
    fun confirmHideElement(domain: String, selector: String)

    /** The user dismissed the hide-element confirm dialog. */
    fun dismissHideElementConfirm()

    /** Closes every tab (each goes to Recently closed). */
    fun closeAllTabs()

    /** Closes every incognito tab (never recorded in Recently closed). */
    fun closeAllIncognitoTabs()

    /** Duplicates a tab (same URL/title/profile/group); returns the copy, or null when unknown. */
    fun duplicateTab(engineTabId: String): BrowserTab?

    // ---- Page actions (spec 015, §4) ----
    /** Shares the current page (system share sheet). No-op when there is no page. */
    fun shareCurrentPage()

    /** Copies the current page's link to the clipboard. No-op when there is no page. */
    fun copyCurrentLink()

    /** Opens the current page in the external browser (ACTION_VIEW). No-op when there is no page. */
    fun openInExternalBrowser()

    /** Pins the current page to the home screen (a pinned shortcut) with the given name. No-op when there is no page. */
    fun addToHomeScreen(name: String)

    /** Opens the system print sheet for the current page (Save as PDF is a destination in it). No-op when there is no page. */
    fun printCurrentPage()

    /** The current tab's back/forward history + the index of the current page (long-press Back/Forward). */
    fun backForwardEntries(): Pair<List<com.dreamsofts.neodm.browser.NavHistoryEntry>, Int>

    /** Applies page darkening (follows the app theme — Chrome's behaviour). */
    fun setPageDarkMode(dark: Boolean)

    // ---- Page-request answers (spec 015, §4 — the host's dialog choices) ----
    /** The user's answer to a camera/mic permission prompt. */
    fun answerPermissionRequest(allow: Boolean, remember: Boolean)

    /** The user's answer to a location prompt. */
    fun answerGeolocation(allow: Boolean, remember: Boolean)

    /** The file picker's result (null = the user cancelled). */
    fun answerFileChooser(uris: List<String>?)

    /** A JS `alert` was acknowledged. */
    fun answerJsAlert()

    /** A JS `confirm` was answered. */
    fun answerJsConfirm(confirmed: Boolean)

    /** A JS `prompt` was answered (null = cancelled). */
    fun answerJsPrompt(value: String?)

    /** An HTTP-auth sign-in was answered (nulls = cancelled). */
    fun answerHttpAuth(username: String?, password: String?)

    /** A form resubmission was answered (false = do not resubmit). */
    fun answerFormResubmission(resubmit: Boolean)

    /** A non-http(s) URL was answered (true = open the external app). */
    fun answerExternalUrl(open: Boolean)

    /** An SSL error was answered (true = proceed anyway, this load only). */
    fun answerSslError(proceed: Boolean)

    /** An app-launch choice was answered (null = stay in the browser). */
    fun answerAppLaunch(chosen: com.dreamsofts.neodm.fulguris.AppLaunchOption?, remember: Boolean)

    /** A blob download was confirmed (false = cancel the fetch). */
    fun answerBlobDownloadConfirm(confirmed: Boolean)

    /** A blocked local file was answered (true = load it). */
    fun answerBlockedLocalFile(allow: Boolean)

    /** Hides the fullscreen custom view (the page's exit path). */
    fun hideFullscreen()
}

/**
 * Real shortcut destinations — full https URLs, never guessed hosts.
 * Keys are the shortcut names shown in BrowserScreen.
 */
val ShortcutUrls: Map<String, String> = mapOf(
    "Wikipedia" to "https://www.wikipedia.org",
    "Archive" to "https://archive.org",
    "GitHub" to "https://github.com",
    "F-Droid" to "https://f-droid.org",
    "SourceForge" to "https://sourceforge.net",
    "Mozilla" to "https://www.mozilla.org",
    "Ubuntu" to "https://ubuntu.com",
)

/**
 * Search-engine URL table. [EngineSettings.searchEngine] stores only an
 * id (default "google"); the home/search URLs live here, matching the
 * `search_engines` table's `%s` template shape (Omnibox.buildSearchUrl).
 * Only Google's template is proven by an existing test
 * (OmniboxTest.searchUrlSubstitutesTheQuery:
 * `https://www.google.com/search?q=%s`); the others are the engines'
 * public search endpoints in the same `%s` shape. Unknown ids fall back
 * to Google — the stored default — never to a fake URL.
 */
object SearchEngines {
    fun homeUrl(engineId: String): String = when (engineId.lowercase(Locale.US)) {
        "duckduckgo", "duck" -> "https://duckduckgo.com"
        "bing" -> "https://www.bing.com"
        "brave" -> "https://search.brave.com"
        "ecosia" -> "https://www.ecosia.org"
        else -> "https://www.google.com"
    }

    fun searchUrl(engineId: String, query: String): String {
        val encoded = URLEncoder.encode(query.trim(), "UTF-8")
        return when (engineId.lowercase(Locale.US)) {
            "duckduckgo", "duck" -> "https://duckduckgo.com/?q=$encoded"
            "bing" -> "https://www.bing.com/search?q=$encoded"
            "brave" -> "https://search.brave.com/search?q=$encoded"
            "ecosia" -> "https://www.ecosia.org/search?q=$encoded"
            else -> "https://www.google.com/search?q=$encoded"
        }
    }

    /** Typed input: a real URL (scheme added when missing) or a search for the query. */
    fun resolveInput(engineId: String, text: String): String {
        val trimmed = text.trim()
        return if (looksLikeUrl(trimmed)) {
            if (trimmed.startsWith("http://", true) || trimmed.startsWith("https://", true)) trimmed
            else "https://$trimmed"
        } else {
            searchUrl(engineId, trimmed)
        }
    }

    /** A dot and no spaces is a URL (the omnibox's typed-input rule — the single resolver lives here). */
    fun looksLikeUrl(text: String): Boolean {
        val t = text.trim()
        return t.contains('.') && !t.contains(' ')
    }
}

/**
 * Apna download engine is interface se connect karein (SETUP.md dekhein).
 * Engine apni progress NeoState.updateDownloads() se wapas UI ko deta hai.
 */
interface NeoEngine {
    fun start(url: String)
    fun pause(id: Long)
    fun resume(id: Long)

    /**
     * Starts a download with full session context (spec 016, §6 — the
     * download editor's Start: name / folder / parts + referrer /
     * user-agent / source). The default drops the extras and starts
     * the URL plainly, so existing implementors keep working.
     */
    fun startCapture(request: EnqueueRequest) {
        start(request.url)
    }

    /**
     * Spec 025 Batch G1 (§10): the expired-link refresh's confirm —
     * replaces the URL on the SAME row and resumes it. The default
     * is false (no row replaced), so existing implementors keep
     * working.
     *
     * Spec 025 §10 (final re-audit F-1, 2026-12-03): [swPrepared]
     * is the service-worker drain for a worker-served refreshed
     * link — the engine holds it and the resumed worker drains it
     * instead of fetching over HTTP. Null = a plain HTTP refresh.
     * The default drops it (a test double never holds one).
     */
    suspend fun replaceUrlAndResume(
        id: Long,
        newUrl: String,
        fileName: String,
        folder: String?,
        swPrepared: SwPreparedDrain? = null,
    ): Boolean = false

    /**
     * Spec 025 Batch G1 (UX-13/UX-14): the download-list bulk +
     * row actions (the v2 DownloadsScreen's menus). Defaults are
     * no-ops / empty, so existing implementors keep working; the
     * real engine delegates to [DownloadCommands] and toasts the
     * outcome (a file-op result is shown, never a stack trace).
     */
    fun removeFinished() {}
    /** Removes one row (files kept — FR-3.8-06); the list re-emits the real state either way. */
    fun removeDownload(id: Long) {}
    fun removeLeftoverParts() {}
    fun swapPriority(a: Long, b: Long) {}
    fun forceStart(id: Long) {}
    fun recheck(id: Long) {}
    fun renameFile(id: Long, newName: String) {}
    fun copyFile(id: Long) {}
    fun moveFile(id: Long, destinationFolder: String) {}
    fun exportLinks(ids: List<Long>) {}
    fun redownload(id: Long) {}
    /** The manual "Refresh link" (§10): opens the referer tab with the row's DownloadInfo attached. */
    fun refreshLinkManually(id: Long) {}
    /**
     * Spec 025 UX-15 (R-4, 2026-12-03): per-download scheduling in
     * the v2 list. The row menu's "Schedule" opens the dialog (the
     * engine loads the row's current schedule first); Save persists
     * + re-arms the scheduler; Remove clears it. Defaults are
     * no-ops, so existing implementors keep working.
     */
    fun openScheduleDialog(id: Long, fileName: String) {}
    fun saveSchedule(schedule: DownloadScheduleEntity) {}
    fun removeSchedule(downloadId: Long) {}
    fun pauseAll() {}
    fun resumeAll() {}
    /**
     * Spec 025 Batch G1 (§9 editor): the check-URL probe — a HEAD
     * probe of the URL without creating a row. True when the probe
     * succeeds (the link answers); false when it fails or the probe
     * is unavailable. The default is false.
     */
    suspend fun probeUrl(url: String): Boolean = false
}

const val SAMPLE_URL = "https://files.example.com/Hunza_Trip_4K.mp4"

/** DEMO preview only: the mobile line shows this share of a running
 *  row's rate so both legend lines animate in the preview. It is a
 *  preview visualization, NOT dual-connection — production data is
 *  never split (see [aggregateSpeed]). */
const val DEMO_MOBILE_SHARE: Float = 0.38f

/** Spec 013 (omnibox): session-history cap — newest 100 pages only. */
const val MAX_VISITED_PAGES: Int = 100

/**
 * The persisted history cap (spec 021 B-01): the History screen is an
 * archive, not the omnibox's working set — it keeps up to 1000 entries
 * / 90 days. The session list ([MAX_VISITED_PAGES], the omnibox's
 * source) stays at 100 so the omnibox never scans a huge list.
 */
const val MAX_HISTORY_ENTRIES: Int = 1000

/** The smallest history cap the limit dialog offers (spec 025 UX-02). */
const val HISTORY_LIMIT_MIN: Int = 100

/** History older than this is dropped (spec 021 B-01 — Chrome keeps ~90 days). */
const val HISTORY_RETENTION_MS: Long = 90L * 24 * 60 * 60 * 1000

/** One visited page in this browser session (spec 013, omnibox). */
data class VisitedPage(
    val url: String,
    val title: String,
    val visitedAt: Long,
)

/** One user-added browser shortcut (spec 013, shortcut editor). */
data class CustomShortcut(
    val name: String,
    val url: String,
)

/**
 * One browser tab group (spec 013, A5): a named, coloured set of tabs.
 * The engine stores the assignment (`TabManager.setGroup`, the tab's
 * `groupId`); this is the group's display metadata (name + colour).
 * Groups are session-only — the tab→group assignment lives in the
 * engine, the names live here. Colours are NeoDM accent hexes.
 */
data class TabGroup(
    val id: String,
    val name: String,
    val colorHex: Long,
)

/**
 * UI ki saari state yahan hai.
 * @param engine null ho to DEMO mode (sample downloads, fake progress).
 *               Engine dein to list khali shuru hoti hai aur actions engine ko jate hain.
 *
 * Browser wiring: [browserBridge] is the real browser host (set by
 * the coordinator); the `on*` callbacks are the real hooks (set by
 * the coordinator). When a bridge/callback is null the UI degrades
 * to an honest message instead of a fake value.
 */
@Stable
class NeoState(private val engine: NeoEngine? = null) {
    private var nextId = 100L

    val isDemo: Boolean get() = engine == null

    val downloads = mutableStateListOf<Download>().apply { if (engine == null) addAll(sampleDownloads()) }

    private fun sampleDownloads() = listOf(
        // B1 (P1-BRW-1): demo rows carry a real total + downloaded
        // bytes, so the row renders "522 MB / 842 MB" — a demo row
        // without a total would read "0 MB" at 62%.
        Download(1, "Hunza_Trip_4K.mp4", "MP4", 842f, 62f, DlStatus.Running, 5.6f, downloadedBytes = 522_000_000, totalBytes = 842_000_000),
        Download(2, "ubuntu-24.04-desktop.iso", "ISO", 5800f, 31f, DlStatus.Running, 6.8f, downloadedBytes = 1_798_000_000, totalBytes = 5_800_000_000),
        Download(3, "Dataset_Part1.zip", "ZIP", 320f, 18f, DlStatus.Running, 3.1f, downloadedBytes = 58_000_000, totalBytes = 320_000_000),
        Download(4, "Lecture_Notes_Week5.pdf", "PDF", 14f, 45f, DlStatus.Paused, downloadedBytes = 6_000_000, totalBytes = 14_000_000),
        Download(5, "Podcast_Episode_42.mp3", "MP3", 68f, 12f, DlStatus.Waiting, downloadedBytes = 8_000_000, totalBytes = 68_000_000),
        Download(6, "Project_Assets.zip", "ZIP", 210f, 100f, DlStatus.Done, downloadedBytes = 210_000_000, totalBytes = 210_000_000),
    )

    /** Real browser host; null in the engine-less preview. Set by the coordinator. */
    var browserBridge: BrowserHostBridge? = null

    val tabs = mutableStateListOf(
        BrowserTab(1, "New tab"), BrowserTab(2, "Wikipedia", url = ShortcutUrls.getValue("Wikipedia")),
        BrowserTab(3, "Ubuntu downloads", url = ShortcutUrls.getValue("Ubuntu")),
    )

    var navTab by mutableStateOf(NavTab.Browser)
        private set
    var filter by mutableStateOf(DlFilter.All)
    /** Wi-Fi transport is available (from NetworkAvailabilitySource). */
    var wifiAvailable by mutableStateOf(false)
    /** Cellular transport is available (from NetworkAvailabilitySource). */
    var cellularAvailable by mutableStateOf(false)
    /** The active/default network is Wi-Fi (false = cellular or none). */
    var activeIsWifi by mutableStateOf(false)
    /** The active network reports roaming (false when no network). */
    var isRoaming by mutableStateOf(false)
    /**
     * The transport actually carrying traffic (Bug 2 Phase A, spec
     * 016 §7), derived from the real network state: Wi-Fi when the
     * default network is Wi-Fi, cellular when the default is not
     * Wi-Fi but a cellular network is up, NONE when neither is
     * available. The panel attributes the engine's single live rate
     * to this transport — it never splits the rate.
     */
    val activeTransport: ActiveTransport
        get() = resolveActiveTransport(activeIsWifi, cellularAvailable)
    var themeMode by mutableStateOf(ThemeMode.Auto)
    var liteMode by mutableStateOf(false)
    // Settings (persisted in EngineSettings via NeoSettingsSync).
    var pauseOnMobile by mutableStateOf(true)
    var adBlock by mutableStateOf(true)
    /**
     * The §7 ad-block engine's controller (spec 025 Batch C): the
     * Settings → Ad-blocker screen drives the engine through this
     * (lists, manual rules, whitelist, maintenance actions). Set by
     * the browser host at startup; null until the host exists.
     */
    var adBlockController: AdBlockController? = null
    /** Blocked resources on the current tab's page (§7.5 counter, refreshed by the host). */
    var currentPageBlockedCount by mutableStateOf(0)
    var httpsOnly by mutableStateOf(true)
    /** Data saver (spec 021 B-06) — persisted in EngineSettings.dataSaverEnabled. */
    var dataSaver by mutableStateOf(false)
    /** Do-Not-Track header (spec 021 B-06) — persisted in EngineSettings.dntEnabled. */
    var dntEnabled by mutableStateOf(false)
    /** Restore open tabs on startup (spec 025 H §12) — persisted in EngineSettings.restoreTabsOnStartup. */
    var restoreTabsOnStartup by mutableStateOf(true)
    /**
     * Spec 025 UX-11: the navigation-gesture override, per edge —
     * whether a top-to-bottom swipe from that edge goes back (left)
     * / forward (right), and the gesture height in dp (0 = off for
     * that edge). Defaults: on, 200 dp. Persisted in EngineSettings.
     */
    var gestureLeftTopToBottom by mutableStateOf(true)
    var gestureLeftHeightDp by mutableStateOf(200)
    var gestureRightTopToBottom by mutableStateOf(true)
    var gestureRightHeightDp by mutableStateOf(200)
    /** Global Privacy Control header (spec 021 B-06) — persisted in EngineSettings.gpcEnabled. */
    var gpcEnabled by mutableStateOf(false)
    /** Safe Browsing (spec 021 B-06) — persisted in EngineSettings.safeBrowsingEnabled. */
    var safeBrowsing by mutableStateOf(true)
    /**
     * Search suggestions (spec 022 B-06; default ON since spec 023
     * B-05 — Chrome parity: Chrome shows suggestions by default).
     * Persisted in EngineSettings.searchSuggestEnabled. The Settings
     * toggle ("Search suggestions") turns it off; a keystroke never
     * leaves the device while it is off.
     */
    var searchSuggestEnabled by mutableStateOf(true)
    /**
     * Smart download (spec 025 G2 §11): resume the downloads killed
     * mid-flight when the device reboots / the engine restarts.
     * Persisted in EngineSettings.smartDownload (default ON).
     */
    var smartDownload by mutableStateOf(true)
    /**
     * Clipboard capture (spec 025 G2 §11): offer a download when a
     * URL is copied while the app is in the foreground.
     * Persisted in EngineSettings.clipboardCapture (default OFF).
     */
    var clipboardCapture by mutableStateOf(false)
    /**
     * Pause on battery saver (spec 025 G2 §11): pause running
     * downloads when the system power-save mode turns on.
     * Persisted in EngineSettings.pauseOnBatterySaver (default OFF).
     */
    var pauseOnBatterySaver by mutableStateOf(false)
    /**
     * Search-suggest fetcher override (tests only) — null = the real
     * network fetch (`SearchSuggest.fetch` in the omnibox). Follows
     * the same hook pattern as [onVoiceSearchRequest]: production
     * never sets it.
     */
    var searchSuggestFetcher: ((engineId: String, query: String) -> List<String>)? = null
    /**
     * Global text-size offset (spec 021 B-06): textZoom = textScale
     * + 50. Default 50 (100%). Persisted in
     * EngineSettings.browserTextSize; per-site textZoom (A-16)
     * overrides it.
     */
    var textScale by mutableStateOf(50)
    /**
     * Homepage URL (spec 021 B-06) — persisted in
     * EngineSettings.homepageUrl. Null = the New Tab page (the Home
     * button shows the NTP); a URL loads that page instead.
     */
    var homepageUrl by mutableStateOf<String?>(null)
        private set
    /** Warn before starting a download on mobile data (Beta, real). */
    var warnBeforeData by mutableStateOf(true)
    /** Stop downloads on roaming (Beta, real). */
    var stopOnRoaming by mutableStateOf(true)
    /** Ask before removing a download (Beta, real). */
    var askBeforeRemove by mutableStateOf(true)
    /** Spec 025 Batch G1 (§9): the global skip-editor preference — a browser download starts directly without the editor. */
    var skipDownloadEditorGlobal by mutableStateOf(false)
    /** Spec 025 §4/§9 (gap fix 2026-12-03, Gap 14): the blocked-download notice preference — the ad-blocker's 3000 ms snackbar shows only when this is on (1DM's `m9176(2)` gate). Default true. */
    var showBlockedDownloadNotice by mutableStateOf(true)
    /** Spec 025 Batch G1 (UX-10): show the aggregate progress at the bottom of the Downloads list. */
    var showDownloadProgressAtBottom by mutableStateOf(false)
    /** Spec 025 Batch G1 (UX-10): show the floating download button on the Downloads list. */
    var showFloatingDownloadButton by mutableStateOf(false)
    /** Spec 025 Batch G1 (UX-21): the battery-optimization prompt was dismissed with "Don't show again". */
    var batteryPromptDismissed by mutableStateOf(false)
    /** Spec 025 Batch G1 (UX-22): the SAF download folder's tree URI (null = none granted). */
    var safDownloadFolderUri by mutableStateOf<String?>(null)
    /** Spec 025 Batch G1 (§9 editor): the two saved folders the editor's toggle switches between. */
    var downloadFolderPrimary by mutableStateOf<String?>(null)
    var downloadFolderSecondary by mutableStateOf<String?>(null)
    /** Spec 025 Batch G1 (§9 editor): the folder history (most recent first, at most 10). */
    var folderHistory by mutableStateOf<List<String>>(emptyList())
    /** Records a folder the editor saved a download into (the history's source). */
    fun recordFolderUsed(folder: String) {
        val clean = folder.trim()
        if (clean.isEmpty()) return
        folderHistory = (listOf(clean) + folderHistory.filter { it != clean }).take(10)
    }
    /** Daily mobile-data cap, bytes. Null = no cap (Beta, real). */
    var dailyCapBytes by mutableStateOf<Long?>(null)
    /** Mobile-data bytes used today (Beta, real; sampled while the UI is alive). */
    var dailyCapUsedBytes by mutableStateOf(0L)
    /** Today's mobile usage has reached the cap (Beta, real). */
    var dailyCapReached by mutableStateOf(false)
    /** A download is waiting for the "use mobile data?" confirmation. Null = none. */
    var pendingWarnUrl by mutableStateOf<String?>(null)
        private set
    /**
     * Overflow queue for the warn-before-data dialog (phone-failure
     * UX audit, 2026-12-03): bulk import / batch download parks one
     * URL per link, and the single [pendingWarnUrl] slot used to be
     * overwritten by each next link — confirming started only the
     * last link and silently dropped the rest. Confirming the dialog
     * starts the head URL plus every queued URL.
     */
    var pendingWarnUrlQueue by mutableStateOf<List<String>>(emptyList())
        private set
    // ---- Storage permission (Beta Bug 3, Fulguris shape) ----
    /** The device API level (set by the host at startup; 0 = unknown, never gates). */
    var deviceApiLevel by mutableStateOf(0)
    /** Storage permission granted (API 29–32 only; resolved at startup by the host). */
    var storageGranted by mutableStateOf(false)
    /** A download start held while the storage permission is requested. Null = none. */
    var pendingStorageUrl by mutableStateOf<String?>(null)
        private set
    /** A capture download held while the storage permission is requested. Null = none. */
    var pendingStorageCapture by mutableStateOf<EnqueueRequest?>(null)
        private set
    /**
     * An editor open held while the storage permission is
     * requested (Flow 3): the permission is asked once, at first
     * download, BEFORE the editor — never mid-flow. The held
     * re-open runs on grant (see [onStoragePermissionResult]);
     * an explicit abandon drops it (see
     * [abandonHeldStorageStart]). A plain var (not state): the
     * host's launcher only reads the counter.
     */
    private var pendingStorageEditor: (() -> Unit)? = null
    /** The storage rationale dialog is visible (denied once — explain, then re-ask). */
    var storageRationaleVisible by mutableStateOf(false)
        private set
    /** The "open Settings" dialog is visible (denied twice / permanently denied). */
    var storageSettingsVisible by mutableStateOf(false)
        private set
    /** Storage permission denials so far (drives rationale -> settings). */
    var storageDenials by mutableStateOf(0)
        private set
    /** Launch counter the host observes to fire the permission request. */
    var storageLaunchRequest by mutableStateOf(0)
        private set
    /** A download is waiting for the "remove?" confirmation. Null = none. */
    var pendingRemoveId by mutableStateOf<Long?>(null)
        private set
    /**
     * Remove confirmation hook (set by MainActivity): called with the
     * download id when the user confirms a removal. The UI asks
     * first (askBeforeRemove); this hook does the actual removal.
     */
    var onRemoveConfirmed: ((Long) -> Unit)? = null

    /**
     * User flips "Pause on mobile data": the Wi-Fi-only rule. The
     * sync persists it to EngineSettings.wifiOnlyGlobal.
     */
    fun applyPauseOnMobile(enabled: Boolean) {
        pauseOnMobile = enabled
    }

    /**
     * B17 (CP-BRW-3, P2-BRW-4): the USER flip of the Wi-Fi-only
     * rule (the Settings rows) — applies the rule and confirms
     * what happened to the rows, because the flip used to park /
     * re-drive rows with no toast, no count, nothing. Only
     * cellular carries a park: on Wi-Fi nothing stops, so the
     * confirmation says so instead of naming a count that never
     * happened. The settings sync uses [applyPauseOnMobile]
     * (silent): it fires on every load and must never toast.
     */
    fun flipPauseOnMobile(enabled: Boolean) {
        applyPauseOnMobile(enabled)
        if (enabled) {
            val running = if (activeTransport == ActiveTransport.CELLULAR) {
                downloads.count { it.status == DlStatus.Running }
            } else {
                0
            }
            toast(
                if (running > 0) {
                    "Paused $running download${if (running == 1) "" else "s"}"
                } else {
                    "Wi-Fi only on"
                },
            )
        } else {
            val parked = downloads.count {
                it.status == DlStatus.Waiting && it.errorReason == "WIFI_ONLY"
            }
            toast(
                if (parked > 0) {
                    "Resuming $parked download${if (parked == 1) "" else "s"}"
                } else {
                    "Wi-Fi only off"
                },
            )
        }
    }

    /** User flips "Resume after reboot" (spec 025 G2 §11). */
    fun applySmartDownload(enabled: Boolean) {
        smartDownload = enabled
    }

    /** User flips "Clipboard capture" (spec 025 G2 §11). */
    fun applyClipboardCapture(enabled: Boolean) {
        clipboardCapture = enabled
    }

    /** User flips "Pause on battery saver" (spec 025 G2 §11). */
    fun applyPauseOnBatterySaver(enabled: Boolean) {
        pauseOnBatterySaver = enabled
    }

    /**
     * Spec 017 (§2): one debug-log line per real network change.
     * Called after every network change; the last-logged tuple
     * deduplicates it — a change with no new state logs nothing.
     */
    private var lastLoggedNetwork: String? = null

    /** Logs one line per real network change (see above). */
    fun noteNetworkChange() {
        val summary = "wifi=$wifiAvailable cellular=$cellularAvailable " +
            "active=$activeTransport roaming=$isRoaming"
        if (summary == lastLoggedNetwork) return
        lastLoggedNetwork = summary
        NeoLog.i(LogTags.NETWORK, "Network: $summary")
    }

    /** Start the remove flow for [id] (asks first when askBeforeRemove is ON, else removes now). */
    fun requestRemove(id: Long) {
        // CI-fix-32 (F13): run-7 proof — the Detail screen's Remove tap
        // lands here; the dialog composing is logged in
        // RemoveDownloadDialog, the confirm/cancel below.
        NeoLog.i(LogTags.UI, "Remove requested id=$id askBeforeRemove=$askBeforeRemove")
        if (!askBeforeRemove) {
            onRemoveConfirmed?.invoke(id)
            return
        }
        pendingRemoveId = id
    }

    /** The user confirmed the pending removal: run the hook, clear the dialog. */
    fun confirmRemove() {
        NeoLog.i(LogTags.UI, "Remove confirmed id=$pendingRemoveId")
        pendingRemoveId?.let { onRemoveConfirmed?.invoke(it) }
        pendingRemoveId = null
    }

    /** The user cancelled the pending removal. */
    fun cancelRemove() {
        NeoLog.i(LogTags.UI, "Remove cancelled id=$pendingRemoveId")
        pendingRemoveId = null
    }

    // ---- Browser page state (written by NeoBrowser, read by the overlays) ----
    /** Real load progress 0..1 from WebChromeClient; 0 = no bar. */
    var pageProgress by mutableStateOf(0f)

    /**
     * Pull-to-refresh is active (spec 021 C-02 — DECISION: keep).
     * True only while a refresh started by a pull gesture is in
     * flight. It is deliberately NOT derived from [pageProgress]:
     * the old `pageProgress in (0, 1)` coupling showed the refresh
     * spinner on EVERY page load, even a plain navigation. The host
     * clears this when the load finishes (progress 100) or errors.
     * The gesture itself is scoped by nested scroll: the wrapper
     * only sees overscroll the WebView does not consume, so a page
     * with its own pull-to-refresh consumes the gesture first.
     */
    var isPullRefreshing by mutableStateOf(false)
    var canGoBack by mutableStateOf(false)
    var canGoForward by mutableStateOf(false)
    var desktopSite by mutableStateOf(false)
    /**
     * A blob download in progress (spec 021 A-17): the filename, the
     * phase ("Downloading" while the page's blob is read, "Saving"
     * while the bytes are written), and the percent 0–100. Null = no
     * blob download in progress — the row under the toolbar hides.
     */
    var blobDownloadProgress by mutableStateOf<BlobDownloadProgress?>(null)

    /**
     * Spec 021 (B-11): the in-browser download progress row reads
     * this, not the full list — the most recently started download
     * still running (the engine's list is newest-first), and how
     * many are running at all. A derived `val` on the
     * `mutableStateListOf`, so the row recomposes as progress moves.
     */
    val activeDownload: Download?
        get() = downloads.firstOrNull { it.status == DlStatus.Running }
    val activeDownloadCount: Int
        get() = downloads.count { it.status == DlStatus.Running }
    // ---- Browser state (spec 016 — single screen, tab drawer, capture flow) ----
    /** The engine tab id of the current tab (set by the host on every sync — the drawer highlights it). */
    var currentTabEngineId by mutableStateOf<String?>(null)
        private set

    /** The current browser tab (null when no tab is current). */
    val currentBrowserTab: BrowserTab?
        get() = tabs.firstOrNull { it.engineTabId == currentTabEngineId }

    /** The link a long-press opened the context menu for (null = menu closed). */
    var linkMenuUrl by mutableStateOf<String?>(null)
        private set

    /** The media the download editor is editing (null = editor closed). */
    var downloadEditorTarget by mutableStateOf<DownloadEditorTarget?>(null)
        private set

    // ---- VS Engine picker state (Lane F, 2026-12-09) ----
    // Backing field is private so the public getter + setVsVideos()
    // do not clash on the JVM: a `var vsVideos` with `private set`
    // plus an explicit `fun setVsVideos` both generate
    // setVsVideos(Ljava/util/List;)V. The getter reads the State
    // delegate, so Compose still recomposes on change.
    private var _vsVideos by mutableStateOf<List<VsVideo>>(emptyList())

    /** The current tab's detected videos (written by the host, which
     * collects the tab's `VsRegistry.videos`). Empty = no videos on
     * this page (the floating Videos chip hides then). */
    val vsVideos: List<VsVideo>
        get() = _vsVideos

    /** Sets the current tab's detected videos (host only). */
    fun setVsVideos(videos: List<VsVideo>) {
        _vsVideos = videos
    }

    /**
     * B17 (CP-BRW-3, P2-BRW-3): the dismissed Videos-chip
     * signature. The chip is dismissible; the dismissal is keyed
     * by the detected set's group keys, so a new video on the tab
     * — or a tab switch, which re-sets the list — shows the chip
     * again. Null = never dismissed.
     */
    var vsChipDismissedSignature: String? by mutableStateOf(null)
        private set

    /** The detected set's identity for the chip dismissal (group keys are the per-video identity). */
    fun vsVideosSignature(): String = _vsVideos.joinToString("|") { it.groupKey }

    /** Dismisses the floating Videos chip for the currently detected set. */
    fun dismissVsChip() {
        vsChipDismissedSignature = vsVideosSignature()
    }

    /** The videos picker sheet is open. */
    var vsPickerOpen by mutableStateOf(false)
        private set

    /** The video whose quality variants the picker is showing (null = the list). */
    var vsSelectedVideo by mutableStateOf<VsVideo?>(null)
        private set

    /** The variant currently resolving (null = none resolving). */
    var vsResolvingStream by mutableStateOf<VsStream?>(null)
        private set

    /** Resolve a picked variant into a download (set by the host — runs in hostScope). */
    var onVsVariantPicked: ((VsStream) -> Unit)? = null

    /** Opens the videos picker on the list (the variant list resets). */
    fun openVsPicker() {
        vsSelectedVideo = null
        vsPickerOpen = true
    }

    /** Closes the videos picker (and its variant list). */
    fun closeVsPicker() {
        vsPickerOpen = false
        vsSelectedVideo = null
    }

    /** Shows one video's quality variants (null = back to the list). */
    fun selectVsVideo(video: VsVideo?) {
        vsSelectedVideo = video
    }

    /** The user tapped a variant — hand it to the host for resolve → editor. */
    fun pickVsVariant(stream: VsStream) {
        // B22 (silence audit): one resolve at a time. The picker
        // only disables the resolving row, so a second variant tap
        // used to start a parallel resolve whose editor silently
        // replaced the first one's. The spinner on the resolving
        // row is the feedback; the extra tap is ignored.
        if (vsResolvingStream != null) return
        val picked = onVsVariantPicked
        if (picked == null) {
            // B22 (silence audit): no host hook wired — the old code
            // marked the variant resolving and invoked nothing, so
            // the picker spun forever with no feedback. Clear the
            // state and name the failure like the host's own
            // wiring-missing toast.
            vsResolvingStream = null
            toast("Couldn't load this video — check your connection and try again")
            return
        }
        vsResolvingStream = stream
        picked(stream)
    }

    /** The resolve finished (editor open or failed) — clear the resolving state. */
    fun clearVsResolving() {
        vsResolvingStream = null
    }

    /** A main-frame load failed (null = no error showing) — shown instead of a blank page. */
    var pageError by mutableStateOf<PageErrorInfo?>(null)
        private set

    /** The current tab's WebView user agent (the download editor's session header). */
    var browserUserAgent by mutableStateOf<String?>(null)

    /** Favicons by engine tab id (from the engine's `onReceivedIcon`). */
    val tabFavicons = mutableStateMapOf<String, ImageBitmap>()

    /** Page thumbnails by engine tab id (PixelCopy after page load — best effort, missing = letter tile). */
    val tabThumbnails = mutableStateMapOf<String, ImageBitmap>()

    /**
     * Favicons by page URL (spec 019 §4 — the NTP shortcuts resolve
     * a page's favicon through the host's [FaviconModel]; a missing
     * entry means "not resolved yet" and the tile shows its
     * first-letter fallback meanwhile). Filled by the coordinator's
     * [onRequestUrlFavicon] hook.
     */
    val urlFavicons = mutableStateMapOf<String, ImageBitmap>()

    /**
     * Ask the host to resolve a favicon for [url] (no-op when the
     * hook is unset or the URL is already resolved — the UI calls
     * this lazily for the tiles it shows). Set by the coordinator.
     */
    var onRequestUrlFavicon: ((url: String, title: String) -> Unit)? = null

    /** Resolves [url]'s favicon into [urlFavicons] (once per URL). */
    fun requestUrlFavicon(url: String, title: String = "") {
        if (url.isBlank() || urlFavicons.containsKey(url)) return
        onRequestUrlFavicon?.invoke(url, title)
    }

    /**
     * B18 (CP-VS-7, P2-VS-2): video posters by thumbnail URL —
     * the picker tile's image, keyed by the poster's own URL
     * (one poster per URL, shared by every row that shows it).
     * Filled by the [onRequestVsPoster] hook; a missing entry
     * means "not loaded yet" and the tile shows the Play icon
     * meanwhile (a failed load leaves no entry, never an error).
     */
    val vsPosterBitmaps = mutableStateMapOf<String, ImageBitmap>()

    /**
     * Ask the host to load a poster for [url] (no-op when the hook
     * is unset or the URL is already loaded — the UI calls this
     * lazily for the tiles it shows). Set by the coordinator; the
     * referer/user agent are the tab's, so hotlink-gated posters
     * resolve like the page's own images. Mirrors
     * [onRequestUrlFavicon].
     */
    var onRequestVsPoster: ((url: String, referer: String?, userAgent: String?) -> Unit)? = null

    /** Loads [url]'s poster into [vsPosterBitmaps] (once per URL). */
    fun requestVsPoster(url: String, referer: String? = null, userAgent: String? = null) {
        if (url.isBlank() || vsPosterBitmaps.containsKey(url)) return
        onRequestVsPoster?.invoke(url, referer, userAgent)
    }

    /** Copy an arbitrary link (set by the host — the link menu's Copy). */
    var onCopyLink: ((String) -> Unit)? = null

    /** Share an arbitrary link (set by the host — the link menu's Share). */
    var onShareLink: ((String) -> Unit)? = null

    /** A capture download waiting for the "use mobile data?" confirmation. Null = none. */
    var pendingWarnCapture by mutableStateOf<EnqueueRequest?>(null)
        private set

    /** The host synced the current tab (id + user agent) — called from the host's tab sync. */
    fun setCurrentTab(engineTabId: String?, userAgent: String?) {
        currentTabEngineId = engineTabId
        browserUserAgent = userAgent
    }

    // ---- Coordinator hooks (real backends; null = honest fallback, never a fake value) ----
    /** Open the extractor quality picker for a playlist/page URL (Extractor route). */
    var onOpenExtractor: ((String) -> Unit)? = null
    /** Choosable search engine id from EngineSettings.searchEngine (default "google"). Set by the coordinator. */
    var searchEngineId by mutableStateOf("google")

    /** The current engine's display name ("Google", "Bing", …) — the omnibox placeholder's engine word. */
    fun searchEngineName(): String =
        searchEngineOptions.firstOrNull { it.first == searchEngineId }?.second ?: "Google"

    // ---- Omnibox session history (spec 013, A1) ----
    /**
     * Pages visited in this browser session, newest first (capped at
     * [MAX_VISITED_PAGES]). This is the omnibox's history source: real
     * pages the user actually opened, recorded by the browser host on
     * every page load. The same visit is also appended to the persisted
     * [history] (spec 013, A5) — the session list is the fast in-memory
     * view, the persisted list is the History screen's source.
     */
    val visitedPages = mutableStateListOf<VisitedPage>()

    /**
     * Records a page load in the session history (dedupe by URL, newest first).
     * Spec 021 A-02: incognito visits are never recorded — the tab's
     * incognito state is passed in by the host, and an incognito visit
     * leaves no entry in `visitedPages`, the persisted `history`, or
     * (via `onHistoryChange`) the `HistoryStore`, so it can never
     * surface in History or omnibox suggestions.
     */
    fun recordVisit(url: String, title: String?, incognito: Boolean = false) {
        if (incognito) return
        val clean = url.trim()
        if (clean.isEmpty() || clean == "about:blank") return
        val label = title?.takeIf { it.isNotBlank() } ?: hostOf(clean) ?: clean
        visitedPages.removeAll { it.url == clean }
        visitedPages.add(0, VisitedPage(clean, label, System.currentTimeMillis()))
        while (visitedPages.size > MAX_VISITED_PAGES) visitedPages.removeAt(visitedPages.lastIndex)
        // A5: the same visit goes to the persisted history (dedupe by URL).
        // Spec 021 B-01: the archive keeps up to MAX_HISTORY_ENTRIES /
        // HISTORY_RETENTION_MS — the session cap above is the omnibox's
        // working set, not the archive's.
        val now = System.currentTimeMillis()
        history.removeAll { it.url == clean }
        history.add(0, com.dreamsofts.neodm.neo.HistoryEntry(clean, label, now))
        history.removeAll { now - it.visitedAt > HISTORY_RETENTION_MS }
        while (history.size > historyLimitEntries) history.removeAt(history.lastIndex)
        onHistoryChange?.invoke(history.toList())
    }

    /**
     * Omnibox suggestions for [query], ranked by the proven
     * [rankSuggestions] (feature-browser): session history first by
     * frecency, then the shortcut table (built-ins + customs). Empty
     * query = no suggestions. The query itself is never suggested —
     * the user submits it with Go.
     */
    fun omniboxSuggestions(query: String): List<com.dreamsofts.neodm.browser.Suggestion> {
        val history = visitedPages.map {
            com.dreamsofts.neodm.browser.HistoryEntry(it.url, it.title, 1, it.visitedAt)
        }
        val bookmarks = allShortcuts().map {
            com.dreamsofts.neodm.browser.BookmarkEntry(it.second, it.first)
        }
        return com.dreamsofts.neodm.browser.rankSuggestions(query, history, bookmarks, limit = 8)
    }

    // ---- Custom shortcuts (spec 013, A2) ----
    /** User-added shortcuts (persisted by the coordinator via ShortcutStore). */
    val customShortcuts = mutableStateListOf<CustomShortcut>()

    /** Built-in + custom shortcuts as (name, url) pairs, in display order. */
    fun allShortcuts(): List<Pair<String, String>> {
        val out = ArrayList<Pair<String, String>>(ShortcutUrls.size + customShortcuts.size)
        ShortcutUrls.forEach { (name, url) -> out += name to url }
        customShortcuts.forEach { out += it.name to it.url }
        return out
    }

    /** Persists the custom list through the coordinator hook (no-op when unset). */
    var onCustomShortcutsChange: ((List<CustomShortcut>) -> Unit)? = null

    /** Loads the persisted custom shortcuts (called once by the coordinator at startup). */
    fun setCustomShortcuts(list: List<CustomShortcut>) {
        customShortcuts.clear()
        customShortcuts.addAll(list)
    }

    /** Adds a custom shortcut (name + valid URL); false when invalid or the name is taken. */
    fun addCustomShortcut(name: String, url: String): Boolean {
        val cleanName = name.trim()
        val cleanUrl = url.trim()
        if (cleanName.isEmpty() || !isWebLink(cleanUrl)) return false
        if (allShortcuts().any { it.first.equals(cleanName, ignoreCase = true) }) return false
        customShortcuts.add(CustomShortcut(cleanName, cleanUrl))
        onCustomShortcutsChange?.invoke(customShortcuts.toList())
        return true
    }

    /** Removes a custom shortcut by name; built-ins are never removable. */
    fun removeCustomShortcut(name: String) {
        if (customShortcuts.removeAll { it.name == name }) {
            onCustomShortcutsChange?.invoke(customShortcuts.toList())
        }
    }

    // ---- Bookmarks (spec 013, A5) ----
    /** The user's saved pages, newest first (persisted by the coordinator via BookmarkStore). */
    val bookmarks = mutableStateListOf<com.dreamsofts.neodm.neo.Bookmark>()

    /** True while the Bookmarks screen overlay is open. */
    var bookmarksOpen by mutableStateOf(false)

    /** Persists the bookmark list through the coordinator hook (no-op when unset). */
    var onBookmarksChange: ((List<com.dreamsofts.neodm.neo.Bookmark>) -> Unit)? = null

    /** Loads the persisted bookmarks (called once by the coordinator at startup). */
    fun setBookmarks(list: List<com.dreamsofts.neodm.neo.Bookmark>) {
        bookmarks.clear()
        bookmarks.addAll(list)
    }

    /** True when [url] is bookmarked (used by the omnibox star). */
    fun isBookmarked(url: String?): Boolean {
        val clean = url?.trim().orEmpty()
        if (clean.isEmpty()) return false
        return bookmarks.any { it.url == clean }
    }

    /** Saves the current page as a bookmark; false when there is no page or it is already saved. */
    fun addBookmarkCurrent(): Boolean {
        val url = pageUrl?.trim().orEmpty()
        if (url.isEmpty() || url == "about:blank") return false
        if (isBookmarked(url)) return false
        val title = tabs.firstOrNull { it.url == url }?.title
            ?.takeIf { it.isNotBlank() && it != "New tab" }
            ?: hostOf(url) ?: url
        bookmarks.add(0, com.dreamsofts.neodm.neo.Bookmark(url, title, System.currentTimeMillis()))
        onBookmarksChange?.invoke(bookmarks.toList())
        return true
    }

    /** Removes the bookmark for [url]; no-op when it was not saved. */
    fun removeBookmark(url: String) {
        if (bookmarks.removeAll { it.url == url.trim() }) {
            onBookmarksChange?.invoke(bookmarks.toList())
        }
    }

    /** Renames a bookmark (spec 021 B-02). False when the title is blank or the bookmark is unknown. */
    fun renameBookmark(url: String, title: String): Boolean {
        val cleanTitle = title.trim()
        if (cleanTitle.isEmpty()) return false
        val index = bookmarks.indexOfFirst { it.url == url.trim() }
        if (index < 0) return false
        bookmarks[index] = bookmarks[index].copy(title = cleanTitle)
        onBookmarksChange?.invoke(bookmarks.toList())
        return true
    }

    /**
     * Changes a bookmark's URL (spec 021 B-02). False when the new URL
     * is blank, the bookmark is unknown, or another bookmark already
     * has the new URL.
     */
    fun editBookmarkUrl(oldUrl: String, newUrl: String): Boolean {
        val cleanNew = newUrl.trim()
        if (cleanNew.isEmpty()) return false
        val index = bookmarks.indexOfFirst { it.url == oldUrl.trim() }
        if (index < 0) return false
        if (cleanNew != oldUrl.trim() && bookmarks.any { it.url == cleanNew }) return false
        bookmarks[index] = bookmarks[index].copy(url = cleanNew)
        onBookmarksChange?.invoke(bookmarks.toList())
        return true
    }

    // ---- Bookmark folders (spec 021 B-02, one level) ----
    /** The user's bookmark folders (name + id; the assignment lives on the bookmark). */
    val bookmarkFolders = mutableStateListOf<com.dreamsofts.neodm.neo.BookmarkFolder>()

    /** Persists the folder list through the coordinator hook (no-op when unset). */
    var onBookmarkFoldersChange: ((List<com.dreamsofts.neodm.neo.BookmarkFolder>) -> Unit)? = null

    /** Loads the persisted folders (called once by the coordinator at startup). */
    fun setBookmarkFolders(list: List<com.dreamsofts.neodm.neo.BookmarkFolder>) {
        bookmarkFolders.clear()
        bookmarkFolders.addAll(list)
    }

    /** Creates a folder; null when the name is blank. */
    fun createBookmarkFolder(name: String): com.dreamsofts.neodm.neo.BookmarkFolder? {
        val cleanName = name.trim()
        if (cleanName.isEmpty()) return null
        val folder = com.dreamsofts.neodm.neo.BookmarkFolder(
            id = java.util.UUID.randomUUID().toString(),
            name = cleanName,
            createdAt = System.currentTimeMillis(),
        )
        bookmarkFolders.add(folder)
        onBookmarkFoldersChange?.invoke(bookmarkFolders.toList())
        return folder
    }

    /** Moves a bookmark into a folder (null = no folder). No-op when the bookmark is unknown. */
    fun moveBookmarkToFolder(url: String, folderId: String?) {
        val index = bookmarks.indexOfFirst { it.url == url.trim() }
        if (index < 0) return
        bookmarks[index] = bookmarks[index].copy(folderId = folderId)
        onBookmarksChange?.invoke(bookmarks.toList())
    }

    /** Deletes a folder; its bookmarks become ungrouped. */
    fun deleteBookmarkFolder(id: String) {
        if (!bookmarkFolders.removeAll { it.id == id }) return
        var changed = false
        for (i in bookmarks.indices) {
            if (bookmarks[i].folderId == id) {
                bookmarks[i] = bookmarks[i].copy(folderId = null)
                changed = true
            }
        }
        onBookmarkFoldersChange?.invoke(bookmarkFolders.toList())
        if (changed) onBookmarksChange?.invoke(bookmarks.toList())
    }

    /** All stored site-permission grants, by host (spec 021 B-05) — the Site permissions screen's source. */
    var allSitePermissions: Map<String, Map<com.dreamsofts.neodm.browser.SitePermission, com.dreamsofts.neodm.browser.PermissionGrant>> by mutableStateOf(emptyMap())
        private set

    /** True while the Site permissions screen is open. */
    var sitePermissionsOpen by mutableStateOf(false)

    /** Replaces the stored-grants map (called by the host after loading, and after every grant change). */
    fun loadAllSitePermissions(
        all: Map<String, Map<com.dreamsofts.neodm.browser.SitePermission, com.dreamsofts.neodm.browser.PermissionGrant>>,
    ) {
        allSitePermissions = all
    }

    /** The sites with a real permission decision (spec 021 B-05): hosts whose grants are all Ask are not listed. */
    fun sitesWithDecisions(): Map<String, Map<com.dreamsofts.neodm.browser.SitePermission, com.dreamsofts.neodm.browser.PermissionGrant>> =
        allSitePermissions.filterValues { grants ->
            grants.values.any { it != com.dreamsofts.neodm.browser.PermissionGrant.ASK }
        }

    /**
     * Resets one site's permissions (spec 021 B-05): every stored
     * grant for the host goes back to Ask, so the site leaves the
     * list (the screen only shows hosts with a real decision).
     */
    fun resetSitePermissions(host: String) {
        val grants = allSitePermissions[host.lowercase()] ?: return
        for (permission in grants.keys) {
            onSitePermissionChanged?.invoke(host, permission, com.dreamsofts.neodm.browser.PermissionGrant.ASK)
        }
    }

    /** Resets every site's permissions (the screen's "Reset all"). */
    fun resetAllSitePermissions() {
        for (host in allSitePermissions.keys.toList()) resetSitePermissions(host)
    }
    var isDefaultBrowser by mutableStateOf<Boolean?>(null)
        private set

    /** Sets the default-browser state (called by the coordinator after checking RoleManager). */
    fun setDefaultBrowser(isDefault: Boolean) {
        isDefaultBrowser = isDefault
    }

    /** Opens the system default-browser picker (the coordinator's hook — RoleManager request or the default-apps page). */
    var onRequestDefaultBrowser: (() -> Unit)? = null

    /** Opens the system default-browser picker. */
    fun requestDefaultBrowser() {
        onRequestDefaultBrowser?.invoke()
    }

    /** Toggles the bookmark for the current page (the omnibox star). Returns true when it is now saved. */
    fun toggleBookmarkCurrent(): Boolean {
        val url = pageUrl?.trim().orEmpty()
        if (url.isEmpty() || url == "about:blank") return false
        return if (isBookmarked(url)) {
            removeBookmark(url)
            false
        } else {
            addBookmarkCurrent()
        }
    }

    // ---- History (spec 013, A5) ----
    /**
     * The visited pages, newest first (persisted by the coordinator via
     * HistoryStore; capped at [MAX_VISITED_PAGES]). This is the History
     * screen's source — real pages the user actually opened. It is the
     * app's own store: `browser.db` history is never written by
     * production code (verified 2026-11-30), so there is nothing to
     * read through the browser-process bridge.
     */
    val history = mutableStateListOf<com.dreamsofts.neodm.neo.HistoryEntry>()

    /** True while the History screen overlay is open. */
    var historyOpen by mutableStateOf(false)

    /** Persists the history list through the coordinator hook (no-op when unset). */
    var onHistoryChange: ((List<com.dreamsofts.neodm.neo.HistoryEntry>) -> Unit)? = null

    /** The persisted history has finished its first load (spec 019 §4). */
    var historyLoaded by mutableStateOf(false)
        private set

    /** Loads the persisted history (called once by the coordinator at startup). */
    fun setHistory(list: List<com.dreamsofts.neodm.neo.HistoryEntry>) {
        val now = System.currentTimeMillis()
        val pruned = list.filter { now - it.visitedAt <= HISTORY_RETENTION_MS }
            .take(historyLimitEntries)
        history.clear()
        history.addAll(pruned)
        historyLoaded = true
        // Entries dropped by the prune are cleaned from the store on
        // the next save (a visit); the load itself stays read-only.
        if (pruned.size != list.size) onHistoryChange?.invoke(history.toList())
    }

    /** Deletes one history entry (by URL + time); no-op when unknown. */
    fun deleteHistoryEntry(url: String, visitedAt: Long) {
        if (history.removeAll { it.url == url && it.visitedAt == visitedAt }) {
            onHistoryChange?.invoke(history.toList())
        }
    }

    /** Clears the whole history (the History screen's "Clear all"). */
    fun clearHistory() {
        if (history.isNotEmpty()) {
            history.clear()
            onHistoryChange?.invoke(emptyList())
        }
    }

    /** Spec 025 UX-02: the History screen's sort (default = newest first). */
    var historySort by mutableStateOf(HistorySort.DATE_NEWEST)
        private set

    fun applyHistorySort(sort: HistorySort) {
        historySort = sort
    }

    /** Spec 025 UX-02: the History screen's date-range filter (default = all). */
    var historyRange by mutableStateOf(HistoryRange.ALL)
        private set

    fun applyHistoryRange(range: HistoryRange) {
        historyRange = range
    }

    /** Spec 025 UX-02: the persisted history entry cap (default = the archive cap). */
    var historyLimitEntries by mutableStateOf(MAX_HISTORY_ENTRIES)
        private set

    /** Persists the history cap through the coordinator hook (no-op when unset). */
    var onHistoryLimitChange: ((Int) -> Unit)? = null

    /**
     * Spec 025 UX-02: sets the history entry cap (clamped to the
     * dialog's options) and prunes the list to it. The coordinator
     * persists the cap via [onHistoryLimitChange] and the pruned
     * list via [onHistoryChange].
     */
    fun applyHistoryLimitEntries(limit: Int) {
        val clamped = limit.coerceIn(HISTORY_LIMIT_MIN, MAX_HISTORY_ENTRIES)
        historyLimitEntries = clamped
        if (history.size > clamped) {
            history.removeRange(clamped, history.size)
            onHistoryChange?.invoke(history.toList())
        }
        onHistoryLimitChange?.invoke(clamped)
    }

    /** Loads the persisted cap at startup (no persist, no re-prune beyond the cap). */
    fun loadHistoryLimitEntries(limit: Int) {
        historyLimitEntries = limit.coerceIn(HISTORY_LIMIT_MIN, MAX_HISTORY_ENTRIES)
    }

    /** Spec 025 UX-02: opens a history entry in a new tab (and switches to it). */
    fun openHistoryInNewTab(entry: com.dreamsofts.neodm.neo.HistoryEntry) {
        historyOpen = false
        val bridge = browserBridge
        if (bridge != null) {
            bridge.openTab(entry.url, incognito = false)
            return
        }
        tabs.add(BrowserTab(nextId++, hostOf(entry.url) ?: entry.url, url = entry.url))
        pageUrl = entry.url
    }

    /** Spec 025 UX-02: opens a history entry in a background tab (the current page stays put). */
    fun openHistoryInBackgroundTab(entry: com.dreamsofts.neodm.neo.HistoryEntry) {
        historyOpen = false
        val bridge = browserBridge
        if (bridge != null) {
            bridge.openTabInBackground(entry.url, incognito = false)
            return
        }
        tabs.add(BrowserTab(nextId++, hostOf(entry.url) ?: entry.url, url = entry.url))
    }

    /** Spec 025 UX-02: opens a history entry in a new incognito tab. */
    fun openHistoryInIncognitoTab(entry: com.dreamsofts.neodm.neo.HistoryEntry) {
        historyOpen = false
        val bridge = browserBridge
        if (bridge == null) {
            toast("Incognito needs the browser engine")
            return
        }
        if (!bridge.isIncognitoAvailable()) {
            toast(bridge.incognitoUnsupportedReason())
            return
        }
        bridge.openTab(entry.url, incognito = true)
    }

    // ---- Most Visited tiles (Lane G4 — Chrome NTP) ----
    /**
     * Hosts the user removed from the NTP Most Visited row (long-press
     * → Remove). In-memory for this lane; persistence is a follow-up
     * (the same hook pattern as history/bookmarks when a store lands).
     */
    val removedMostVisitedHosts = mutableStateListOf<String>()

    /** One Most Visited tile: the first visit to a host, newest first. */
    data class MostVisitedTile(val url: String, val title: String, val host: String)

    /**
     * Chrome's Most Visited: derived from real history — one tile per
     * host (the newest visit to it), newest first, capped at [limit].
     * Removed hosts stay removed. Search-result pages tile under
     * their engine host, as Chrome tiles past queries.
     */
    fun mostVisitedTiles(limit: Int = 8): List<MostVisitedTile> {
        val seen = LinkedHashSet<String>()
        val out = ArrayList<MostVisitedTile>()
        for (entry in history) {
            if (out.size >= limit) break
            val host = hostOf(entry.url) ?: continue
            if (host in seen || host in removedMostVisitedHosts) continue
            seen += host
            out += MostVisitedTile(entry.url, entry.title.ifBlank { host }, host)
        }
        return out
    }

    /** Long-press → Remove on a Most Visited tile. */
    fun removeMostVisitedTile(host: String) {
        if (host !in removedMostVisitedHosts) removedMostVisitedHosts += host
    }

    // ---- Discover feed: REMOVED entirely (NTP redesign, owner
    // 2026-12-11). The news section is gone — no feed state, no
    // fetcher, no toggle. (DiscoverFeed.kt was deleted with it.)

    /**
     * The NTP Most Visited toggle (Customize Chrome sheet).
     * Default ON. Persisted through the settings sync
     * (`EngineSettings.mostVisitedEnabled`, B20) — before that it
     * was a plain in-memory `var` that reset every launch.
     */
    var mostVisitedEnabled by mutableStateOf(true)

    // ---- Reading list (Lane G4 — Chrome menu) ----
    /** Saved-for-later pages (persisted by the coordinator via ReadingListStore). */
    val readingList = mutableStateListOf<com.dreamsofts.neodm.neo.ReadingListEntry>()

    /** True while the Reading list screen overlay is open. */
    var readingListOpen by mutableStateOf(false)

    /** Persists the reading list through the coordinator hook (no-op when unset). */
    var onReadingListChange: ((List<com.dreamsofts.neodm.neo.ReadingListEntry>) -> Unit)? = null

    /** Loads the persisted reading list (called once by the coordinator at startup). */
    fun setReadingList(list: List<com.dreamsofts.neodm.neo.ReadingListEntry>) {
        readingList.clear()
        readingList.addAll(list)
    }

    /** True when the URL is already saved for later. */
    fun isInReadingList(url: String?): Boolean {
        val clean = url?.trim().orEmpty()
        return clean.isNotEmpty() && readingList.any { it.url == clean }
    }

    /** Saves the current page for later; false when there is no page or it is already saved. */
    fun addCurrentToReadingList(): Boolean {
        val url = pageUrl?.trim().orEmpty()
        if (url.isEmpty() || url == "about:blank") return false
        if (isInReadingList(url)) return false
        val title = tabs.firstOrNull { it.url == url }?.title
            ?.takeIf { it.isNotBlank() && it != "New tab" }
            ?: hostOf(url) ?: url
        readingList.add(0, com.dreamsofts.neodm.neo.ReadingListEntry(url, title, System.currentTimeMillis()))
        onReadingListChange?.invoke(readingList.toList())
        return true
    }

    /** Removes a saved page (the Reading list screen's delete). */
    fun removeReadingListEntry(url: String) {
        if (readingList.removeAll { it.url == url }) {
            onReadingListChange?.invoke(readingList.toList())
        }
    }

    /** Spec 025 UX-02: copies a history entry's link to the clipboard. */
    fun copyHistoryLink(entry: com.dreamsofts.neodm.neo.HistoryEntry) {
        val bridge = browserBridge
        if (bridge == null) {
            toast("Could not copy the link")
            return
        }
        bridge.copyLink(entry.url)
    }

    /** Spec 025 UX-02: shares a history entry (the system share sheet). */
    fun shareHistoryEntry(entry: com.dreamsofts.neodm.neo.HistoryEntry) {
        val bridge = browserBridge
        if (bridge == null) {
            toast("Could not share the link")
            return
        }
        bridge.shareUrl(entry.url, entry.title)
    }

    /** Shares an arbitrary link (omnibox page row, Chrome-style preview). */
    fun sharePageLink(url: String, title: String?) {
        val bridge = browserBridge
        if (bridge == null) {
            toast("Could not share the link")
            return
        }
        bridge.shareUrl(url, title)
    }

    /** Copies an arbitrary link (omnibox page row, Chrome-style preview). */
    fun copyPageLink(url: String) {
        val bridge = browserBridge
        if (bridge == null) {
            toast("Could not copy the link")
            return
        }
        bridge.copyLink(url)
    }

    // ---- Tab groups (spec 013, A5) ----
    /** The tab groups (name + colour); the assignment lives in the engine (TabManager). */
    val tabGroups = mutableStateListOf<TabGroup>()

    /** True while the group picker sheet is open (long-press a tab card). */
    var groupPickerOpen by mutableStateOf(false)

    /** The engine tab id the group picker is choosing a group for. */
    var groupPickerTabId by mutableStateOf<String?>(null)

    /** The palette for new groups (NeoDM accents, cycled). */
    private val groupColors = listOf(0xFFF2501B, 0xFF1E8E5A, 0xFF2D6CDF, 0xFF8A5CF6, 0xFFD97A00, 0xFF0E7C7B)

    /** The next group number (monotonic — never reused after a group is removed). */
    private var nextGroupNumber = 1

    /** The next group name + colour (a fresh id is made by the caller). */
    private fun nextGroup(): TabGroup = TabGroup(
        id = java.util.UUID.randomUUID().toString(),
        name = "Group ${nextGroupNumber++}",
        colorHex = groupColors[(nextGroupNumber - 2) % groupColors.size],
    )

    /**
     * Opens the group picker for a tab (long-press a tab card in the
     * switcher, spec 021 A-09). The picker is the tab menu: move to
     * a group, duplicate, close.
     */
    fun openGroupPicker(engineTabId: String) {
        groupPickerTabId = engineTabId
        groupPickerOpen = true
    }

    /**
     * Creates a new group and puts [engineTabId] in it (the group
     * picker's "New group"). Returns the group, or null when the
     * engine does not know the tab.
     */
    fun createGroupForTab(engineTabId: String): TabGroup? {
        val bridge = browserBridge ?: return null
        val group = nextGroup()
        if (!bridge.setTabGroup(engineTabId, group.id)) return null
        tabGroups.add(group)
        return group
    }

    /**
     * Moves a tab to a group (or out of all groups when [groupId] is
     * null). Called by the group picker. False when the engine does
     * not know the tab.
     */
    fun moveTabToGroup(engineTabId: String, groupId: String?) {
        val bridge = browserBridge ?: return
        if (bridge.setTabGroup(engineTabId, groupId)) {
            groupPickerOpen = false
            groupPickerTabId = null
            if (groupId != null) {
                val name = tabGroups.firstOrNull { it.id == groupId }?.name ?: "group"
                toast("Tab moved to $name")
            }
        }
    }

    /** Removes a group (its tabs become ungrouped). */
    fun removeTabGroup(groupId: String) {
        val bridge = browserBridge
        tabs.filter { it.groupId == groupId }.forEach { tab ->
            tab.engineTabId?.let { bridge?.setTabGroup(it, null) }
        }
        tabGroups.removeAll { it.id == groupId }
    }

    /** The tabs in [groupId], in switcher order. */
    fun tabsInGroup(groupId: String): List<BrowserTab> = tabs.filter { it.groupId == groupId }

    /** The tabs in no group, in switcher order. */
    fun ungroupedTabs(): List<BrowserTab> = tabs.filter { it.groupId == null }

    // ---- Find in page (spec 013, A5) ----
    /** True while the find-in-page bar is open. */
    var findBarOpen by mutableStateOf(false)

    /** The current find query (what the user typed). */
    var findQuery by mutableStateOf("")

    /** The 1-based match the page scrolled to (0 = no match). */
    var findCurrent by mutableStateOf(0)

    /** The number of matches on the page. */
    var findTotal by mutableStateOf(0)

    /** False when the query has no match on the page. */
    var findFound by mutableStateOf(true)

    /** Opens the find bar and focuses the field (the menu's "Find in page"). */
    fun openFindBar() {
        findBarOpen = true
        findQuery = ""
        findCurrent = 0
        findTotal = 0
        findFound = true
    }

    /** Runs the find for [query] on the current tab. */
    fun findInPage(query: String) {
        findQuery = query
        if (query.isBlank()) {
            findCurrent = 0
            findTotal = 0
            findFound = true
            return
        }
        browserBridge?.findInPage(query)
    }

    /**
     * Re-runs the open find on the current page (spec 022, S-1):
     * Chrome re-applies the query when the page commits or the tab
     * switches — the counts belong to the new page, not the old one.
     * No-op when the bar is closed or the query is blank. The counts
     * reset synchronously (the engine's result arrives
     * asynchronously); the bar stays open and the query is kept.
     */
    fun rerunFindIfOpen() {
        if (!findBarOpen || findQuery.isBlank()) return
        findCurrent = 0
        findTotal = 0
        findFound = true
        browserBridge?.findInPage(findQuery)
    }

    /** Moves to the next match of the current query. */
    fun findNext() = browserBridge?.findNext()

    /** Moves to the previous match of the current query. */
    fun findPrevious() = browserBridge?.findPrevious()

    /** Closes the find bar and clears the page highlight. */
    fun closeFindBar() {
        findBarOpen = false
        findQuery = ""
        findCurrent = 0
        findTotal = 0
        browserBridge?.clearFind()
    }

    /** The engine's find result (called by the host's listener). */
    fun onFindResult(current: Int, total: Int, found: Boolean) {
        findCurrent = current
        findTotal = total
        findFound = found
    }

    // ---- Recently closed tabs (spec 015, §4) ----
    /** The recently closed tabs (most recent first) — kept by the host for the Undo snackbar restore; no screen lists them (closed pages live in History). */
    val recentlyClosedTabs = mutableStateListOf<BrowserTab>()

    /** Refreshes [recentlyClosedTabs] from the engine (called by the host after every close/restore). */
    fun setRecentlyClosed(list: List<BrowserTab>) {
        recentlyClosedTabs.clear()
        recentlyClosedTabs.addAll(list)
    }

    /** Restores a closed tab (null = the most recent). */
    fun restoreClosedTab(engineTabId: String? = null) {
        val bridge = browserBridge ?: return
        if (bridge.restoreClosedTab(engineTabId) == null) toast("No recently closed tab")
    }

    /** Closes every tab (each goes to Recently closed). */
    fun closeAllTabs() {
        browserBridge?.closeAllTabs()
    }

    /** Closes every incognito tab (never recorded in Recently closed). */
    fun closeAllIncognitoTabs() {
        browserBridge?.closeAllIncognitoTabs()
    }

    /** Duplicates a tab (same URL/title/profile/group). */
    fun duplicateTab(engineTabId: String) {
        val bridge = browserBridge ?: return
        if (bridge.duplicateTab(engineTabId) == null) toast("Tab not found")
    }

    // ---- Page actions (spec 015, §4) ----
    /** Shares the current page (system share sheet). */
    fun shareCurrentPage() {
        if (pageUrl.isNullOrBlank()) {
            toast("Open a page first to share it")
            return
        }
        browserBridge?.shareCurrentPage()
    }

    /** Copies the current page's link to the clipboard. */
    fun copyCurrentLink() {
        if (pageUrl.isNullOrBlank()) {
            toast("Open a page first to copy its link")
            return
        }
        browserBridge?.copyCurrentLink()
    }

    /** Opens the current page in the external browser. */
    fun openInExternalBrowser() {
        if (pageUrl.isNullOrBlank()) {
            toast("Open a page first")
            return
        }
        browserBridge?.openInExternalBrowser()
    }

    /** The editable shortcut name (spec 021 B-08) — null = the Add-to-home-screen dialog is closed. */
    var addToHomeScreenName by mutableStateOf<String?>(null)
        private set

    /** Pins the current page to the home screen — opens the name dialog (spec 021 B-08). */
    fun addToHomeScreen() {
        val url = pageUrl
        if (url.isNullOrBlank()) {
            toast("Open a page first to add it to the home screen")
            return
        }
        addToHomeScreenName = currentBrowserTab?.title
            ?.takeIf { it.isNotBlank() && it != "New tab" }
            ?: hostOf(url) ?: url
    }

    /** The dialog's Save — pins the shortcut under the edited name. */
    fun confirmAddToHomeScreen(name: String) {
        val clean = name.trim()
        addToHomeScreenName = null
        if (clean.isBlank()) return
        browserBridge?.addToHomeScreen(clean)
    }

    /** The dialog's Cancel — pins nothing. */
    fun cancelAddToHomeScreen() {
        addToHomeScreenName = null
    }

    /** Opens the system print sheet for the current page. */
    fun printCurrentPage() {
        if (pageUrl.isNullOrBlank()) {
            toast("Open a page first to print it")
            return
        }
        browserBridge?.printCurrentPage()
    }

    // ---- Back/forward history menu (spec 015, §4 — long-press Back/Forward) ----
    /** True while the back/forward history menu is open. */
    var backForwardMenuOpen by mutableStateOf(false)

    /** The current tab's back/forward history (the menu's entries). */
    var backForwardEntries by mutableStateOf<List<com.dreamsofts.neodm.browser.NavHistoryEntry>>(emptyList())

    /** The index of the current page in [backForwardEntries]. */
    var backForwardCurrentIndex by mutableStateOf(-1)

    /** Opens the back/forward history menu (filled by the host). */
    fun openBackForwardMenu() {
        val bridge = browserBridge ?: return
        val (entries, index) = bridge.backForwardEntries()
        if (entries.isEmpty()) {
            toast("No history for this tab")
            return
        }
        backForwardEntries = entries
        backForwardCurrentIndex = index
        backForwardMenuOpen = true
    }

    /** Jumps to a history entry (loads it in the current tab). */
    fun jumpToHistoryEntry(url: String) {
        backForwardMenuOpen = false
        openUrl(url)
    }

    // ---- Site info sheet (spec 015, §4 — the omnibox lock icon) ----
    /** True while the site-info sheet is open. */
    var siteInfoOpen by mutableStateOf(false)

    /** The site the sheet is showing (host, or null when none). */
    var siteInfoHost by mutableStateOf<String?>(null)

    /** True when the site's connection is secure (https). */
    var siteInfoIsSecure by mutableStateOf(false)

    /**
     * Spec 025 H (§14): true when the current tab's certificate is
     * invalid (the user proceeded past an SSL error) — the omnibox
     * must not show the lock for it even though the URL is https.
     * The host mirrors the tab's [SslState] here on every change.
     */
    var pageSslInvalid by mutableStateOf(false)

    /** The site's settings (loaded by the host from the store). */
    var siteInfoSettings by mutableStateOf<com.dreamsofts.neodm.browser.SiteSettings?>(null)

    /** The site's permission grants (loaded by the host from the store). */
    var siteInfoPermissions by mutableStateOf<Map<com.dreamsofts.neodm.browser.SitePermission, com.dreamsofts.neodm.browser.PermissionGrant>>(emptyMap())

    /** Opens the site-info sheet for the current page (filled by the host). */
    fun openSiteInfo() {
        val url = pageUrl?.trim().orEmpty()
        if (url.isBlank() || url == "about:blank") {
            toast("Open a page first to see its site info")
            return
        }
        siteInfoHost = hostOf(url)
        siteInfoIsSecure = url.startsWith("https://", ignoreCase = true) && !pageSslInvalid
        siteInfoOpen = true
        onSiteInfoOpened?.invoke(siteInfoHost.orEmpty())
    }

    /** The host fills the site's settings + permissions when the sheet opens (set by the coordinator). */
    var onSiteInfoOpened: ((String) -> Unit)? = null

    /** The user changed a site setting in the sheet — the host persists + applies it. */
    var onSiteSettingsChanged: ((String, com.dreamsofts.neodm.browser.SiteSettings) -> Unit)? = null

    /** The user changed a site permission in the sheet — the host persists it. */
    var onSitePermissionChanged: ((String, com.dreamsofts.neodm.browser.SitePermission, com.dreamsofts.neodm.browser.PermissionGrant) -> Unit)? = null

    // ---- Site permission prompt (spec 015, §4) ----
    /** The pending permission request (null = no prompt showing). */
    var permissionRequest by mutableStateOf<PermissionRequestInfo?>(null)

    /** The host received a permission request — shows the dialog. */
    fun showPermissionRequest(info: PermissionRequestInfo) {
        permissionRequest = info
    }

    /** The user's answer to the permission prompt (Allow this time / Allow while visiting / Never allow). */
    fun answerPermissionRequest(choice: PermissionChoice) {
        val pending = permissionRequest ?: return
        permissionRequest = null
        val bridge = browserBridge ?: return
        when (choice) {
            PermissionChoice.AllowThisTime -> {
                if (pending.isGeolocation) bridge.answerGeolocation(allow = true, remember = false)
                else bridge.answerPermissionRequest(allow = true, remember = false)
            }
            PermissionChoice.AllowWhileVisiting -> {
                if (pending.isGeolocation) bridge.answerGeolocation(allow = true, remember = true)
                else bridge.answerPermissionRequest(allow = true, remember = true)
            }
            PermissionChoice.NeverAllow -> {
                if (pending.isGeolocation) bridge.answerGeolocation(allow = false, remember = true)
                else bridge.answerPermissionRequest(allow = false, remember = true)
            }
        }
    }

    /** The user's answer to a permission prompt (Chrome's three choices). */
    enum class PermissionChoice { AllowThisTime, AllowWhileVisiting, NeverAllow }

    // ---- JS dialogs (spec 015, §4) ----
    /** The pending JS dialog (null = none showing). */
    var jsDialog by mutableStateOf<JsDialogInfo?>(null)

    /** The host received a JS dialog — shows the native dialog. */
    fun showJsDialog(info: JsDialogInfo) {
        jsDialog = info
    }

    /** The user answered the JS dialog. */
    fun answerJsDialog(value: String?) {
        val pending = jsDialog ?: return
        jsDialog = null
        val bridge = browserBridge ?: return
        when (pending.kind) {
            JsDialogKind.Alert -> bridge.answerJsAlert()
            JsDialogKind.Confirm -> bridge.answerJsConfirm(confirmed = value != null)
            JsDialogKind.Prompt -> bridge.answerJsPrompt(value)
        }
    }

    // ---- HTTP auth (spec 015, §4) ----
    /** The pending HTTP-auth request (null = none showing). */
    var httpAuthRequest by mutableStateOf<HttpAuthInfo?>(null)

    /** The host received an HTTP-auth request — shows the sign-in dialog. */
    fun showHttpAuthRequest(info: HttpAuthInfo) {
        httpAuthRequest = info
    }

    /** The user answered the HTTP-auth dialog (nulls = cancelled). */
    fun answerHttpAuth(username: String?, password: String?) {
        if (httpAuthRequest == null) return
        httpAuthRequest = null
        browserBridge?.answerHttpAuth(username, password)
    }

    // ---- Form resubmission (spec 015, §4) ----
    /** True while the form-resubmission confirm is showing. */
    var formResubmissionPending by mutableStateOf(false)

    /** The host received a form resubmission — shows the confirm. */
    fun showFormResubmission() {
        formResubmissionPending = true
    }

    /** The user's answer to the form-resubmission confirm. */
    fun answerFormResubmission(resubmit: Boolean) {
        if (!formResubmissionPending) return
        formResubmissionPending = false
        browserBridge?.answerFormResubmission(resubmit)
    }

    // ---- External URL confirm (spec 015, §4) ----
    /** The non-http(s) URL waiting for confirmation (null = none). */
    var externalUrlRequest by mutableStateOf<String?>(null)

    /** The host received a non-http(s) URL — shows the confirm. */
    fun showExternalUrlRequest(url: String) {
        externalUrlRequest = url
    }

    /** The user's answer to the external-URL confirm. */
    fun answerExternalUrl(open: Boolean) {
        val url = externalUrlRequest ?: return
        externalUrlRequest = null
        if (open) browserBridge?.answerExternalUrl(true)
        else browserBridge?.answerExternalUrl(false)
    }

    // ---- SSL error (spec 019 — the core's certificate dialog) ----
    /** A page's SSL error (null = none showing). */
    var sslErrorRequest by mutableStateOf<SslErrorInfo?>(null)

    /**
     * The host received an SSL error — shows the interstitial.
     * Spec 023 (B-02): when the current tab has no URL yet (a new
     * tab whose load died before committing), the attempted URL is
     * kept visible in the omnibox — the tab must never look like an
     * empty "Search or type a URL" tab while the interstitial is up.
     * A tab that already shows a page keeps its own URL.
     */
    fun showSslError(domain: String, code: String, message: String, url: String = "") {
        sslErrorRequest = SslErrorInfo(domain, code, message, url)
        if (pageUrl.isNullOrBlank() && url.isNotBlank()) pageUrl = url
    }

    /** The user's answer to the SSL-error interstitial (this load only — never persisted). */
    fun answerSslError(proceed: Boolean) {
        if (sslErrorRequest == null) return
        sslErrorRequest = null
        browserBridge?.answerSslError(proceed)
    }

    /**
     * Spec 025 H (§14): the interstitial's third outcome — "always
     * ignore for this site". Only after the user's explicit tap: the
     * host persists the per-site `ignoreSSLErrors` flag and proceeds
     * with this load.
     */
    fun answerSslErrorAlwaysIgnore() {
        val request = sslErrorRequest ?: return
        sslErrorRequest = null
        browserBridge?.answerSslErrorAlwaysIgnore(request.domain)
    }

    // ---- App launch (spec 019 — a link wants another app) ----
    /** The apps that can handle a link (null = no picker showing). */
    var appLaunchOptions by mutableStateOf<List<AppLaunchOption>?>(null)

    /** The host received an app-launch choice — shows the picker. */
    fun showAppLaunch(options: List<AppLaunchOption>) {
        appLaunchOptions = options
    }

    /** The user's answer to the app-launch picker (null = stay in the browser). */
    fun answerAppLaunch(chosenIndex: Int?, remember: Boolean) {
        val options = appLaunchOptions ?: return
        appLaunchOptions = null
        val chosen = chosenIndex?.let { options.getOrNull(it) }
        browserBridge?.answerAppLaunch(chosen, remember)
    }

    // ---- Blob download confirm (spec 019 — BlobHook pre-confirm) ----
    /** A blob download waiting for confirmation (null = none showing). */
    var blobConfirmRequest by mutableStateOf<BlobConfirmInfo?>(null)

    /** The host received a blob-download confirm — shows the dialog. */
    fun showBlobDownloadConfirm(filename: String, fileType: String, size: String) {
        blobConfirmRequest = BlobConfirmInfo(filename, fileType, size)
    }

    /** The user's answer to the blob-download confirm. */
    fun answerBlobDownloadConfirm(confirmed: Boolean) {
        if (blobConfirmRequest == null) return
        blobConfirmRequest = null
        browserBridge?.answerBlobDownloadConfirm(confirmed)
    }

    // ---- Blocked local file (spec 019 — a file:// URL was blocked) ----
    /** True while the blocked-local-file confirm is showing. */
    var blockedLocalFilePending by mutableStateOf(false)

    /** The host received a blocked local file — shows the confirm. */
    fun showBlockedLocalFile() {
        blockedLocalFilePending = true
    }

    /** The user's answer to the blocked-local-file confirm. */
    fun answerBlockedLocalFile(allow: Boolean) {
        if (!blockedLocalFilePending) return
        blockedLocalFilePending = false
        browserBridge?.answerBlockedLocalFile(allow)
    }

    // ---- Fullscreen video (spec 015, §4) ----
    /** True while a video is fullscreen (the host owns the custom view). */
    var fullscreenActive by mutableStateOf(false)

    /** Hides the fullscreen view (back press / the page's exit). */
    fun hideFullscreen() {
        if (!fullscreenActive) return
        fullscreenActive = false
        browserBridge?.hideFullscreen()
    }

    // ---- Voice search (spec 015, §4) ----
    /** The host launches the system voice recognizer (set by the coordinator — MainActivity's launcher). */
    var onVoiceSearchRequest: (() -> Unit)? = null

    /** Starts voice search (the omnibox mic icon). No-op when the launcher is not wired. */
    fun requestVoiceSearch() {
        val request = onVoiceSearchRequest
        if (request != null) request()
        else toast("Voice search is not available")
    }

    /** The recognizer's result — submitted as a search / URL. */
    fun onVoiceSearchResult(text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        openUrl(SearchEngines.resolveInput(searchEngineId, clean))
    }

    // ---- File chooser (spec 015, §4) ----
    /** The host launches the system file picker (set by the coordinator — MainActivity's launcher). */
    var onFileChooserRequest: ((multiple: Boolean, acceptTypes: Array<String>) -> Unit)? = null

    /**
     * Spec 025 H (§15): the source the user picked for a file input
     * — the coordinator (MainActivity) launches the picker or the
     * camera for it.
     */
    var onFileChooserSource: ((source: FileChooserSource, multiple: Boolean, acceptTypes: Array<String>) -> Unit)? = null

    /**
     * Spec 025 H (§15): the file-input source choice — shown only
     * when the input accepts images (see [shouldOfferCamera]); other
     * inputs go straight to the picker with no extra tap.
     */
    var fileChooserOptions by mutableStateOf<FileChooserOptions?>(null)
        private set

    /** The host's file-input request offers a camera capture — shows the source choice. */
    fun showFileChooserOptions(multiple: Boolean, acceptTypes: Array<String>) {
        fileChooserOptions = FileChooserOptions(multiple, acceptTypes, shouldOfferCamera(acceptTypes))
    }

    /** The user picked a source — the choice goes to the coordinator, the dialog closes. */
    fun answerFileChooserSource(source: FileChooserSource) {
        val options = fileChooserOptions ?: return
        fileChooserOptions = null
        onFileChooserSource?.invoke(source, options.multiple, options.acceptTypes)
    }

    /** The source choice was dismissed — the file callback is answered with an empty list (a cancel). */
    fun cancelFileChooser() {
        fileChooserOptions = null
        browserBridge?.answerFileChooser(emptyList())
    }

    /**
     * Spec 025 UX-12: no app on the device can pick files — the
     * coordinator set this after answering the page's file request
     * empty, and the guidance dialog shows until dismissed.
     */
    var filePickerUnavailable by mutableStateOf(false)

    /** The file-picker guidance dialog was dismissed. */
    fun dismissFilePickerUnavailable() {
        filePickerUnavailable = false
    }

    // ---- Android runtime permission (spec 015, §4 — the site-permission flow) ----
    /**
     * The host requests Android runtime permissions (CAMERA / RECORD_AUDIO /
     * location) when the user allows a site — the page is granted only when
     * both the site choice AND the Android permission allow it. Set by the
     * coordinator (MainActivity's launcher); the callback receives true when
     * every requested permission was granted.
     */
    var onAndroidPermissionRequest: ((permissions: Array<String>, onResult: (Boolean) -> Unit) -> Unit)? = null

    // ---- Search engine choice (spec 015, §4) ----
    /** The search engines the picker offers (id → display name). */
    val searchEngineOptions: List<Pair<String, String>> = listOf(
        "google" to "Google",
        "bing" to "Bing",
        "duckduckgo" to "DuckDuckGo",
        "brave" to "Brave Search",
        "ecosia" to "Ecosia",
    )

    /** The host persists the search engine choice (set by the coordinator). */
    var onSearchEngineChange: ((String) -> Unit)? = null

    /** The user picked a search engine — applies it now and persists it. */
    fun setSearchEngine(engineId: String) {
        if (searchEngineOptions.none { it.first == engineId }) return
        searchEngineId = engineId
        onSearchEngineChange?.invoke(engineId)
    }

    // ---- Shortcut editor overlay (spec 013, A2) ----
    // (The QR scanner overlay was removed 2026-12-11 with its
    // open-state flag: still crashing on build 14, no log.)
    /** True while the shortcut editor sheet is open. */
    var shortcutEditorOpen by mutableStateOf(false)

    var subPage by mutableStateOf<SubPage?>(null)
    var pageUrl by mutableStateOf<String?>(null)

    /**
     * True while the current tab is a target=_blank / window.open
     * tab whose destination URL has not landed yet (spec 020): the
     * browser shows the tab's page (its WebView) instead of the NTP,
     * so the transport can be delivered to a live, hosted view.
     * Cleared when the URL lands, the tab is left, or the tab closes.
     */
    var pageTabPending by mutableStateOf(false)

    /**
     * Re-applies the browser privacy settings to the current tab
     * (spec 021 B-06) — the host sets this. Called with
     * reload = true when a request header changed (Data saver, DNT,
     * GPC: the new headers only reach the page on a reload) and
     * false for Safe Browsing / text size (applied in place).
     */
    var onBrowserSettingsChanged: ((reload: Boolean) -> Unit)? = null

    /**
     * Spec 025 UX-11: the gesture override changed — the coordinator
     * re-applies the host's exclusion rects + swipe detector (no
     * reload: the override is a view-level setting).
     */
    var onGestureOverrideChanged: (() -> Unit)? = null

    /** Data saver on/off (spec 021 B-06) — persists + re-applies the Save-Data header (reload). */
    fun applyDataSaver(enabled: Boolean) {
        if (dataSaver == enabled) return
        dataSaver = enabled
        onBrowserSettingsChanged?.invoke(true)
    }

    /** Do-Not-Track on/off (spec 021 B-06) — persists + re-applies the DNT header (reload). */
    fun applyDnt(enabled: Boolean) {
        if (dntEnabled == enabled) return
        dntEnabled = enabled
        onBrowserSettingsChanged?.invoke(true)
    }

    /** Restore-tabs on/off (spec 025 H §12) — persists; applies on the next startup (the session is restored at launch). */
    fun applyRestoreTabsOnStartup(enabled: Boolean) {
        if (restoreTabsOnStartup == enabled) return
        restoreTabsOnStartup = enabled
    }

    /**
     * Spec 025 UX-11: the left-edge gesture override — persists and
     * tells the host to re-apply the exclusion rects + detector.
     * The height clamps to the dialog's 0–999 dp range.
     */
    fun applyGestureLeft(topToBottom: Boolean, heightDp: Int) {
        val clamped = heightDp.coerceIn(0, 999)
        if (gestureLeftTopToBottom == topToBottom && gestureLeftHeightDp == clamped) return
        gestureLeftTopToBottom = topToBottom
        gestureLeftHeightDp = clamped
        onGestureOverrideChanged?.invoke()
    }

    /**
     * Spec 025 UX-11: the right-edge gesture override — the mirror
     * of [applyGestureLeft] (right-edge swipe goes forward).
     */
    fun applyGestureRight(topToBottom: Boolean, heightDp: Int) {
        val clamped = heightDp.coerceIn(0, 999)
        if (gestureRightTopToBottom == topToBottom && gestureRightHeightDp == clamped) return
        gestureRightTopToBottom = topToBottom
        gestureRightHeightDp = clamped
        onGestureOverrideChanged?.invoke()
    }

    /** Global Privacy Control on/off (spec 021 B-06) — persists + re-applies the Sec-GPC header (reload). */
    fun applyGpc(enabled: Boolean) {
        if (gpcEnabled == enabled) return
        gpcEnabled = enabled
        onBrowserSettingsChanged?.invoke(true)
    }

    /** Ad & tracker blocker on/off (spec 021 B-13) — persists + reloads the current tab: the engine reads the flag per request (the facade's global gate), so already-loaded ads only leave — and blocked resources only come back — on a reload. */
    fun applyAdBlock(enabled: Boolean) {
        if (adBlock == enabled) return
        adBlock = enabled
        onBrowserSettingsChanged?.invoke(true)
    }

    /** Safe Browsing on/off (spec 021 B-06) — persists + applies to the current tab (no reload). */
    fun applySafeBrowsing(enabled: Boolean) {
        if (safeBrowsing == enabled) return
        safeBrowsing = enabled
        onBrowserSettingsChanged?.invoke(false)
    }

    /**
     * Search suggestions (spec 022 B-06): the omnibox reads this
     * field live, so no engine application is needed — the toggle
     * only flips the gate (and the sync persists it).
     */
    fun applySearchSuggest(enabled: Boolean) {
        if (searchSuggestEnabled == enabled) return
        searchSuggestEnabled = enabled
    }

    /**
     * B20 (CP-BRW-4, P1-BRW-7): Most Visited on/off — the
     * Customize Chrome sheet reads this field live, so no engine
     * application is needed; the toggle only flips the gate (and
     * the sync persists it through
     * `EngineSettings.mostVisitedEnabled`).
     */
    fun applyMostVisitedEnabled(enabled: Boolean) {
        if (mostVisitedEnabled == enabled) return
        mostVisitedEnabled = enabled
    }

    /** Global text size (spec 021 B-06) — persists + applies live (no reload). */
    fun applyTextScale(offset: Int) {
        val clean = offset.coerceIn(0, 150)
        if (textScale == clean) return
        textScale = clean
        onBrowserSettingsChanged?.invoke(false)
    }

    /**
     * Sets the homepage (spec 021 B-06). Blank clears it (back to
     * the New Tab page); a bare domain gains https://. Returns the
     * stored value (null = New Tab page).
     */
    fun setHomepageUrl(url: String?): String? {
        val clean = url?.trim().orEmpty()
        homepageUrl = when {
            clean.isBlank() -> null
            clean.contains("://") -> clean
            else -> "https://$clean"
        }
        return homepageUrl
    }

    /** Shows the new-tab page for the current tab (spec 020: also ends a pending popup state). */
    fun goHome() {
        pageTabPending = false
        // Spec 021 (B-06): a custom homepage loads that page in the
        // current tab; without one the Home button shows the NTP.
        val home = homepageUrl
        if (home != null) {
            browserBridge?.openOrLoadUrl(home)
            return
        }
        pageUrl = null
    }

    var tabsOpen by mutableStateOf(false)
    var menuOpen by mutableStateOf(false)
    var sheetOpen by mutableStateOf(false)
    // Chrome-parity fullscreen omnibox: the focused
    // omnibox is a full-screen state, not a dropdown card — the
    // whole browser screen switches to it (bar + suggestion list
    // only). Lives in NeoState (next to tabsOpen/menuOpen) so
    // [handleBack] and the BackHandler can close it first, and so
    // it survives rotation like the other top-level UI states
    // (NeoState is ViewModel-held; the activity handles config
    // changes). Set by the fakebox tap / the page bar's focus, and
    // cleared by an explicit close (suggestion tap, submit, back,
    // tap-blank) — never by a focus blur, whose dispose-fire on
    // rotation would otherwise close it under the user's feet.
    var omniboxOpen by mutableStateOf(false)
    var sheetUrl by mutableStateOf(if (engine == null) SAMPLE_URL else "")
    var toastMessage by mutableStateOf<String?>(null)
        private set
    var toastKey by mutableStateOf(0)
        private set

    /** A just-closed tab, offered back (spec 021 A-18). Null = no snackbar. */
    var tabClosedUndo by mutableStateOf<ClosedTabUndo?>(null)
        private set
    var tabClosedUndoKey by mutableStateOf(0)
        private set

    /** Undoes the last single-tab close (the snackbar's Undo). */
    fun undoCloseTab() {
        val undo = tabClosedUndo ?: return
        tabClosedUndo = null
        val bridge = browserBridge
        if (bridge != null && undo.tab.engineTabId != null) {
            bridge.restoreClosedTab(undo.tab.engineTabId)
        } else {
            // No engine (demo/tests): put the tab back locally.
            if (tabs.none { it.id == undo.tab.id }) tabs.add(undo.tab)
        }
    }

    /** Clears the undo snackbar (its auto-dismiss). */
    fun clearTabClosedUndo() {
        tabClosedUndo = null
    }

    // ---- Blocked pop-up (spec 021 B-09, spec 025 Batch C §8) ----
    /** The site whose pop-up was blocked (null = no snackbar). */
    var blockedPopupDomain by mutableStateOf<String?>(null)
        private set
    /** The blocked pop-up's URL for the notice (the §3.4 token's URL when known, else the opener's URL). */
    var blockedPopupUrl by mutableStateOf<String?>(null)
        private set
    /**
     * Blocked pop-ups waiting behind the shown one (spec 025 Gap 13
     * / re-audit R-3, 2026-12-03): the host queues held pop-ups
     * FIFO and the notice shows the head plus this count.
     */
    var blockedPopupQueuedCount by mutableStateOf(0)
        private set

    /** The host blocked a pop-up — offers it back in the snackbar. */
    fun showBlockedPopup(domain: String, popupUrl: String? = null, queuedCount: Int = 0) {
        blockedPopupDomain = domain
        blockedPopupUrl = popupUrl
        blockedPopupQueuedCount = queuedCount
    }

    /** The snackbar's "Show" — opens the held pop-up once. */
    fun showBlockedPopupOnce() {
        blockedPopupDomain = null
        blockedPopupUrl = null
        blockedPopupQueuedCount = 0
        browserBridge?.showBlockedPopup()
    }

    /** The snackbar's "Always allow" — a per-site exception, then the pop-up opens. */
    fun allowBlockedPopupForSite() {
        blockedPopupDomain = null
        blockedPopupUrl = null
        blockedPopupQueuedCount = 0
        browserBridge?.allowPopupsForSite()
    }

    /**
     * The snackbar's "Dismiss" — drops the head held pop-up. The
     * notice no longer auto-dismisses (Gap 13 / R-3): only the user
     * dismisses it, and the bridge surfaces the next queued pop-up,
     * if any, in its place.
     */
    fun dismissBlockedPopup() {
        blockedPopupDomain = null
        blockedPopupUrl = null
        blockedPopupQueuedCount = 0
        browserBridge?.dismissBlockedPopup()
    }

    // ---- Blocked download (spec 025 Batch G1, §9.1) ----
    /** The URL the ad-blocker blocked from downloading (null = no snackbar). */
    var blockedDownloadUrl by mutableStateOf<String?>(null)
        private set
    /** The filter rule that blocked it (shown in the snackbar). */
    var blockedDownloadRule by mutableStateOf<String?>(null)
        private set
    var blockedDownloadKey by mutableStateOf(0)
        private set

    /**
     * The ad-blocker blocked a download — the 3000 ms SnackBar with
     * action. Gap 14 (2026-12-03): the notice is preference-gated
     * (1DM's `m9176(2)`) — off means the block is silent, no
     * snackbar at all.
     */
    fun showBlockedDownload(url: String, rule: String?) {
        if (!showBlockedDownloadNotice) return
        blockedDownloadUrl = url
        blockedDownloadRule = rule
        blockedDownloadKey++
    }

    /** The snackbar's "Allow" — opens the editor for the blocked URL anyway (the user's explicit override). */
    fun allowBlockedDownloadOnce() {
        val url = blockedDownloadUrl ?: return
        blockedDownloadUrl = null
        blockedDownloadRule = null
        browserBridge?.allowBlockedDownload(url)
    }

    /** Clears the snackbar (its auto-dismiss) and drops the held download. */
    fun dismissBlockedDownload() {
        blockedDownloadUrl = null
        blockedDownloadRule = null
    }

    // ---- Cloudflare issue (spec 025 Batch D, UX-34) ----
    /** A detected Cloudflare challenge page (null = no dialog). */
    var cloudflareIssue by mutableStateOf<CloudflareIssueInfo?>(null)
        private set
    /** Bumps when a new challenge is shown (re-shows the dialog for a new URL). */
    var cloudflareIssueKey by mutableStateOf(0)
        private set

    /** The DDOS script detected a challenge page — show the dialog with a live preview. */
    fun showCloudflareIssue(url: String, title: String) {
        cloudflareIssue = CloudflareIssueInfo(url = url, title = title)
        cloudflareIssueKey++
    }

    /** Dismiss the Cloudflare-issue dialog. */
    fun dismissCloudflareIssue() {
        cloudflareIssue = null
    }

    // ---- Hide-element picker (spec 025 Batch D, §19) ----
    /** True while the hide-element picker is running on the current tab's page. */
    var hideElementPickerActive by mutableStateOf(false)
    /** The picked element, awaiting confirm (null = no dialog). */
    var hideElementConfirm by mutableStateOf<HideElementConfirmInfo?>(null)
        private set

    /** Start the picker on the current tab (the ad-blocker settings' "Pick on page"). */
    fun startHideElementPicker() {
        browserBridge?.startHideElementPicker()
    }

    /** Stop the picker (the banner's Cancel). */
    fun stopHideElementPicker() {
        hideElementPickerActive = false
        browserBridge?.stopHideElementPicker()
    }

    /** The picker reported a selector — show the confirm dialog. */
    fun showHideElementConfirm(domain: String, selector: String) {
        hideElementConfirm = HideElementConfirmInfo(domain = domain, selector = selector)
    }

    /** The confirm dialog's Hide — add the `domain##selector` rule. */
    fun confirmHideElement() {
        val confirm = hideElementConfirm ?: return
        hideElementConfirm = null
        browserBridge?.confirmHideElement(confirm.domain, confirm.selector)
    }

    /** Dismiss the hide-element confirm dialog. */
    fun dismissHideElementConfirm() {
        hideElementConfirm = null
        browserBridge?.dismissHideElementConfirm()
    }

    /**
     * Switches the bottom tab. The page URL is NOT cleared here:
     * it belongs to the current browser tab (the host owns it), and
     * switching to Downloads / Settings and back must return to the
     * same page. Clearing it dropped the user to the NTP on every
     * return (phone-failure UX audit, 2026-12-03: start a download
     * → Downloads → Browser → home page, search gone). Home
     * ([goHome]) and back-to-NTP ([handleBack]) still clear it
     * deliberately — those are navigation, this is not.
     */
    fun go(tab: NavTab) {
        subPage = null
        menuOpen = false
        navTab = tab
    }

    fun toast(message: String) {
        toastMessage = message
        toastKey++
    }

    fun clearToast() {
        toastMessage = null
    }

    /**
     * Opens a shortcut or the search home. Shortcuts resolve through the
     * real [ShortcutUrls] table; "search" opens the configured search
     * engine's home page; anything else is treated as typed input (a URL
     * loads directly, other text searches with the configured engine).
     * "Add" opens the shortcut editor (spec 013, Phase A) — it is no
     * longer a toast-only tile.
     */
    fun openPage(name: String) {
        if (name == "Add") {
            shortcutEditorOpen = true
            return
        }
        val url = when {
            name == "search" -> SearchEngines.homeUrl(searchEngineId)
            ShortcutUrls.containsKey(name) -> ShortcutUrls.getValue(name)
            else -> SearchEngines.resolveInput(searchEngineId, name)
        }
        openUrl(url)
    }

    /** Loads a real https URL in the current tab (opening one when there is none). */
    fun openUrl(url: String) {
        val bridge = browserBridge
        if (bridge != null) {
            bridge.openOrLoadUrl(url)
        } else {
            pageUrl = url
            updateLocalTabUrl(url)
        }
    }

    private fun updateLocalTabUrl(url: String) {
        val current = tabs.lastOrNull() ?: return
        val index = tabs.indexOf(current)
        tabs[index] = current.copy(url = url, title = hostOf(url) ?: current.title)
    }

    fun addTab(announce: Boolean = false) {
        val bridge = browserBridge
        if (bridge != null) {
            bridge.openTab(null, incognito = false)
            if (announce) toast("New tab opened")
            return
        }
        tabs.add(BrowserTab(nextId++, "New tab"))
        if (announce) toast("New tab opened")
    }

    /** Opens a real incognito tab (IncognitoManager session + INCOGNITO engine tab). */
    fun openIncognitoTab() {
        val bridge = browserBridge
        if (bridge == null) {
            toast("Incognito needs the browser engine")
            return
        }
        if (!bridge.isIncognitoAvailable()) {
            toast(bridge.incognitoUnsupportedReason())
            return
        }
        bridge.openTab(null, incognito = true)
        toast("Incognito tab opened")
    }

    /** Switches to a tab (real engine tab when it has one) and closes the switcher. */
    fun switchTab(id: Long) {
        val tab = tabs.firstOrNull { it.id == id } ?: return
        tabsOpen = false
        val bridge = browserBridge
        if (bridge != null && tab.engineTabId != null) {
            if (!bridge.switchEngineTab(tab.engineTabId)) {
                pageUrl = tab.url
            }
            return
        }
        pageUrl = tab.url
    }

    /** Aakhri tab band ho to ek naya tab khul jata hai. */
    fun closeTab(id: Long) {
        val tab = tabs.firstOrNull { it.id == id } ?: return
        val bridge = browserBridge
        if (bridge != null && tab.engineTabId != null) {
            bridge.closeEngineTab(tab.engineTabId)
        } else {
            tabs.removeAll { it.id == id }
            if (tabs.isEmpty()) addTab()
        }
        // "Tab closed — Undo" (spec 021 A-18): the host captured the
        // tab in Recently closed, so the snackbar offers it back.
        // Incognito tabs are never recorded, so there is nothing to
        // undo for them. Close-all has no snackbar — Recently closed
        // is its longer-lived path.
        if (!tab.isIncognito) {
            tabClosedUndo = ClosedTabUndo(tab)
            tabClosedUndoKey++
        }
    }

    /**
     * Creates a new group and puts the current tab in it (the menu's
     * "Add tab to new group", spec 013 A5). The bridge groups the
     * host's current tab and returns its engine id; this creates the
     * group's display metadata (name "Group 1", "Group 2", … + the
     * next palette colour) for that id. The group is only added when
     * the engine actually grouped a tab — never a metadata-only group.
     */
    fun groupCurrentTab() {
        val bridge = browserBridge
        if (bridge == null) {
            toast("Tab groups need the browser engine")
            return
        }
        val engineTabId = bridge.groupCurrentTab()
        if (engineTabId == null) {
            toast("No tab to group")
            return
        }
        val group = nextGroup()
        // The engine already grouped the tab under a fresh id; move it
        // to this named group so the metadata and the engine agree.
        bridge.setTabGroup(engineTabId, group.id)
        tabGroups.add(group)
        toast("Tab added to ${group.name}")
    }

    /** Real clear-data through the browser host (cookies, cache, storage, form data, HTTP auth). */
    fun clearBrowsingData() {
        val bridge = browserBridge
        if (bridge == null) {
            toast("Clearing data needs the browser engine")
            return
        }
        if (bridge.clearBrowsingData(history = true, cookies = true, cache = true)) toast("Browsing data cleared")
        else toast("Browsing data could not be cleared")
    }

    // ---- Clear browsing data dialog (spec 021 A-06) ----
    /** The time range for the clear-browsing-data dialog (Chrome's ranges). */
    enum class ClearDataRange(val label: String, val millis: Long?) {
        Last15Min("Last 15 minutes", 15L * 60 * 1000),
        LastHour("Last hour", 60L * 60 * 1000),
        Last24Hours("Last 24 hours", 24L * 60 * 60 * 1000),
        Last7Days("Last 7 days", 7L * 24 * 60 * 60 * 1000),
        Last4Weeks("Last 4 weeks", 28L * 24 * 60 * 60 * 1000),
        AllTime("All time", null),
    }

    /** True while the clear-browsing-data dialog is open. */
    var clearDataDialogOpen by mutableStateOf(false)

    /** Opens the clear-browsing-data dialog (the menu action — never clears directly). */
    fun requestClearBrowsingData() {
        clearDataDialogOpen = true
    }

    /**
     * The dialog's confirm step. History is cleared for the selected
     * time range only (entries carry `visitedAt`); cookies and cache
     * are cleared completely — Android WebView has no time-filtered
     * clear for them, and the dialog says so. Nothing is cleared
     * without this call.
     */
    fun confirmClearBrowsingData(
        range: ClearDataRange,
        clearHistory: Boolean,
        clearCookies: Boolean,
        clearCache: Boolean,
    ) {
        if (!clearHistory && !clearCookies && !clearCache) return
        clearDataDialogOpen = false
        if (clearHistory) {
            val cutoff = range.millis?.let { System.currentTimeMillis() - it }
            // Keep only entries OLDER than the cutoff (outside the
            // range); the range itself is removed. All time has no
            // cutoff, so nothing is kept.
            val keep: (Long) -> Boolean = { visitedAt -> cutoff != null && visitedAt < cutoff }
            visitedPages.removeAll { !keep(it.visitedAt) }
            history.removeAll { !keep(it.visitedAt) }
            onHistoryChange?.invoke(history.toList())
        }
        val bridge = browserBridge
        if (bridge == null) {
            toast("Clearing data needs the browser engine")
            return
        }
        if (bridge.clearBrowsingData(clearHistory, clearCookies, clearCache)) {
            toast("Browsing data cleared")
        } else {
            toast("Browsing data could not be cleared")
        }
    }

    /**
     * True when the tab's WebView actually stepped back an entry.
     * The bridge reads the tab's history live ([WebPageTab.canGoBack]
     * → [WebView.canGoBack]) and reports false when there is nothing
     * to go back to — unlike [canGoBack], which is cached from the
     * last tab-change and goes stale mid-navigation (sim run 2 S11).
     * False also when there is no bridge to ask.
     */
    fun goBack(): Boolean {
        return browserBridge?.goBackCurrent() == true
    }

    /**
     * System-Back decision (spec 021 A-01), extracted from the
     * composable BackHandler so it is unit-testable. Back navigates
     * the tab's WebView history first (Chrome) — only at the tab's
     * first entry does Back drop to the NTP, and only from the NTP
     * does it return to the Downloads tab. Browser is the launch
     * home (owner call 2026-12-03, 1DM parity: 1DM opens straight
     * into the browser); Downloads stays the back-navigation home,
     * one tap away on the bottom bar.
     * Fullscreen, sheets, menus, the tab switcher, sub-pages and
     * every overlay (the NTP library screens, the site-info sheet,
     * the VS picker, the download editor, the find bar) are
     * dismissed before any navigation. The page branches run
     * only on the Browser tab (phone-failure UX audit, 2026-12-03):
     * the page URL is now preserved across bottom-tab switches, so
     * Back on Downloads must never drive the hidden WebView's
     * history — it just returns to Downloads (a no-op there).
     */
    fun handleBack() {
        when {
            fullscreenActive -> hideFullscreen()
            // Chrome: back closes the focused omnibox first — it is
            // the topmost surface while open — before any navigation
            // or tab switch. Without this, back on a page with the
            // omnibox open would navigate the page back, and on the
            // NTP it would exit the app.
            omniboxOpen -> omniboxOpen = false
            sheetOpen -> sheetOpen = false
            menuOpen -> menuOpen = false
            tabsOpen -> tabsOpen = false
            subPage != null -> subPage = null
            // CP-BRW-1 (Batch B5): the overlays opened from the NTP
            // menu (bookmarks / history / reading list) and the page
            // sheets (site info, VS picker, download editor, find
            // bar) close on Back BEFORE any navigation. Without
            // these branches Back on the NTP fell through to
            // go(Downloads) with History open, and on a page it
            // drove goBack() / dropped to the NTP while the overlay
            // stayed open (the VS picker showing the previous page's
            // videos over a navigated-back page; the find bar up
            // while the page moved underneath; the site-info sheet
            // showing the old host's settings). Order is topmost
            // first per the NeoDmApp render order (later children
            // draw above earlier ones): the site-info sheet above
            // the VS picker above the download editor above the
            // full-screen library overlays, with the find bar — a
            // toolbar replacement in the base screen — below them
            // all. Each branch closes exactly one layer, so a second
            // Back reaches the next one; the page branches below
            // only run once every overlay is closed.
            siteInfoOpen -> siteInfoOpen = false
            vsPickerOpen -> closeVsPicker()
            downloadEditorTarget != null -> closeDownloadEditor()
            bookmarksOpen -> bookmarksOpen = false
            historyOpen -> historyOpen = false
            readingListOpen -> readingListOpen = false
            findBarOpen -> closeFindBar()
            navTab == NavTab.Browser && pageUrl != null && canGoBack -> {
                // Sim run 2 S11: `canGoBack` is cached from the last
                // tab-change (the host refreshes it only there) and
                // is stale mid-navigation — after Back #1 consumes
                // the last entry, a rapid Back #2 still sees true
                // and would re-issue goBack() against the consumed
                // entry (a no-op) instead of dropping to the NTP.
                // `goBack()` reports live whether an entry was
                // actually consumed; false means the tab is at its
                // first entry, so Back drops to the NTP per the
                // contract above. A null bridge cannot answer, so
                // it keeps the old no-op.
                if (browserBridge != null && !goBack()) pageUrl = null
            }
            navTab == NavTab.Browser && pageUrl != null -> pageUrl = null
            else -> go(NavTab.Downloads)
        }
    }

    /**
     * Sim run 3 S09: Forward from the NTP restores the first entry
     * instead of skipping it. Back drops to the NTP (`pageUrl =
     * null`) while the WebView stays at its first entry — the NTP is
     * a UI overlay, not a history position — so a raw
     * `goForwardCurrent()` would step idx 0 -> 1 (wikipedia.org) and
     * skip example.com. The NTP is "before the first entry": Forward
     * from it restores the current entry (the WebView is already
     * there, so no navigation is needed) and later Forwards step
     * normally. Back/Forward stay exact inverses across the NTP drop.
     * The live `backForwardEntries()` read (not the cached
     * `canGoForward`) decides: only index 0 restores, anything else
     * falls through to the raw forward.
     */
    fun goForward() {
        val bridge = browserBridge
        if (pageUrl == null && bridge != null) {
            val (entries, index) = bridge.backForwardEntries()
            if (index == 0 && entries.isNotEmpty() && entries[0].url.isNotBlank()) {
                pageUrl = entries[0].url
                return
            }
        }
        bridge?.goForwardCurrent()
    }

    fun reloadPage() {
        browserBridge?.reloadCurrent()
    }

    /** Toggles the real desktop-site flag; the WebView engine applies the desktop UA mode. */
    fun toggleDesktopSite() {
        desktopSite = !desktopSite
        browserBridge?.setDesktopSite(desktopSite)
    }

    /**
     * The warn-before-data dialog is pending — either entry point
     * (spec 023 B-01): the Add-sheet URL ([pendingWarnUrl]) or a
     * browser capture ([pendingWarnCapture]). The dialog must watch
     * this, not just the URL — before this fix only the URL parked
     * a visible dialog, so a browser download held here vanished
     * silently: no dialog, no toast, no row, no error.
     */
    val warnDialogPending: Boolean
        get() = pendingWarnUrl != null || pendingWarnUrlQueue.isNotEmpty() || pendingWarnCapture != null

    /** How many downloads the warn dialog is about (1 = the usual single start). */
    val pendingWarnCount: Int
        get() = (if (pendingWarnUrl != null) 1 else 0) + pendingWarnUrlQueue.size +
            (if (pendingWarnCapture != null) 1 else 0)

    /**
     * The file the warn dialog is about (null unless exactly one
     * download is parked): the dialog names the file instead of
     * asking about an anonymous "this download" (phone-failure UX
     * audit, 2026-12-03 — the editor had already closed, so the
     * user could no longer see which file the dialog meant).
     */
    val pendingWarnFileName: String?
        get() = when {
            pendingWarnCapture != null && pendingWarnUrl == null && pendingWarnUrlQueue.isEmpty() ->
                pendingWarnCapture?.let { it.fileNameOverride ?: fileNameOf(it.url) }
            pendingWarnUrl != null && pendingWarnCapture == null && pendingWarnUrlQueue.isEmpty() ->
                pendingWarnUrl?.let { fileNameOf(it) }
            else -> null
        }

    /** The user confirmed the pending mobile-data download: start it now. */
    fun confirmWarnDownload() {
        pendingWarnCapture?.let { startCaptureNow(it) }
        pendingWarnCapture = null
        pendingWarnUrl?.let { startDownloadNow(it) }
        pendingWarnUrlQueue.forEach { startDownloadNow(it) }
        pendingWarnUrl = null
        pendingWarnUrlQueue = emptyList()
    }

    /** The user cancelled the pending mobile-data download. */
    fun cancelWarnDownload() {
        // The cancelled start never enqueues — its SW drain (if
        // any) is closed instead of leaking the page-side stream.
        pendingWarnCapture?.swPrepared?.close()
        pendingWarnCapture = null
        pendingWarnUrl = null
        pendingWarnUrlQueue = emptyList()
    }

    // ---- Storage permission (Beta Bug 3, Fulguris shape) ----
    /** True when a storage permission request must run before this start (API 29–32, not yet granted). */
    fun needsStoragePermission(): Boolean =
        StoragePermissionGate.needsRequest(deviceApiLevel, storageGranted)

    /**
     * The permission result, from the host's launcher. On grant the
     * held start re-enters the GATED entry point (not the `Now`
     * variant): the permission gate now passes, and the roaming /
     * cap / warn gates still run. On denial the held start is
     * RETAINED (phone-failure UX audit, 2026-12-03): the old code
     * dropped it, so the rationale's "Try again" re-asked the
     * permission and then — with nothing held — started nothing,
     * and the user had to redo the whole capture/editor flow. The
     * denial drives the rationale dialog (first denial) or the
     * Settings dialog (permanent denial, or denied twice); a grant
     * after either resumes the held start. Only an explicit abandon
     * ([abandonHeldStorageStart]) drops it.
     */
    fun onStoragePermissionResult(granted: Boolean, permanentlyDenied: Boolean) {
        storageGranted = granted
        if (granted) {
            pendingStorageUrl?.let { startDownload(it) }
            pendingStorageCapture?.let { startCapture(it) }
            pendingStorageUrl = null
            pendingStorageCapture = null
            // Flow 3: a held editor open resumes now — the
            // permission was asked BEFORE the editor, so the
            // re-open passes the gate and the editor appears.
            pendingStorageEditor?.let { open -> open() }
            pendingStorageEditor = null
            return
        }
        storageDenials++
        if (permanentlyDenied || storageDenials >= 2) {
            storageRationaleVisible = false
            storageSettingsVisible = true
        } else {
            storageRationaleVisible = true
        }
    }

    /** The user accepted the rationale — ask for the permission again. */
    fun retryStoragePermission() {
        storageRationaleVisible = false
        storageLaunchRequest++
    }

    /**
     * The user dismissed a storage dialog to go to system Settings
     * ("Open Settings") — the dialogs hide but the held start is
     * RETAINED, so granting in Settings resumes it on return
     * (MainActivity.onResume re-enters the result). Dropping the
     * held start is [abandonHeldStorageStart], not this.
     */
    fun cancelStoragePermission() {
        storageRationaleVisible = false
        storageSettingsVisible = false
    }

    /**
     * The user abandoned the held storage-permission start (the
     * rationale / Settings dialog's Cancel or dismiss): the held
     * start is dropped — its SW drain closed, its session cookie
     * wiped — instead of leaking the page-side stream (phone-failure
     * UX audit, 2026-12-03). This is the ONLY path that drops a
     * held storage start besides a grant consuming it.
     */
    fun abandonHeldStorageStart() {
        val held = pendingStorageUrl != null || pendingStorageCapture != null || pendingStorageEditor != null
        pendingStorageUrl = null
        pendingStorageCapture?.sessionCookie?.fill('\u0000')
        pendingStorageCapture?.swPrepared?.close()
        pendingStorageCapture = null
        pendingStorageEditor = null
        storageRationaleVisible = false
        storageSettingsVisible = false
        if (held) toast("Download cancelled")
    }

    // ---- Link context menu (spec 016, §4 — long-press a link) ----
    /** The host long-pressed a link — shows the menu for it. */
    fun showLinkMenu(url: String, linkText: String? = null) {
        linkMenuUrl = url.trim()
        linkMenuText = linkText?.trim()?.takeIf { it.isNotBlank() }
    }

    /** The anchor text of the menu's link (spec 021 B-07; null = the page gave none). */
    var linkMenuText by mutableStateOf<String?>(null)
        private set

    /** Closes the link menu without acting. */
    fun closeLinkMenu() {
        linkMenuUrl = null
        linkMenuText = null
    }

    /** Opens the menu's link in a new tab (and switches to it). */
    fun openLinkInNewTab() {
        val url = linkMenuUrl ?: return
        linkMenuUrl = null
        linkMenuText = null
        browserBridge?.openTab(url, incognito = false)
    }

    /**
     * Opens the menu's link in a new tab and offers the group picker
     * for it (spec 021 B-07 — the A-09 picker, opened for the tab the
     * link just created). No engine = no new tab (like Open in new
     * tab), so there is nothing to group.
     */
    fun openLinkInNewTabInGroup() {
        val url = linkMenuUrl ?: return
        linkMenuUrl = null
        linkMenuText = null
        val tab = browserBridge?.openTab(url, incognito = false) ?: return
        val engineTabId = tab.engineTabId ?: return
        openGroupPicker(engineTabId)
    }

    /** Copies the menu's link text (spec 021 B-07; only offered when the page gave anchor text). */
    fun copyLinkText() {
        val text = linkMenuText ?: return
        linkMenuUrl = null
        linkMenuText = null
        val copy = onCopyLink
        if (copy != null) copy(text) else toast("Copy is not available")
    }

    /** Downloads the menu's link — through the download editor. */
    fun downloadLink() {
        val url = linkMenuUrl ?: return
        linkMenuUrl = null
        linkMenuText = null
        openDownloadEditorForLink(url)
    }

    /** Copies the menu's link (the host's clipboard hook). */
    fun copyLinkMenu() {
        val url = linkMenuUrl ?: return
        linkMenuUrl = null
        linkMenuText = null
        val copy = onCopyLink
        if (copy != null) copy(url) else toast("Copy is not available")
    }

    /** Shares the menu's link (the host's share hook). */
    fun shareLinkMenu() {
        val url = linkMenuUrl ?: return
        linkMenuUrl = null
        linkMenuText = null
        val share = onShareLink
        if (share != null) share(url) else toast("Sharing is not available")
    }

    /** Opens the menu's link in an incognito tab. */
    fun openLinkInIncognitoTab() {
        val url = linkMenuUrl ?: return
        linkMenuUrl = null
        linkMenuText = null
        val bridge = browserBridge ?: return
        if (!bridge.isIncognitoAvailable()) {
            toast(bridge.incognitoUnsupportedReason())
            return
        }
        bridge.openTab(url, incognito = true)
    }

    // ---- Image context menu (spec 019 — long-press an image) ----
    /** The image a long-press opened the context menu for (null = menu closed). */
    var imageMenuUrl by mutableStateOf<String?>(null)
        private set

    /** The link the image sits in, if any (null = the image is not linked). */
    var imageMenuLinkUrl by mutableStateOf<String?>(null)
        private set

    /** The host long-pressed an image — shows the menu for it. */
    fun showImageMenu(imageUrl: String, linkUrl: String?) {
        imageMenuUrl = imageUrl.trim()
        imageMenuLinkUrl = linkUrl?.trim()
    }

    /** Closes the image menu without acting. */
    fun closeImageMenu() {
        imageMenuUrl = null
        imageMenuLinkUrl = null
    }

    /** Opens the menu's image in a new tab. */
    fun openImageInNewTab() {
        val url = imageMenuUrl ?: return
        closeImageMenu()
        browserBridge?.openTab(url, incognito = false)
    }

    /** Downloads the menu's image — through the download editor. */
    fun downloadImage() {
        val url = imageMenuUrl ?: return
        closeImageMenu()
        openDownloadEditorForLink(url)
    }

    /** Copies the menu's image URL (the host's clipboard hook). */
    fun copyImageUrl() {
        val url = imageMenuUrl ?: return
        closeImageMenu()
        val copy = onCopyLink
        if (copy != null) copy(url) else toast("Copy is not available")
    }

    /** Shares the menu's image URL (the host's share hook). */
    fun shareImageUrl() {
        val url = imageMenuUrl ?: return
        closeImageMenu()
        val share = onShareLink
        if (share != null) share(url) else toast("Sharing is not available")
    }

    /**
     * Searches the menu's image with Google Lens (spec 021 B-07):
     * Lens's upload-by-URL endpoint opens in the current tab.
     */
    fun searchImageWithLens() {
        val url = imageMenuUrl ?: return
        closeImageMenu()
        val encoded = java.net.URLEncoder.encode(url, "UTF-8")
        openUrl("https://lens.google.com/uploadbyurl?url=$encoded")
    }

    // ---- Download editor (spec 016, §6 — the 1DM editor dialog) ----
    /**
     * Opens the editor for an arbitrary link (the long-press menu's Download).
     * Spec 025 §4 (SW trigger fix 2026-12-03, R-1): when a browser
     * bridge is present, the HOST opens the editor — it prepares the
     * SW drain first when the tab's worker can serve the URL, so a
     * first-time worker-served download drains instead of fetching
     * over plain HTTP. Without a bridge (tests / preview) the plain
     * local editor opens, as before.
     */
    fun openDownloadEditorForLink(url: String, mimeType: String? = null, sizeBytes: Long? = null) {
        // Flow 3: storage permission is asked once, at first
        // download, BEFORE the editor — never mid-flow. The open
        // is held and resumes on grant (a second open replaces
        // the held one, like the single-slot held starts).
        if (needsStoragePermission()) {
            pendingStorageEditor = { openDownloadEditorForLink(url, mimeType, sizeBytes) }
            storageLaunchRequest++
            return
        }
        val bridge = browserBridge
        if (bridge != null) {
            bridge.openLinkDownloadEditor(url.trim(), mimeType, sizeBytes)
            return
        }
        downloadEditorTarget = DownloadEditorTarget(
            url = url.trim(),
            fileName = fileNameOf(url.trim()),
            mimeType = mimeType,
            sizeBytes = sizeBytes,
        )
    }

    /**
     * Spec 025 UX-23: opens the editor for a split A/V media pair
     * (video + audio as separate links). [url] is the video leg; the editor shows both
     * links and the confirm enqueues them as one download with the
     * audio leg attached, so the engine can fetch + mux both.
     */
    fun openDownloadEditorForAv(
        videoUrl: String,
        audioUrl: String?,
        fileName: String? = null,
        mimeType: String? = null,
        sizeBytes: Long? = null,
    ) {
        // Flow 3: the storage gate runs before the editor (see
        // openDownloadEditorForLink).
        if (needsStoragePermission()) {
            pendingStorageEditor = { openDownloadEditorForAv(videoUrl, audioUrl, fileName, mimeType, sizeBytes) }
            storageLaunchRequest++
            return
        }
        downloadEditorTarget = DownloadEditorTarget(
            url = videoUrl.trim(),
            fileName = fileName ?: fileNameOf(videoUrl.trim()),
            mimeType = mimeType,
            sizeBytes = sizeBytes,
            audioUrl = audioUrl?.trim()?.takeIf { it.isNotBlank() },
        )
    }

    /**
     * Lane F (VS Engine): opens the editor for a resolved PLAYLIST
     * (HLS/DASH video). The target is set directly — a manifest URL
     * must never go through the SW prepare (same as
     * [openDownloadEditorForAv]): the manifest is not the file, the
     * engine fetches the segments itself. The storage gate runs
     * before the editor, like every other open path.
     */
    fun openDownloadEditorForPlaylist(resolved: VsResolvedDownload) {
        if (needsStoragePermission()) {
            pendingStorageEditor = { openDownloadEditorForPlaylist(resolved) }
            storageLaunchRequest++
            return
        }
        downloadEditorTarget = VsDownloadMapping.toPlaylistEditorTarget(resolved)
    }

    /**
     * B4 (CP-403, P1-VS-1): opens the editor for a resolved DIRECT
     * file (a single video/audio file). Mirrors
     * [openDownloadEditorForPlaylist]: the target is set directly —
     * the resolved session (referer / UA / cookies / headers)
     * travels with it, so the editor confirm enqueues with the
     * session the probe used instead of the current tab URL. The
     * long-press path (`openDownloadEditorForLink` → the host's SW
     * prepare) is untouched — only the VS path uses this.
     */
    fun openDownloadEditorForDirect(resolved: VsResolvedDownload) {
        if (needsStoragePermission()) {
            pendingStorageEditor = { openDownloadEditorForDirect(resolved) }
            storageLaunchRequest++
            return
        }
        downloadEditorTarget = VsDownloadMapping.toDirectEditorTarget(resolved)
    }

    /** Closes the editor without starting anything. */
    fun closeDownloadEditor() {
        downloadEditorTarget = null
        downloadEditorBlobRequest = null
        onDownloadEditorClosed?.invoke()
        // B15 (CP-BRW-2): the confirm flag is true only during the
        // close callback of a confirm — reset it here, after the
        // callback, so a later dismiss can never see a stale true.
        lastEditorCloseWasConfirm = false
    }

    /**
     * Spec 025 Batch G1 (§9): called when the editor closes (confirm
     * or cancel) — the host sets it to release the blob the editor
     * retained while open (a blob must not be evicted while the user
     * is still deciding). Null = no blob was retained.
     */
    var onDownloadEditorClosed: (() -> Unit)? = null

    /** The blob request behind a blob editor target (null = a normal download). */
    var downloadEditorBlobRequest by mutableStateOf<BrowserDownloadRequest?>(null)
        private set

    /** The host confirms a blob download: the core reads the bytes out of the page. */
    var onConfirmBlobDownload: ((BrowserDownloadRequest, String) -> Unit)? = null

    /** Opens the editor for a browser download request (the core's hand-off — spec 019). */
    fun openDownloadEditorForRequest(request: BrowserDownloadRequest) {
        // Flow 3: the storage gate runs before the editor (see
        // openDownloadEditorForLink).
        if (needsStoragePermission()) {
            pendingStorageEditor = { openDownloadEditorForRequest(request) }
            storageLaunchRequest++
            return
        }
        downloadEditorBlobRequest = if (request.isBlob) request else null
        downloadEditorTarget = DownloadEditorTarget(
            url = request.url,
            fileName = request.filename,
            mimeType = request.mimeType,
            sizeBytes = request.contentLength.takeIf { it > 0 },
            isBlob = request.isBlob,
            correctedFileName = request.correctedFilename,
        )
    }

    /**
     * Starts the editor's download: the name / folder / parts the user
     * picked, plus the browser session (referrer = the page,
     * user-agent = the tab's UA, source = BROWSER). The session cookie
     * + page request headers travel with the request (Gap 2) — the
     * engine moves the cookie into the credential store at enqueue
     * and stores only the alias on the row, so a login-protected
     * capture no longer enqueues without a session and 403s. The
     * same start gates as [startDownload] apply (roaming / cap /
     * warn). A blob target does NOT enqueue — the host hands it to the
     * core, which reads the bytes out of the page. A refresh target
     * does NOT enqueue either — the dialog calls
     * [confirmRefreshDownloadEditor] instead (same row, new URL).
     *
     * The request is built BEFORE the editor closes (Gap 1): the
     * host's `onDownloadEditorClosed` must see
     * [lastConfirmedSwPreparedId] already set, or it would close a
     * SW drain the engine now owns.
     */
    fun confirmDownloadEditor(
        name: String,
        parts: Int?,
        folder: String?,
        /** Spec 025 UX-23: the (possibly edited) video link — null = the target's URL. */
        videoUrl: String? = null,
        /** Spec 025 UX-23: the (possibly edited) audio link — null = the target's audio leg. */
        audioUrl: String? = null,
        /** Spec 025 Batch G1 (§9): the hidden toggle — the row's `hidden`. */
        hidden: Boolean = false,
        /** Spec 025 Batch G1 (§9): the system-downloader checkbox — the row's `systemDownload`. */
        systemDownload: Boolean = false,
        /** Round 1 slim editor, "More options": the speed-limit row — null = no limit. */
        speedLimitBps: Long? = null,
        /** Round 1 slim editor, "More options": the "Start" row — false = "Later" (row rests PAUSED). */
        startNow: Boolean = true,
        /** Round 1 slim editor, "More options": the "Wi-Fi only" row. */
        wifiOnly: Boolean = false,
    ) {
        val target = downloadEditorTarget ?: return
        val blobRequest = downloadEditorBlobRequest
        val cleanName = name.trim().ifBlank { fileNameOf(target.url) }
        if (target.isBlob) {
            // The editor closes on confirm (the callback releases the
            // blob the host retained while the editor was open).
            closeDownloadEditor()
            val confirmBlob = onConfirmBlobDownload
            if (blobRequest != null && confirmBlob != null) {
                confirmBlob(blobRequest, cleanName)
            } else {
                // B22 (silence audit): a blob target with no request
                // or no host hook used to close the editor and drop
                // the confirm without a word — the user tapped Start
                // and nothing downloaded. Name the failure.
                toast("Could not start download")
            }
            return
        }
        if (target.refreshDownloadId != null) {
            // A refresh target must go through the replace path, never
            // enqueue — the dialog calls confirmRefreshDownloadEditor
            // instead; reaching here is a caller bug, so do nothing
            // rather than enqueueing a duplicate row.
            downloadEditorTarget = target
            return
        }
        val cleanFolder = folder?.trim()?.takeIf { it.isNotBlank() }
        if (cleanFolder != null) recordFolderUsed(cleanFolder)
        // Lane F (VS Engine): a playlist target enqueues as PLAYLIST
        // (the `MediaFlow.buildPlaylistRequest` pattern) — the
        // manifest URL is not the file, so the byte-range planner and
        // the HTTP probe are skipped and the segment list is the
        // download. Parts do not apply (the engine uses its playlist
        // parallelism), the audio rides as its own leg
        // (`playlistAudioSegments` — never a separate `audioUri` leg,
        // and never flattened into the video list, B8), and there is
        // no SW drain (the manifest never went through the prepare).
        val isPlaylist = target.playlistSegments != null
        val request = EnqueueRequest(
            url = videoUrl?.trim()?.takeIf { it.isNotBlank() } ?: target.url,
            fileNameOverride = cleanName,
            requestedConnections = if (isPlaylist) null else parts,
            transferKind = if (isPlaylist) TransferKind.PLAYLIST else TransferKind.RANGE,
            segments = target.playlistSegments,
            audioSegments = target.playlistAudioSegments,
            estimatedTotalBytes = target.estimatedTotalBytes,
            // Round 1 slim editor, "More options": the per-download
            // speed cap (null = no limit; the global cap still applies).
            speedLimitBytesPerSec = speedLimitBps,
            destination = cleanFolder,
            // Spec 025 UX-23: the separate audio leg (null = a
            // single-leg download); the engine's A/V split (§26)
            // fetches it as the second leg and muxes both. A
            // playlist target carries its audio as its own leg
            // (`audioSegments` — B8) instead — never a separate
            // `audioUri` leg.
            audioUri = if (isPlaylist) null else audioUrl?.trim()?.takeIf { it.isNotBlank() } ?: target.audioUrl,
            referrer = target.referer?.takeIf { it.isNotBlank() }
                ?: pageUrl?.takeIf { it.isNotBlank() && it != "about:blank" },
            // Gap 17 (2026-12-03): the CAPTURED user-agent wins —
            // the global browserUserAgent is the CURRENT tab's UA,
            // which may have changed since the capture (a tab
            // switch, a desktop-mode toggle on another tab).
            userAgent = target.userAgent?.takeIf { it.isNotBlank() } ?: browserUserAgent,
            // Gap 2 (2026-12-03): the session cookie + page request
            // headers travel with the request. The cookie rides as a
            // CharArray (never a String — a data class's toString
            // would print a String into logs); the engine moves it
            // into the credential store at enqueue, stores only the
            // alias on the row, and wipes the array. Sensitive
            // headers are stripped before storing (the engine drops
            // them again on the read side).
            sessionCookie = target.cookies?.takeIf { it.isNotBlank() }?.toCharArray(),
            additionalHeaders = DownloadHandoff.stripSensitiveHeaders(target.additionalHeaders),
            // Gap 17 (2026-12-03): the listener's Content-Disposition
            // travels too (the engine's filename fallback).
            contentDisposition = target.contentDisposition,
            // Gap 1 (2026-12-03): the SW drain travels too — the
            // engine drains the worker's stream instead of fetching
            // the URL over plain HTTP. A playlist target never has
            // one (the manifest never went through the prepare).
            swPrepared = if (isPlaylist) null else target.swPrepared,
            sourceType = if (target.isServiceWorker) SourceType.SERVICE_WORKER else SourceType.BROWSER,
            // Spec 022 (S-4 / A-02): a download started from an
            // incognito tab is tagged so it never enters history.
            incognito = currentBrowserTab?.isIncognito == true,
            // Spec 025 Batch G1 (§9): the editor's hidden toggle +
            // system-downloader checkbox.
            hidden = hidden || target.hidden,
            systemDownload = systemDownload || target.systemDownload,
            // Round 1 slim editor, "More options": the "Start" row
            // (false = "Later", the row rests PAUSED) + the
            // "Wi-Fi only" row (true = Wi-Fi only for this download).
            startNow = startNow,
            wifiOnly = wifiOnly,
        )
        // The confirmed SW Prepared's id, recorded BEFORE the editor
        // closes: the host's onDownloadEditorClosed must not close a
        // drain the engine now owns (a dismiss closes it instead).
        lastConfirmedSwPreparedId = request.swPrepared?.id
        // B15 (CP-BRW-2): the confirm record — set BEFORE the editor
        // closes, same ordering as the SW id above: the host reads it
        // in onDownloadEditorClosed to tell a confirm (the hand-off
        // owns the download — a pending file-URL tab may close) from
        // a dismiss (nothing owns it — the tab stays). Only the
        // normal confirm sets it: a blob confirm has no file-URL tab
        // (its URL is a blob: URL) and a refresh confirm must never
        // close its tab (the refresh tab is the capture surface).
        lastEditorCloseWasConfirm = true
        // The editor closes on confirm (the callback releases the
        // blob the host retained while the editor was open).
        closeDownloadEditor()
        startCapture(request)
    }

    /**
     * The SW Prepared id the editor's last confirm handed to the
     * engine (spec 025 §4/§9, gap fix 2026-12-03, Gap 1): the host
     * reads it in `onDownloadEditorClosed` to tell a confirm
     * (engine owns the drain — do not close) from a dismiss (close
     * the drain, or the page-side stream leaks). Null = the last
     * editor close was not a SW confirm.
     */
    var lastConfirmedSwPreparedId: String? = null
        private set

    /**
     * Spec 025 B15 (CP-BRW-2): true only while [closeDownloadEditor]
     * runs for a confirm of the normal (non-blob, non-refresh) editor
     * — set in [confirmDownloadEditor] before the close, reset at the
     * end of [closeDownloadEditor] after the callback. The host reads
     * it in `onDownloadEditorClosed` to tell a confirm from a dismiss.
     * False = the last editor close was a dismiss (or no editor was
     * ever confirmed).
     */
    var lastEditorCloseWasConfirm: Boolean = false
        private set

    /**
     * Shares the editor's link WITH its link info (spec 025 §4/§9,
     * gap fix 2026-12-03, Gap 18): the filename + URL + audio leg +
     * referrer — the same context the row itself carries — instead
     * of the bare URL. Cookies / auth headers are never shared
     * (session secrets). The bridge's plain `shareUrl` stays
     * bare-URL (the History screen uses it).
     */
    fun shareEditorLink() {
        val target = downloadEditorTarget ?: return
        browserBridge?.shareUrl(
            DownloadHandoff.formatLinkInfo(
                fileName = target.fileName,
                url = target.url,
                audioUrl = target.audioUrl,
                referer = target.referer,
            ),
            target.fileName,
        )
    }

    /** Copies the editor's link info (see [shareEditorLink]). */
    fun copyEditorLink() {
        val target = downloadEditorTarget ?: return
        browserBridge?.copyLink(
            DownloadHandoff.formatLinkInfo(
                fileName = target.fileName,
                url = target.url,
                audioUrl = target.audioUrl,
                referer = target.referer,
            ),
        )
    }

    /**
     * Spec 025 Batch G1 (§10): the refresh editor's confirm — the
     * same row, new URL. Returns false when the row is gone (the
     * dialog toasts and closes). The engine re-probes the new URL
     * and validates name + size + ETag (match → resume at the same
     * offset, mismatch → restart with `REFRESHED_FILE_CHANGED`).
     */
    suspend fun confirmRefreshDownloadEditor(
        name: String,
        folder: String?,
        videoUrl: String? = null,
    ): Boolean {
        val target = downloadEditorTarget ?: return false
        val refreshId = target.refreshDownloadId ?: return false
        // Spec 025 §10 (final re-audit F-1, 2026-12-03): the
        // confirmed SW drain belongs to the engine now — record
        // its id BEFORE the editor closes, so the host's
        // onDownloadEditorClosed does not close a drain the engine
        // owns (same ordering as confirmDownloadEditor).
        lastConfirmedSwPreparedId = target.swPrepared?.id
        closeDownloadEditor()
        val cleanName = name.trim().ifBlank { fileNameOf(target.url) }
        val cleanFolder = folder?.trim()?.takeIf { it.isNotBlank() }
        if (cleanFolder != null) recordFolderUsed(cleanFolder)
        val engine = this.engine
        if (engine == null) {
            // No engine took the drain — close it here, or the
            // page-side stream leaks.
            target.swPrepared?.close()
            return false
        }
        val ok = engine.replaceUrlAndResume(
            refreshId,
            videoUrl?.trim()?.takeIf { it.isNotBlank() } ?: target.url,
            cleanName,
            cleanFolder,
            target.swPrepared,
        )
        if (!ok) {
            // The row is gone — the engine never took the drain.
            target.swPrepared?.close()
        }
        return ok
    }

    /**
     * Spec 025 Batch G1 (§9 editor): the check-URL probe — a HEAD
     * probe of the URL without creating a row. True when the probe
     * succeeds; false when it fails or the engine is unavailable
     * (the dialog toasts the outcome).
     */
    suspend fun probeDownloadUrl(url: String): Boolean {
        return engine?.probeUrl(url) ?: false
    }

    /**
     * Spec 025 Batch G1 (§9): opens the editor for a hand-off
     * `DownloadInfo` (the full form — normal, overlay-player, SW
     * Prepared, or refresh). The magnet form funnels here too; the
     * dialog shows the honest "torrents not available yet" for it.
     */
    fun openDownloadEditorForInfo(info: com.dreamsofts.neodm.browser.BrowserDownloadInfo) {
        downloadEditorBlobRequest = null
        downloadEditorTarget = DownloadEditorTarget(
            url = info.url,
            fileName = info.fileName,
            mimeType = info.mimeType,
            sizeBytes = info.contentLength.takeIf { it > 0 },
            isBlob = info.isBlob,
            audioUrl = info.audioUrl,
            referer = info.referer,
            contentDisposition = info.contentDisposition,
            additionalHeaders = info.additionalHeaders,
            cookies = info.cookies,
            linkType = info.linkType,
            isServiceWorker = info.isServiceWorker,
            isMagnet = info.isMagnet,
            preparedId = info.preparedId,
            refreshDownloadId = info.refreshDownloadId,
            systemDownload = info.systemDownload,
            hidden = info.hidden,
            folder = info.folder,
            // Gap 17 (2026-12-03): the captured UA travels into the
            // editor — the confirm uses THIS, never the global.
            userAgent = info.userAgent,
            // Gap 1 (2026-12-03): the SW drain travels into the
            // editor — the confirm passes it to the engine.
            swPrepared = info.swPrepared,
        )
    }

    /**
     * Spec 025 Batch G1 (§9): the skip-editor direct start — the
     * hand-off decided the editor is skipped (per-site flag or
     * global pref), so the download starts with the same gates as
     * the editor's Start (roaming / cap / warn-before-data — the
     * warn dialog is the deliberate divergence, it still applies).
     */
    fun directStartDownload(info: com.dreamsofts.neodm.browser.BrowserDownloadInfo) {
        val request = EnqueueRequest(
            url = info.url,
            fileNameOverride = info.fileName,
            destination = null,
            audioUri = info.audioUrl,
            referrer = info.referer?.takeIf { it.isNotBlank() }
                ?: pageUrl?.takeIf { it.isNotBlank() && it != "about:blank" },
            // Gap 17 (2026-12-03): the CAPTURED user-agent wins —
            // the global browserUserAgent is the CURRENT tab's UA.
            userAgent = info.userAgent?.takeIf { it.isNotBlank() } ?: browserUserAgent,
            // Gap 2 (2026-12-03): the session cookie + page request
            // headers travel with the request (see confirmDownloadEditor
            // — the engine moves the cookie into the credential store
            // at enqueue and wipes the array).
            sessionCookie = info.cookies?.takeIf { it.isNotBlank() }?.toCharArray(),
            additionalHeaders = DownloadHandoff.stripSensitiveHeaders(info.additionalHeaders),
            // Gap 17 (2026-12-03): the listener's Content-Disposition
            // travels too (the engine's filename fallback).
            contentDisposition = info.contentDisposition,
            // Gap 1 (2026-12-03): the SW drain travels too — the
            // engine drains the worker's stream instead of fetching
            // the URL over plain HTTP.
            swPrepared = info.swPrepared,
            sourceType = if (info.isServiceWorker) SourceType.SERVICE_WORKER else SourceType.BROWSER,
            incognito = currentBrowserTab?.isIncognito == true,
            hidden = info.hidden,
            systemDownload = info.systemDownload,
        )
        // Gap 1 (2026-12-03): the confirm record — the direct start
        // has no editor close, but the field stays truthful.
        lastConfirmedSwPreparedId = request.swPrepared?.id
        startCapture(request)
    }

    /**
     * Starts a download with full session context (the editor's
     * Start). The same gates as [startDownload] apply; a warn-gated
     * capture waits in [pendingWarnCapture] until confirmed.
     */
    fun startCapture(request: EnqueueRequest) {
        // Beta Bug 3: storage permission first (Fulguris shape) — the
        // start is held and the host asks, then re-enters here on grant.
        if (needsStoragePermission()) {
            // A displaced held start never enqueues, so its SW drain
            // is closed here instead of leaking (a Prepared holds a
            // live page-side stream against the bridge's open budget).
            pendingStorageCapture?.swPrepared?.close()
            pendingStorageCapture = request
            storageLaunchRequest++
            return
        }
        if (shouldBlockRoamingStart(stopOnRoaming, isRoaming)) {
            // Gap 2 (2026-12-03): a dropped request never enqueues,
            // so its session cookie is wiped here instead of at
            // enqueue (the value is never stored, never logged).
            request.sessionCookie?.fill('\u0000')
            // The same drop closes a prepared SW drain (a Prepared
            // holds a live page-side stream — never leaked).
            request.swPrepared?.close()
            toast("Roaming is on — downloads are paused until you are back on your home network")
            return
        }
        if (isDailyCapReached(dailyCapUsedBytes, dailyCapBytes)) {
            request.sessionCookie?.fill('\u0000')
            request.swPrepared?.close()
            toast("Daily mobile data cap reached")
            return
        }
        if (shouldWarnBeforeData(warnBeforeData, activeIsWifi)) {
            pendingWarnCapture?.swPrepared?.close()
            pendingWarnCapture = request
            return
        }
        startCaptureNow(request)
    }

    /** The real capture start (after the gates). Called directly only by [confirmWarnDownload]. */
    fun startCaptureNow(request: EnqueueRequest) {
        val current = engine
        if (current == null) {
            val name = request.fileNameOverride ?: fileNameOf(request.url)
            addDownload(name, extensionOf(name), 100f)
        } else {
            current.startCapture(request)
            announceDownloadStarted()
        }
    }

    // ---- Page error (spec 016 addendum — a failed load says so) ----
    /** A main-frame load failed — shows the error instead of a blank page (the toast stays as well). */
    fun showPageError(url: String, errorCode: Int, description: String?) {
        pageError = pageErrorFor(url, errorCode, description)
    }

    /** Clears the page error (a later navigation committed). */
    fun clearPageError() {
        pageError = null
    }

    /** Retries the failed page (reloads the current tab). */
    fun retryPageError() {
        pageError = null
        reloadPage()
    }

    // ---- Renderer crash (spec 023 B-04 — Chrome's "Aw, Snap!") ----
    /**
     * The current tab's renderer died (null = no crash showing).
     * Chrome shows a full-page "Aw, Snap!" with Reload — never a
     * silent blank tab and never a toast that vanishes while the
     * page stays dead. The host sets this from
     * `onRenderProcessGone`; the card's Reload recovers the tab.
     */
    var tabCrashed by mutableStateOf<TabCrashedInfo?>(null)
        private set

    /** The current tab's renderer died — shows the crash card. */
    fun showTabCrashed(url: String?, canRetry: Boolean = true) {
        tabCrashed = TabCrashedInfo(url?.takeIf { it.isNotBlank() }, canRetry = canRetry)
    }

    /** Clears the crash card (a later navigation committed, or the tab changed). */
    fun clearTabCrashed() {
        tabCrashed = null
    }

    /**
     * Spec 025 H (§12): tab construction failed (e.g. a broken
     * system WebView) — the non-cancelable error dialog shows until
     * the user dismisses it.
     */
    var tabCreateFailed by mutableStateOf(false)
        private set

    /**
     * Audit A7 (2026-12-03): the exception detail for the
     * tab-creation error dialog — 1DM's dialog content is the error
     * message + the exception class. Null when the dialog shows
     * without a detail (or is not showing).
     */
    var tabCreateFailedDetail by mutableStateOf<String?>(null)
        private set

    /**
     * Spec 025 H (§15): the ask-before-open-new-tab confirm — the
     * domain asking, or null when no confirm is showing. The host
     * holds the pop-up transport until the user answers; a denial
     * (or a dismiss) drops it and the tab never opens.
     */
    var openTabConfirm by mutableStateOf<String?>(null)
        private set

    /** The host asks before a site opens a new tab — shows the confirm. */
    fun showOpenTabConfirm(domain: String) {
        openTabConfirm = domain
    }

    /** The ask-before-open-new-tab confirm was answered. */
    fun answerOpenTabConfirm(allow: Boolean) {
        openTabConfirm = null
        browserBridge?.answerOpenTabConfirm(allow)
    }

    /** The confirm was dismissed — a denial (the tab never opens). */
    fun dismissOpenTabConfirm() {
        openTabConfirm = null
        browserBridge?.answerOpenTabConfirm(false)
    }

    /** A tab could not be created — shows the error dialog (audit A7: with the exception detail). */
    fun showTabCreateFailed(detail: String? = null) {
        tabCreateFailed = true
        tabCreateFailedDetail = detail?.takeIf { it.isNotBlank() }
    }

    /**
     * Dismisses the tab-creation error; the bridge closes the
     * browser when zero tabs remain (there is nothing to show).
     */
    fun dismissTabCreateFailed() {
        tabCreateFailed = false
        tabCreateFailedDetail = null
        browserBridge?.onTabCreateFailedDismissed()
    }

    /**
     * Reloads the crashed tab. The host's `reloadCurrent` rebuilds
     * a frozen tab's WebView from its saved state (a plain
     * `WebView.reload()` is a no-op once the renderer is gone), so
     * this one call recovers the tab.
     */
    fun reloadCrashedTab() {
        tabCrashed = null
        reloadPage()
    }

    /**
     * Spec 025 H (§13): closes the crashed tab from the crash card
     * (the "Close tab" action — the card only ever belongs to the
     * current tab). The card clears first; the host's close captures
     * the tab in Recently closed, so the snackbar still offers it
     * back.
     */
    fun closeCrashedTab() {
        tabCrashed = null
        val engineId = currentTabEngineId
        val uiTab = tabs.firstOrNull { it.engineTabId == engineId }
        if (uiTab != null) closeTab(uiTab.id)
    }

    /** Spec 025 H (§13): closes the browser from the crash card (the "Close browser" action). */
    fun closeBrowser() {
        browserBridge?.closeBrowser()
    }

    // ---- Tab drawer (spec 016, §5) ----

    /** "+" button: opens the sheet. */
    fun openAddSheet(url: String = if (isDemo) SAMPLE_URL else "") {
        sheetUrl = url
        sheetOpen = true
    }

    /**
     * New download: the Beta settings gates run first, then the real
     * start ([startDownloadNow]). Gates, in order: roaming (refused),
     * daily cap (refused when reached), warn-before-data (asks on
     * cellular). Every entry point (Add sheet, feed card Get, browser
     * download listener) goes through here, so one gate covers them
     * all. Hands the URL to the engine when present, otherwise adds
     * a demo row.
     */
    fun startDownload(url: String, demoSizeMb: Float = if (url == SAMPLE_URL) 842f else 100f) {
        val link = url.trim()
        if (!isWebLink(link)) {
            toast("Enter a valid link")
            return
        }
        // The v2 preview placeholder link must never reach the engine.
        if (hostOf(link)?.endsWith("example.com") == true) {
            toast("Enter a valid link")
            return
        }
        // Beta: storage permission first (Fulguris shape) — the start
        // is held and the host asks, then re-enters here on grant.
        if (needsStoragePermission()) {
            pendingStorageUrl = link
            storageLaunchRequest++
            return
        }
        // Beta: roaming — a new download must not start on roaming.
        if (shouldBlockRoamingStart(stopOnRoaming, isRoaming)) {
            toast("Roaming is on — downloads are paused until you are back on your home network")
            return
        }
        // Beta: daily mobile-data cap — refuse a new mobile start once reached.
        if (isDailyCapReached(dailyCapUsedBytes, dailyCapBytes)) {
            toast("Daily mobile data cap reached")
            return
        }
        // Beta: warn before using mobile data — ask on cellular, start on confirm.
        // A warn already pending keeps its URL as the head; further
        // links queue behind it (phone-failure UX audit, 2026-12-03
        // — bulk import used to overwrite the single slot, so only
        // the last link ever started).
        if (shouldWarnBeforeData(warnBeforeData, activeIsWifi)) {
            if (pendingWarnUrl == null) pendingWarnUrl = link
            else pendingWarnUrlQueue = pendingWarnUrlQueue + link
            return
        }
        startDownloadNow(link, demoSizeMb)
    }

    /** The real start (after the gates). Called directly only by [confirmWarnDownload]. */
    fun startDownloadNow(url: String, demoSizeMb: Float = if (url == SAMPLE_URL) 842f else 100f) {
        val link = url.trim()
        val current = engine
        if (current == null) {
            val name = fileNameOf(link)
            addDownload(name, extensionOf(name), demoSizeMb)
        } else {
            current.start(link)
            announceDownloadStarted()
        }
    }

    /** Feed the real list from the engine here. Call only from the main thread. */
    fun updateDownloads(list: List<Download>) {
        // Spec 022 (S-4 / A-02): incognito rows are visible only while
        // an incognito tab is open (Chrome: they download and recover,
        // they just never enter history). Once the last incognito tab
        // closes, the rows vanish from the list — the engine keeps
        // them running; nothing is deleted.
        val visible = if (tabs.any { it.isIncognito }) list else list.filter { !it.incognito }
        logDownloadTransitions(visible)
        downloads.clear()
        downloads.addAll(visible)
    }

    /**
     * Spec 017 (§2): download events into the debug log, so a
     * download failure shows up there. The list flow re-emits on
     * every change, so this diffs against the last seen statuses:
     * a new row is "Added", Waiting → Running is "Started", Running
     * → Done is "Completed", Running → Paused is a WARN "Stopped"
     * (a user pause and an engine error both land on Paused — the UI
     * model carries no error reason, so the line says exactly what
     * is known). Progress logs only at 25/50/75% milestones — the
     * full progress stream would flood the 500-line buffer. The
     * first emission seeds silently (the existing queue is not "new").
     */
    private var downloadLogSeeded = false
    private val lastDownloadStatus = mutableMapOf<Long, DlStatus>()
    private val lastDownloadMilestone = mutableMapOf<Long, Int>()

    private fun logDownloadTransitions(list: List<Download>) {
        if (!downloadLogSeeded) {
            downloadLogSeeded = true
            for (d in list) {
                lastDownloadStatus[d.id] = d.status
                lastDownloadMilestone[d.id] = 0
            }
            if (list.isNotEmpty()) {
                NeoLog.i(LogTags.DOWNLOAD, "Downloads loaded: ${list.size}")
            }
            return
        }
        val seen = list.map { it.id }.toSet()
        for (d in list) {
            val prev = lastDownloadStatus[d.id]
            if (prev == null) {
                NeoLog.i(LogTags.DOWNLOAD, "Added: ${d.name} (${d.ext})")
            } else if (prev != d.status) {
                when {
                    // E2E run 3 (DlLog): a failed row maps to DlStatus.Paused
                    // (the enum has no Failed variant), so without this
                    // branch a failure logged as "Waiting → Paused" — the
                    // exact line that misled run-2 analysis. Say FAILED.
                    d.isFailed ->
                        NeoLog.w(LogTags.DOWNLOAD, "Failed: ${d.name} (${d.errorReason ?: "unknown"})")
                    d.status == DlStatus.Done ->
                        NeoLog.i(LogTags.DOWNLOAD, "Completed: ${d.name}")
                    prev == DlStatus.Running && d.status == DlStatus.Paused ->
                        NeoLog.w(LogTags.DOWNLOAD, "Stopped: ${d.name} (was Running, now Paused)")
                    prev == DlStatus.Waiting && d.status == DlStatus.Running ->
                        NeoLog.i(LogTags.DOWNLOAD, "Started: ${d.name}")
                    else ->
                        NeoLog.i(LogTags.DOWNLOAD, "${d.name}: $prev → ${d.status}")
                }
            }
            if (d.status == DlStatus.Running) {
                val milestone = (d.progress / 25).toInt().coerceIn(0, 3) * 25
                val last = lastDownloadMilestone[d.id] ?: 0
                if (milestone > last) {
                    lastDownloadMilestone[d.id] = milestone
                    if (milestone > 0) NeoLog.d(LogTags.DOWNLOAD, "${d.name}: $milestone%")
                }
            }
            lastDownloadStatus[d.id] = d.status
        }
        // Prune removed rows so the maps never grow without bound.
        for (id in lastDownloadStatus.keys - seen) {
            lastDownloadStatus.remove(id)
            lastDownloadMilestone.remove(id)
        }
    }

    /**
     * A download started (phone-failure UX audit, 2026-12-03): the
     * user STAYS where they are — 1DM starts the download in the
     * browser and shows progress there (our DownloadProgressRow
     * under the toolbar; tapping it opens Downloads). The old
     * behaviour yanked the user to Downloads on every start AND
     * cleared the page URL (go()), so returning to the browser
     * showed the NTP and the search had to be redone. The list
     * filter still resets to All so the new row is visible when the
     * user does open Downloads.
     *
     * Phone-failure audit (2026-12-03, P1): this used to toast
     * "Download started" before the engine enqueue had even run —
     * the enqueue is async, so a probe failure left a Paused row
     * while the user had been told it started. 1DM claims nothing
     * here; the list row appearing is the feedback, and a real
     * failure toasts its own message.
     */
    private fun announceDownloadStarted() {
        filter = DlFilter.All
    }

    private fun addDownload(name: String, ext: String, sizeMb: Float) {
        downloads.add(0, Download(nextId++, name, ext, sizeMb, 1f, DlStatus.Running, 5.2f))
        announceDownloadStarted()
    }

    fun toggleDownload(id: Long) {
        val i = downloads.indexOfFirst { it.id == id }
        if (i < 0) return
        val d = downloads[i]
        // Sim run 3 (S01/S03): the row Pause tap never paused the
        // engine and no success-path log existed anywhere in the chain
        // — this line proves the tap reached the state (id + status)
        // in the next sim run; the engine call below is the next link.
        NeoLog.i(LogTags.DOWNLOAD, "Toggle download id=$id status=${d.status}")
        if (d.status == DlStatus.Done) return
        // B21 (build-16 phone verdict): a failed row's Play button
        // resumes the SAME row — engine.resume() prepares the FAILED
        // row and restarts it by kind, reusing its part file /
        // playlist segments. The old fresh-enqueue retry duplicated
        // the row and downloaded a playlist row's manifest URL as a
        // plain file. A failed row presents as Paused here, so it
        // takes the resume arm below like any held row.
        val running = d.status == DlStatus.Running
        val current = engine
        if (current != null) {
            if (running) current.pause(id) else current.resume(id)
            return
        }
        downloads[i] =
            if (running) d.copy(status = DlStatus.Paused, speed = 0f)
            else d.copy(status = DlStatus.Running, speed = 4f + Random.nextFloat() * 3f)
    }

    // ---- Spec 025 Batch G1 (UX-13/UX-14): the list bulk + row actions ----
    // All delegate to the engine (NeoEngine → DownloadCommands); in
    // demo mode (no engine) they are no-ops, like toggleDownload.

    /** The exported links text (the export dialog shows it) — null when nothing was exported. */
    var exportText by mutableStateOf<String?>(null)
    fun clearExportText() { exportText = null }

    /** The v2 list's sort (a PRESENTATION sort of the fetched rows — the canonical branch sort lives in the VM's SQL ORDER BY; MANUAL = the engine's own order). */
    var downloadSortOrder by mutableStateOf(DownloadListSort.DATE)
    /** The sort direction (NAME → Z–A, SIZE → smallest first, DATE → oldest first, STATUS → desc, MANUAL → lowest priority first). */
    var downloadSortReversed by mutableStateOf(false)

    /** The rows in display order (the sort + direction applied to the engine's list). */
    val sortedDownloads: List<Download>
        get() {
            val sorted = when (downloadSortOrder) {
                DownloadListSort.DATE -> downloads.sortedBy { it.id }
                DownloadListSort.NAME -> downloads.sortedBy { it.name.lowercase() }
                DownloadListSort.SIZE -> downloads.sortedBy { it.sizeMb }
                DownloadListSort.STATUS -> downloads.sortedBy { it.status.ordinal }
                DownloadListSort.MANUAL -> downloads
            }
            return if (downloadSortReversed) sorted.reversed() else sorted
        }

    fun removeFinished() { engine?.removeFinished() }

    /**
     * Round 1 slim Downloads (row menu "Remove"): removes one row,
     * files kept (FR-3.8-06). With an engine the row is removed
     * through the engine (the list re-emits the real state); in
     * demo mode (no engine) the row leaves the local list.
     */
    fun removeDownload(id: Long) {
        val current = engine
        if (current != null) {
            current.removeDownload(id)
            return
        }
        downloads.removeAll { it.id == id }
    }

    fun removeLeftoverParts() { engine?.removeLeftoverParts() }
    fun pauseAllDownloads() { engine?.pauseAll() }
    fun resumeAllDownloads() { engine?.resumeAll() }
    fun forceStartDownload(id: Long) { engine?.forceStart(id) }
    fun recheckDownload(id: Long) { engine?.recheck(id) }
    fun renameDownload(id: Long, newName: String) { engine?.renameFile(id, newName) }
    fun copyDownload(id: Long) { engine?.copyFile(id) }
    fun moveDownload(id: Long, destinationFolder: String) { engine?.moveFile(id, destinationFolder) }
    fun exportLinks(ids: List<Long>) { engine?.exportLinks(ids) }
    fun redownload(id: Long) { engine?.redownload(id) }
    /** The manual "Refresh link" (§10): opens the referer tab with the row's DownloadInfo attached. */
    fun refreshLinkManually(id: Long) { engine?.refreshLinkManually(id) }

    // ---- Spec 025 UX-15 (R-4, 2026-12-03): per-download scheduling ----
    // The v2 row menu's "Schedule" opens the existing ScheduleDialog
    // (feature-downloads) for the row; the engine loads the row's
    // current schedule, persists the save, re-arms the scheduler,
    // and closes the dialog — the same persist + re-arm the old
    // DownloadsListViewModel.saveSchedule performs, through this
    // screen's own engine seam instead of that unhosted ViewModel.

    /** The open schedule dialog's target + current row (null = closed). */
    var scheduleDialog: DownloadsListViewModel.ScheduleDialogState? by mutableStateOf(null)
        private set

    /** The engine sets the dialog state once it has loaded the row's current schedule. */
    fun showScheduleDialog(state: DownloadsListViewModel.ScheduleDialogState) {
        scheduleDialog = state
    }

    fun openScheduleDialog(d: Download) { engine?.openScheduleDialog(d.id, d.name) }
    fun saveSchedule(schedule: DownloadScheduleEntity) { engine?.saveSchedule(schedule) }
    fun removeSchedule(downloadId: Long) { engine?.removeSchedule(downloadId) }
    fun closeScheduleDialog() { scheduleDialog = null }

    /** Moves a row one step up in the manual order (swaps priorities with the row above it). */
    fun moveDownloadUp(id: Long) {
        val rows = downloads
        val i = rows.indexOfFirst { it.id == id }
        if (i <= 0) return
        engine?.swapPriority(rows[i].id, rows[i - 1].id)
    }

    /** Moves a row one step down in the manual order (swaps priorities with the row below it). */
    fun moveDownloadDown(id: Long) {
        val rows = downloads
        val i = rows.indexOfFirst { it.id == id }
        if (i < 0 || i >= rows.size - 1) return
        engine?.swapPriority(rows[i].id, rows[i + 1].id)
    }

    fun effectiveSpeed(d: Download) = d.speed

    /**
     * The engine's single live aggregate rate: the sum of every
     * RUNNING row's rate. The engine reports exactly one rate per
     * row and never splits Wi-Fi vs mobile bytes, so the panel
     * attributes this whole aggregate to the active transport (see
     * [wifiSpeed] / [mobileSpeed]) — it never invents a split.
     */
    val aggregateSpeed: Float
        get() = downloads.filter { it.status == DlStatus.Running }.map { it.speed }.sum()

    /**
     * Wi-Fi line speed (Bug 2 Phase A, spec 016 §7): the whole live
     * aggregate when Wi-Fi is the active transport, 0 otherwise. In
     * demo mode the preview keeps its own per-row speed (demo data
     * is the preview's own business, never production data).
     */
    val wifiSpeed: Float
        get() = if (isDemo) {
            downloads.filter { it.status == DlStatus.Running }.map { it.speed }.sum()
        } else {
            attributeTransportSpeed(aggregateSpeed, activeTransport).first
        }

    /**
     * Mobile line speed (Bug 2 Phase A, spec 016 §7): the whole live
     * aggregate when cellular is the active transport, 0 otherwise.
     * In demo mode the preview keeps its own per-row split
     * ([DEMO_MOBILE_SHARE] of each running row's rate).
     */
    val mobileSpeed: Float
        get() = if (isDemo) {
            downloads.filter { it.status == DlStatus.Running }.map { it.speed * DEMO_MOBILE_SHARE }.sum()
        } else {
            attributeTransportSpeed(aggregateSpeed, activeTransport).second
        }

    /** DEMO: fake progress. Remove after wiring the real engine. */
    fun demoTick() {
        if (!isDemo) return
        for (i in downloads.indices) {
            val d = downloads[i]
            if (d.status != DlStatus.Running) continue
            val speed = maxOf(1.5f, d.speed + (Random.nextFloat() - .5f) * 1.2f)
            val moved = d.copy(speed = speed)
            val p = minOf(100f, d.progress + effectiveSpeed(moved) * 100f / d.sizeMb)
            downloads[i] = moved.copy(progress = p, status = if (p >= 100f) DlStatus.Done else DlStatus.Running)
        }
    }
}

/** Host of an http(s) URL, lower-cased, or null for anything else. */
fun hostOf(url: String): String? {
    val lower = url.lowercase(Locale.US)
    if (!lower.startsWith("http://") && !lower.startsWith("https://")) return null
    val host = lower.substringAfter("://").substringBefore('/').substringBefore('?')
        .substringBefore('#').substringBefore(':')
    return host.ifEmpty { null }
}

/** Short label for a MIME type on the feed thumb ("MP4", "MP3", "M3U8"). */
fun mediaShortLabel(mimeType: String?, url: String): String =
    mimeType?.substringAfter('/', "")?.uppercase(Locale.US)?.takeIf { it.isNotBlank() }
        ?: extensionOf(fileNameOf(url)).ifBlank { "MEDIA" }

fun formatSize(mb: Float): String =
    if (mb >= 1000f) String.format(Locale.US, "%.1f GB", mb / 1000f) else "${Math.round(mb)} MB"

/**
 * B1 (P1-BRW-1): the download row's size text. An unknown total is
 * unknown, not zero — the row shows only the bytes that have actually
 * arrived ("12 MB"), never "0 MB / 12 MB". A known total keeps the
 * "downloaded / total" shape; a done row shows its final size; a
 * known total of 0 bytes stays "0 MB / —" (E2E run 3, UI-5), never
 * "0 MB / 0 MB". The monoBytes pattern from the v2 list
 * (`DownloadsListScreen.kt`), applied to this row.
 */
internal fun downloadSizeText(download: Download): String {
    if (download.status == DlStatus.Done) return formatSize(download.sizeMb)
    if (download.totalBytes == null) {
        return formatSize(download.downloadedBytes / 1_000_000f)
    }
    return if (download.sizeMb <= 0f) {
        formatSize(download.sizeMb * download.progress / 100f) + " / —"
    } else {
        formatSize(download.sizeMb * download.progress / 100f) + " / " + formatSize(download.sizeMb)
    }
}

/**
 * B1 (P1-BRW-1): the bottom aggregate bar's fill (0..1), averaged
 * over running downloads WITH a known total only. Unknown-total rows
 * contribute a permanent 0 to a plain average, dragging the bar down
 * for the whole life of an HLS download. Null when no running row has
 * a known total — the bar hides instead of showing a lie.
 */
internal fun aggregateProgress(downloads: List<Download>): Float? {
    val known = downloads.filter { it.totalBytes != null }
    if (known.isEmpty()) return null
    return known.map { it.progress }.average().toFloat() / 100f
}

fun formatSpeed(v: Float): String = String.format(Locale.US, "%.1f", v)

fun isWebLink(url: String): Boolean =
    (url.startsWith("https://", true) || url.startsWith("http://", true)) &&
        url.substringAfter("://").isNotBlank() && url.none { it.isWhitespace() }

fun fileNameOf(url: String): String =
    url.substringAfter("://").substringBefore('?').substringBefore('#')
        .substringAfter('/', "").trimEnd('/').substringAfterLast('/')
        .ifBlank { "download" }

fun extensionOf(name: String): String =
    name.substringAfterLast('.', "").take(4).uppercase(Locale.US).ifBlank { "FILE" }

/**
 * Beta settings rules (spec 014, Settings lane) — pure functions, so
 * they are unit-testable without Compose or DataStore. Every rule is
 * also enforced where it has an effect; these are the single source
 * of truth for the decision itself.
 */

/**
 * Resolve the active transport from the real network state (Bug 2
 * Phase A, spec 016 §7). The default network is the active one: if
 * it is Wi-Fi the traffic is on Wi-Fi; otherwise, if a cellular
 * network is up, the traffic is on cellular; if neither is up there
 * is no active transport.
 */
internal fun resolveActiveTransport(
    activeIsWifi: Boolean,
    cellularAvailable: Boolean,
): ActiveTransport = when {
    activeIsWifi -> ActiveTransport.WIFI
    cellularAvailable -> ActiveTransport.CELLULAR
    else -> ActiveTransport.NONE
}

/**
 * Attribute the engine's single live aggregate rate to the active
 * transport (Bug 2 Phase A, spec 016 §7). The engine never splits
 * Wi-Fi vs mobile bytes, so the whole aggregate goes on the ACTIVE
 * transport's line and the other line reads 0 ("off" in the panel).
 * Returns (wifi, mobile) in MB/s.
 */
internal fun attributeTransportSpeed(
    aggregateMbPerSec: Float,
    transport: ActiveTransport,
): Pair<Float, Float> = when (transport) {
    ActiveTransport.WIFI -> aggregateMbPerSec to 0f
    ActiveTransport.CELLULAR -> 0f to aggregateMbPerSec
    ActiveTransport.NONE -> 0f to 0f
}

/**
 * Which diagram lanes are active (Bug 2 Phase A): only the lane in
 * use. Returns (wifi, mobile).
 */
internal fun activeLanes(transport: ActiveTransport): Pair<Boolean, Boolean> = when (transport) {
    ActiveTransport.WIFI -> true to false
    ActiveTransport.CELLULAR -> false to true
    ActiveTransport.NONE -> false to false
}

/**
 * The panel animation runs only while a download is actually
 * transferring (and Lite mode is off). An idle panel never
 * animates — moving dots at 0.0 MB/s would be fake activity.
 */
internal fun panelAnimates(liteMode: Boolean, transferring: Boolean): Boolean =
    !liteMode && transferring

/** Warn before a mobile-data download starts: warn ON and the active transport is cellular. */
internal fun shouldWarnBeforeData(warnEnabled: Boolean, activeIsWifi: Boolean): Boolean =
    warnEnabled && !activeIsWifi

/** A new download must not start: stop-on-roaming ON and the active network is roaming. */
internal fun shouldBlockRoamingStart(stopOnRoaming: Boolean, isRoaming: Boolean): Boolean =
    stopOnRoaming && isRoaming

/** The daily mobile-data cap is reached: a cap is set and today's usage is at or over it. */
internal fun isDailyCapReached(usedBytes: Long, capBytes: Long?): Boolean =
    capBytes != null && capBytes > 0L && usedBytes >= capBytes

/**
 * Beta Bug 3: the row label for a WAITING download — the engine's
 * real wait reason, never the fixed "Waiting for Wi-Fi". The reason
 * is the row's `errorReason` verbatim (WIFI_ONLY, ROAMING, ...);
 * an unknown reason stays an honest generic wait.
 */
internal fun waitReasonText(reason: String?): String = when (reason) {
    "WIFI_ONLY" -> "Waiting for Wi-Fi"
    "ROAMING" -> "Waiting — roaming"
    "METERED_NOT_ALLOWED" -> "Waiting — mobile data off"
    "CAPTIVE_PORTAL" -> "Waiting — sign in to Wi-Fi"
    "CHARGING_REQUIRED" -> "Waiting — plug in to charge"
    "BATTERY_LOW" -> "Waiting — low battery"
    "THERMAL_LIMIT" -> "Waiting — phone is hot"
    "VPN_REQUIRED" -> "Waiting — VPN required"
    null -> "Waiting for network"
    else -> "Waiting"
}

/**
 * Beta Bug 3: the row label for a FAILED download — the engine's
 * real failure reason in plain words. An unknown reason is shown
 * verbatim (never a guessed cause); null means the engine gave no
 * reason.
 */
internal fun failureReasonText(reason: String?): String = when (reason) {
    "NETWORK_ERROR" -> "Network error"
    "NOT_FOUND" -> "File not found"
    "FORBIDDEN" -> "Access denied by the host"
    "LINK_EXPIRED" -> "Link expired"
    "OUT_OF_SPACE" -> "Not enough space"
    "DB_CORRUPT", "DB_OPEN_FAILED" -> "Storage error"
    null -> "Download failed"
    else -> reason
}

/**
 * Daily-cap usage sampling: how much of today's mobile usage is NEW
 * since the last sample. Only bytes that arrived while the active
 * transport was cellular count; the tracker calls this on every
 * downloads-list change with the current total of downloaded bytes.
 * Returns 0 when the transport was Wi-Fi, when nothing new arrived,
 * or when the total went backwards (e.g. a download was removed).
 */
internal fun newMobileBytes(
    previousTotalBytes: Long,
    currentTotalBytes: Long,
    activeIsWifi: Boolean,
): Long {
    if (activeIsWifi) return 0L
    val delta = currentTotalBytes - previousTotalBytes
    return if (delta > 0L) delta else 0L
}

/** Spec 025 H (§15): the source a file input is filled from. */
enum class FileChooserSource {
    FILES,
    CAMERA,
}

/** Spec 025 H (§15): the file-input source choice (null = no choice showing). */
data class FileChooserOptions(
    val multiple: Boolean,
    val acceptTypes: Array<String>,
    val offerCamera: Boolean,
)

/**
 * Spec 025 H (§15): whether a file input offers a camera capture —
 * the input accepts images (an image type, the generic wildcard,
 * or no restriction at all). A document-only input (`.pdf`,
 * `application/pdf`) never offers the camera. Pure, so the rule is
 * testable without a browser host fixture.
 */
fun shouldOfferCamera(acceptTypes: Array<String>): Boolean {
    if (acceptTypes.isEmpty()) return true
    return acceptTypes.any { type ->
        val clean = type.trim().lowercase()
        clean.isEmpty() || clean == "*/*" || clean.startsWith("image/")
    }
}
