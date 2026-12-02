package com.neodm.ui.model

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import com.dreamsofts.neodm.data.SourceType
import com.dreamsofts.neodm.engine.EnqueueRequest
import com.dreamsofts.neodm.fulguris.AppLaunchOption
import com.dreamsofts.neodm.fulguris.download.BrowserDownloadRequest
import com.dreamsofts.neodm.logging.LogTags
import com.dreamsofts.neodm.logging.NeoLog
import com.dreamsofts.neodm.neo.StoragePermissionGate
import com.neodm.ui.theme.ThemeMode
import java.net.URLEncoder
import java.util.Locale
import kotlin.random.Random

enum class DlStatus { Running, Paused, Waiting, Done }
enum class DlFilter { All, Active, Done }
enum class NavTab { Browser, Downloads, Settings }
enum class SubPage { Dual, Ai, About, DebugLogs }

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
    val speed: Float = 0f,        // MB/s, Wi-Fi
    val byAi: Boolean = false,
    val mobileSpeed: Float = 0f,  // MB/s, mobile data (real engine only)
    /** Bytes downloaded so far (engine-reported; 0 when unknown). */
    val downloadedBytes: Long = 0L,
    /** The engine's failure / wait reason (ROAMING, WIFI_ONLY, ...); null when none. */
    val errorReason: String? = null,
    /** True when the engine failed this row (ERROR / FAILED) — shown as a failure, never as a plain pause. */
    val isFailed: Boolean = false,
    /**
     * Spec 022 (S-4 / A-02): started from an incognito tab. The list
     * hides such rows once no incognito tab is open (see
     * [NeoState.updateDownloads]); the download itself is unaffected.
     */
    val incognito: Boolean = false,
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

/** One media resource the sniffer observed on the current page. */
data class DetectedMedia(
    val url: String,
    val mimeType: String?,
    /** Bytes where known; null at intercept time (the sniffer never sees a response length). */
    val sizeBytes: Long?,
    val isPlaylist: Boolean,
) {
    val fileName: String get() = fileNameOf(url)
    val extension: String get() = extensionOf(fileName)
}

/** The feed card's content: real media from the last page that had any. Null = card hidden. */
data class FeedMedia(
    val url: String,
    val host: String,
    val fileName: String,
    /** Human size ("24 MB") or "Size unknown" — never invented. */
    val sizeLabel: String,
    val mimeType: String?,
    val isVideo: Boolean,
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
 * a media link (or any link) the user is about to download, with the
 * name / size / type the sniffer already knows. The folder and parts
 * are picked in the dialog itself.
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
)

/** One real AI action, from the audit log. */
data class AiActivity(
    val tool: String,
    val callerId: String,
    /** "OK", "REFUSED:..." or "ERROR:..." — stored verbatim from the audit row. */
    val outcome: String,
    val atMs: Long,
)

/** One paired AI client, from PairingManager. */
data class PairedDeviceInfo(
    val id: String,
    val displayName: String,
    val transport: String,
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

/** AI-access permission categories (EngineSettings aiPerm*). */
enum class AiPermCategory { Downloads, Queue, Browser }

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

    /** Closes the engine tab; returns false when unknown. */
    fun closeEngineTab(engineTabId: String): Boolean

    /** Switches to the engine tab; returns false when unknown. */
    fun switchEngineTab(engineTabId: String): Boolean

    /** Loads [url] in the current tab, opening one when there is none. */
    fun openOrLoadUrl(url: String)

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
    /** The recently closed tabs (most recent first) — the tab drawer's Recently closed section. */
    fun recentlyClosedTabs(): List<BrowserTab>

    /** Restores a closed tab (null = the most recent); returns the restored tab, or null when none. */
    fun restoreClosedTab(engineTabId: String?): BrowserTab?

    /** Opens the held blocked pop-up once (spec 021 B-09); false when none is held. */
    fun showBlockedPopup(): Boolean

    /** Persists a per-site pop-up exception for the held pop-up's site and opens it (spec 021 B-09). */
    fun allowPopupsForSite(): Boolean

    /** Drops the held blocked pop-up (the snackbar's auto-dismiss). */
    fun dismissBlockedPopup()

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
}

const val SAMPLE_URL = "https://files.example.com/Hunza_Trip_4K.mp4"

/** DEMO: mobile data ki speed, Wi-Fi speed ka itna hissa. */
private const val DEMO_MOBILE_SHARE = .38f

/** Spec 013 (omnibox): session-history cap — newest 100 pages only. */
const val MAX_VISITED_PAGES: Int = 100

/**
 * The persisted history cap (spec 021 B-01): the History screen is an
 * archive, not the omnibox's working set — it keeps up to 1000 entries
 * / 90 days. The session list ([MAX_VISITED_PAGES], the omnibox's
 * source) stays at 100 so the omnibox never scans a huge list.
 */
const val MAX_HISTORY_ENTRIES: Int = 1000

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
 * Browser/AI wiring: [browserBridge] is the real browser host (set by
 * the coordinator); the `on*` callbacks are the real MCP/pairing hooks
 * (set by the coordinator from AiSync). When a bridge/callback is null
 * the UI degrades to an honest message instead of a fake value.
 */
@Stable
class NeoState(private val engine: NeoEngine? = null) {
    private var nextId = 100L

    val isDemo: Boolean get() = engine == null

    val downloads = mutableStateListOf<Download>().apply { if (engine == null) addAll(sampleDownloads()) }

    private fun sampleDownloads() = listOf(
        Download(1, "Hunza_Trip_4K.mp4", "MP4", 842f, 62f, DlStatus.Running, 5.6f),
        Download(2, "ubuntu-24.04-desktop.iso", "ISO", 5800f, 31f, DlStatus.Running, 6.8f),
        Download(3, "Dataset_Part1.zip", "ZIP", 320f, 18f, DlStatus.Running, 3.1f, byAi = true),
        Download(4, "Lecture_Notes_Week5.pdf", "PDF", 14f, 45f, DlStatus.Paused),
        Download(5, "Podcast_Episode_42.mp3", "MP3", 68f, 12f, DlStatus.Waiting),
        Download(6, "Project_Assets.zip", "ZIP", 210f, 100f, DlStatus.Done),
    )

    /** Real browser host; null in the engine-less preview. Set by the coordinator. */
    var browserBridge: BrowserHostBridge? = null

    val tabs = mutableStateListOf(
        BrowserTab(1, "New tab"), BrowserTab(2, "Wikipedia", url = ShortcutUrls.getValue("Wikipedia")),
        BrowserTab(3, "Ubuntu downloads", url = ShortcutUrls.getValue("Ubuntu")),
    )

    var navTab by mutableStateOf(NavTab.Downloads)
        private set
    var filter by mutableStateOf(DlFilter.All)
    /**
     * Dual-connection EFFECTIVE state (Beta, Bug 2 Phase A). Read by
     * the Dual panel and the Dual toggle. True only when the user's
     * preference ([dualPreference]) is ON AND Wi-Fi AND cellular are
     * both available — the owner's rule, exact. Never set this
     * directly; use [applyDualPreference] and let the network update
     * it via [updateDualEffective]. Persisted preference lives in
     * EngineSettings.dualEnabled.
     */
    var dualEnabled by mutableStateOf(true)
        private set
    /** The user's Dual choice (persisted in EngineSettings.dualEnabled). */
    var dualPreference by mutableStateOf(true)
        private set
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
    var aiEnabled by mutableStateOf(false)
    var themeMode by mutableStateOf(ThemeMode.Auto)
    var liteMode by mutableStateOf(false)
    /** NIA (Neo Intelligence Algorithm) — persisted in EngineSettings.niaEnabled. */
    var niaEnabled by mutableStateOf(false)

    // Settings (persisted in EngineSettings via NeoSettingsSync).
    var pauseOnMobile by mutableStateOf(true)
    var adBlock by mutableStateOf(true)
    var httpsOnly by mutableStateOf(true)
    /** Data saver (spec 021 B-06) — persisted in EngineSettings.dataSaverEnabled. */
    var dataSaver by mutableStateOf(false)
    /** Do-Not-Track header (spec 021 B-06) — persisted in EngineSettings.dntEnabled. */
    var dntEnabled by mutableStateOf(false)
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
    var aiAutoOff by mutableStateOf("30 min")
    /** Auto-off minutes behind [aiAutoOff] ("30 min" -> 30, "Never" -> 480, the setting's max). */
    var aiAutoOffMinutes by mutableStateOf(30)
    /** "Screen off" choice: the server stops on screen-off (AiSync screen-off receiver). */
    var aiAutoOffScreenOff by mutableStateOf(false)
    /** Ask before removing a download (Beta, real). */
    var askBeforeRemove by mutableStateOf(true)
    /** Daily mobile-data cap, bytes. Null = no cap (Beta, real). */
    var dailyCapBytes by mutableStateOf<Long?>(null)
    /** Mobile-data bytes used today (Beta, real; sampled while the UI is alive). */
    var dailyCapUsedBytes by mutableStateOf(0L)
    /** Today's mobile usage has reached the cap (Beta, real). */
    var dailyCapReached by mutableStateOf(false)
    /** A download is waiting for the "use mobile data?" confirmation. Null = none. */
    var pendingWarnUrl by mutableStateOf<String?>(null)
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
     * User flips the Dual switch: stores the preference, then
     * re-derives the effective state. Dual and "pause on mobile
     * data" are two views of one rule (dual ON = mobile data
     * allowed), so the pause toggle follows immediately; the sync
     * persists both (dualEnabled + wifiOnlyGlobal).
     */
    fun applyDualPreference(enabled: Boolean) {
        dualPreference = enabled
        pauseOnMobile = !enabled
        updateDualEffective()
    }

    /**
     * User flips "Pause on mobile data": the Wi-Fi-only rule. The
     * Dual preference is the inverse of the same rule, so it follows
     * immediately; the sync persists both.
     */
    fun applyPauseOnMobile(enabled: Boolean) {
        pauseOnMobile = enabled
        dualPreference = !enabled
        updateDualEffective()
    }

    /**
     * Recompute [dualEnabled] from [dualPreference] + the real
     * network (Bug 2 Phase A). Called after every preference or
     * network change; never sets dual ON unless both transports are
     * available.
     */
    fun updateDualEffective() {
        dualEnabled = dualEnabledEffective(dualPreference, wifiAvailable, cellularAvailable)
        noteNetworkChange()
    }

    /**
     * Spec 017 (§2): one debug-log line per real network change.
     * [updateDualEffective] runs after every preference or network
     * change, so the last-logged tuple deduplicates it — a
     * preference flip with no network change logs nothing.
     */
    private var lastLoggedNetwork: String? = null

    private fun noteNetworkChange() {
        val summary = "wifi=$wifiAvailable cellular=$cellularAvailable " +
            "active=$activeTransport roaming=$isRoaming"
        if (summary == lastLoggedNetwork) return
        lastLoggedNetwork = summary
        NeoLog.i(LogTags.NETWORK, "Network: $summary")
    }

    /** Start the remove flow for [id] (asks first when askBeforeRemove is ON, else removes now). */
    fun requestRemove(id: Long) {
        if (!askBeforeRemove) {
            onRemoveConfirmed?.invoke(id)
            return
        }
        pendingRemoveId = id
    }

    /** The user confirmed the pending removal: run the hook, clear the dialog. */
    fun confirmRemove() {
        pendingRemoveId?.let { onRemoveConfirmed?.invoke(it) }
        pendingRemoveId = null
    }

    /** The user cancelled the pending removal. */
    fun cancelRemove() {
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
    /** Media the sniffer observed on the current page; empty = none detected. */
    val detectedMedia = mutableStateListOf<DetectedMedia>()
    /** Feed card content: real media from the last page that had any; null = card hidden. */
    var feedMedia by mutableStateOf<FeedMedia?>(null)
    var mediaPanelOpen by mutableStateOf(false)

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

    /** The capture notification was dismissed (reset when new media is observed). */
    var captureDismissed by mutableStateOf(false)
        private set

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
     * Favicons by page URL (spec 019 §4 — the NTP shortcuts and the
     * Discover feed resolve a page's favicon through the host's
     * [FaviconModel]; a missing entry means "not resolved yet" and
     * the tile shows its first-letter fallback meanwhile). Filled by
     * the coordinator's [onRequestUrlFavicon] hook.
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

    // ---- AI / pairing state (written by AiSync.collectAiState, read by AiScreen) ----
    /** Pending pairing offer (link + key + expiry), from PairingManager.pendingOffer. Null = none. */
    var pairingOffer by mutableStateOf<PairingOfferInfo?>(null)
    /** MCP server URL (McpServer.status.url). Null while the server is down. */
    var pairingEndpoint by mutableStateOf<String?>(null)
    var pairingServerRunning by mutableStateOf(false)
    /** Server status reason (e.g. "No trusted network…") when not running; null otherwise. */
    var pairingStatusNote by mutableStateOf<String?>(null)
    val pairedDevices = mutableStateListOf<PairedDeviceInfo>()
    /** Newest-first AI actions from AuditLogDao.observeRecent. Empty = "No AI activity yet". */
    val recentActivity = mutableStateListOf<AiActivity>()
    var aiPermDownloads by mutableStateOf(false)
    var aiPermQueue by mutableStateOf(false)
    var aiPermBrowser by mutableStateOf(false)

    // ---- Coordinator hooks (real backends; null = honest fallback, never a fake value) ----
    /** AI toggle: writes EngineSettings.mcpEnabled and starts/stops McpServer (AiSync.setAiEnabled). */
    var onAiToggle: ((Boolean) -> Unit)? = null
    /** Auto-off choice: persists mcpAutoOffMinutes / screen-off (AiSync.setAutoOff). */
    var onAiAutoOffChange: ((String) -> Unit)? = null
    /** AI permission category toggle: writes the matching EngineSettings aiPerm* key. */
    var onAiPermChange: ((AiPermCategory, Boolean) -> Unit)? = null
    /** Generate a pairing offer: PairingManager.startPairing(server URL) (AiSync.generatePairing). */
    var onGeneratePairing: (() -> Unit)? = null
    /** Disconnect one paired device: PairingManager.disconnect(id). */
    var onDisconnectDevice: ((String) -> Unit)? = null
    /** Open the full pairing screen (MuseConnectScreen route). */
    var onOpenMuseConnect: (() -> Unit)? = null
    /** Open the extractor quality picker for a playlist/page URL (Extractor route). */
    var onOpenExtractor: ((String) -> Unit)? = null
    /** Share the feed media (ACTION_SEND); null = sharing unavailable. */
    var onShareFeedMedia: ((FeedMedia) -> Unit)? = null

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
     * surface in History, Discover, or omnibox suggestions.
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
        while (history.size > MAX_HISTORY_ENTRIES) history.removeAt(history.lastIndex)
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

    /** The persisted history has finished its first load (spec 019 §4 — the NTP Discover feed shows Chrome's spinner card until this is true, then the feed or the honest empty state). */
    var historyLoaded by mutableStateOf(false)
        private set

    /** Loads the persisted history (called once by the coordinator at startup). */
    fun setHistory(list: List<com.dreamsofts.neodm.neo.HistoryEntry>) {
        val now = System.currentTimeMillis()
        val pruned = list.filter { now - it.visitedAt <= HISTORY_RETENTION_MS }
            .take(MAX_HISTORY_ENTRIES)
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
    /** The recently closed tabs (most recent first) — the tab drawer's Recently closed section. */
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
        siteInfoIsSecure = url.startsWith("https://", ignoreCase = true)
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

    // ---- QR scanner + shortcut editor overlays (spec 013, A2) ----
    /** True while the in-app QR scanner overlay is open. */
    var qrScannerOpen by mutableStateOf(false)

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

    /** Global Privacy Control on/off (spec 021 B-06) — persists + re-applies the Sec-GPC header (reload). */
    fun applyGpc(enabled: Boolean) {
        if (gpcEnabled == enabled) return
        gpcEnabled = enabled
        onBrowserSettingsChanged?.invoke(true)
    }

    /** Ad & tracker blocker on/off (spec 021 B-13) — persists + reloads the current tab: the blocker reads the flag per request (ListAdBlocker.enabled), so already-loaded ads only leave — and blocked resources only come back — on a reload. */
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

    // ---- Blocked pop-up (spec 021 B-09) ----
    /** The site whose pop-up was blocked (null = no snackbar). */
    var blockedPopupDomain by mutableStateOf<String?>(null)
        private set
    var blockedPopupKey by mutableStateOf(0)
        private set

    /** The host blocked a pop-up — offers it back in the snackbar. */
    fun showBlockedPopup(domain: String) {
        blockedPopupDomain = domain
        blockedPopupKey++
    }

    /** The snackbar's "Show" — opens the held pop-up once. */
    fun showBlockedPopupOnce() {
        blockedPopupDomain = null
        browserBridge?.showBlockedPopup()
    }

    /** The snackbar's "Always allow" — a per-site exception, then the pop-up opens. */
    fun allowBlockedPopupForSite() {
        blockedPopupDomain = null
        browserBridge?.allowPopupsForSite()
    }

    /** Clears the snackbar (its auto-dismiss) and drops the held pop-up. */
    fun dismissBlockedPopup() {
        blockedPopupDomain = null
        browserBridge?.dismissBlockedPopup()
    }

    fun go(tab: NavTab) {
        subPage = null
        pageUrl = null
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

    fun goBack() {
        browserBridge?.goBackCurrent()
    }

    /**
     * System-Back decision (spec 021 A-01), extracted from the
     * composable BackHandler so it is unit-testable. Back navigates
     * the tab's WebView history first (Chrome) — only at the tab's
     * first entry does Back drop to the NTP, and only from the NTP
     * does it return to the Downloads tab (NeoDM is a download
     * manager; Downloads is the app's home, not the browser).
     * Fullscreen, sheets, menus, the tab switcher and sub-pages
     * are dismissed before any navigation.
     */
    fun handleBack() {
        when {
            fullscreenActive -> hideFullscreen()
            sheetOpen -> sheetOpen = false
            menuOpen -> menuOpen = false
            tabsOpen -> tabsOpen = false
            subPage != null -> subPage = null
            pageUrl != null && canGoBack -> goBack()
            pageUrl != null -> pageUrl = null
            else -> go(NavTab.Downloads)
        }
    }

    fun goForward() {
        browserBridge?.goForwardCurrent()
    }

    fun reloadPage() {
        browserBridge?.reloadCurrent()
    }

    /** Toggles the real desktop-site flag; the WebView engine applies the desktop UA mode. */
    fun toggleDesktopSite() {
        desktopSite = !desktopSite
        browserBridge?.setDesktopSite(desktopSite)
    }

    /** Opens the real media panel for the current page (sniffer observations). */
    fun openMediaPanel() {
        if (pageUrl == null) {
            toast("Open a page first to grab media")
            return
        }
        mediaPanelOpen = true
    }

    fun shareFeedMedia() {
        val media = feedMedia ?: return
        val share = onShareFeedMedia
        if (share != null) share(media) else toast("Sharing is not available")
    }

    /** AI toggle: real MCP start/stop through the coordinator hook; local flip only as preview fallback. */
    fun applyAiEnabled(enabled: Boolean) {
        val handler = onAiToggle
        if (handler != null) handler(enabled) else aiEnabled = enabled
    }

    /** Auto-off choice: persists through the coordinator hook; local mapping always applies. */
    fun applyAiAutoOff(label: String) {
        aiAutoOff = label
        aiAutoOffMinutes = autoOffMinutesFor(label)
        aiAutoOffScreenOff = label == "Screen off"
        onAiAutoOffChange?.invoke(label)
    }

    fun setAiPerm(category: AiPermCategory, enabled: Boolean) {
        when (category) {
            AiPermCategory.Downloads -> aiPermDownloads = enabled
            AiPermCategory.Queue -> aiPermQueue = enabled
            AiPermCategory.Browser -> aiPermBrowser = enabled
        }
        onAiPermChange?.invoke(category, enabled)
    }

    fun generatePairing() {
        val handler = onGeneratePairing
        if (handler != null) handler() else toast("Pairing needs the MCP server")
    }

    fun disconnectDevice(id: String) {
        onDisconnectDevice?.invoke(id)
    }

    /** Refreshes the current page's detected media (from the host sniffer) and the feed card. */
    fun updateDetectedMedia(media: List<DetectedMedia>, feedCandidate: FeedMedia?) {
        // New media re-shows the capture notification (spec 016, §6)
        // even after the user dismissed the previous one.
        if (media.isNotEmpty() && media != detectedMedia.toList()) captureDismissed = false
        detectedMedia.clear()
        detectedMedia.addAll(media)
        if (feedCandidate != null) feedMedia = feedCandidate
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
        get() = pendingWarnUrl != null || pendingWarnCapture != null

    /** The user confirmed the pending mobile-data download: start it now. */
    fun confirmWarnDownload() {
        pendingWarnCapture?.let { startCaptureNow(it) }
        pendingWarnCapture = null
        pendingWarnUrl?.let { startDownloadNow(it) }
        pendingWarnUrl = null
    }

    /** The user cancelled the pending mobile-data download. */
    fun cancelWarnDownload() {
        pendingWarnCapture = null
        pendingWarnUrl = null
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
     * dropped — the user taps Start again — and the denial drives
     * the rationale dialog (first denial) or the Settings dialog
     * (permanent denial, or denied twice).
     */
    fun onStoragePermissionResult(granted: Boolean, permanentlyDenied: Boolean) {
        storageGranted = granted
        if (granted) {
            pendingStorageUrl?.let { startDownload(it) }
            pendingStorageCapture?.let { startCapture(it) }
            pendingStorageUrl = null
            pendingStorageCapture = null
            return
        }
        storageDenials++
        pendingStorageUrl = null
        pendingStorageCapture = null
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

    /** The user dismissed a storage dialog — the held start stays dropped. */
    fun cancelStoragePermission() {
        storageRationaleVisible = false
        storageSettingsVisible = false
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
    /** Opens the editor for a detected media item (the capture flow's pick step). */
    fun openDownloadEditor(media: DetectedMedia) {
        downloadEditorTarget = DownloadEditorTarget(
            url = media.url,
            fileName = fileNameOf(media.url),
            mimeType = media.mimeType,
            sizeBytes = media.sizeBytes,
        )
        mediaPanelOpen = false
    }

    /** Opens the editor for an arbitrary link (the long-press menu's Download). */
    fun openDownloadEditorForLink(url: String) {
        downloadEditorTarget = DownloadEditorTarget(
            url = url.trim(),
            fileName = fileNameOf(url.trim()),
            mimeType = null,
            sizeBytes = null,
        )
    }

    /** Closes the editor without starting anything. */
    fun closeDownloadEditor() {
        downloadEditorTarget = null
        downloadEditorBlobRequest = null
    }

    /** The blob request behind a blob editor target (null = a normal download). */
    var downloadEditorBlobRequest by mutableStateOf<BrowserDownloadRequest?>(null)
        private set

    /** The host confirms a blob download: the core reads the bytes out of the page. */
    var onConfirmBlobDownload: ((BrowserDownloadRequest, String) -> Unit)? = null

    /** Opens the editor for a browser download request (the core's hand-off — spec 019). */
    fun openDownloadEditorForRequest(request: BrowserDownloadRequest) {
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
     * user-agent = the tab's UA, source = BROWSER). The cookie
     * reference stays null until the Phase 3.6 credential store
     * exists (the same honest gap as `DownloadCapture` — a
     * login-protected capture enqueues without a session and the
     * engine 403s, rather than a cookie value leaking into the row).
     * The same start gates as [startDownload] apply (roaming / cap /
     * warn). A blob target does NOT enqueue — the host hands it to the
     * core, which reads the bytes out of the page.
     */
    fun confirmDownloadEditor(name: String, parts: Int?, folder: String?) {
        val target = downloadEditorTarget ?: return
        downloadEditorTarget = null
        val cleanName = name.trim().ifBlank { fileNameOf(target.url) }
        if (target.isBlob) {
            val blobRequest = downloadEditorBlobRequest
            downloadEditorBlobRequest = null
            if (blobRequest != null) onConfirmBlobDownload?.invoke(blobRequest, cleanName)
            return
        }
        val request = EnqueueRequest(
            url = target.url,
            fileNameOverride = cleanName,
            requestedConnections = parts,
            destination = folder,
            referrer = pageUrl?.takeIf { it.isNotBlank() && it != "about:blank" },
            userAgent = browserUserAgent,
            sourceType = SourceType.BROWSER,
            // Spec 022 (S-4 / A-02): a download started from an
            // incognito tab is tagged so it never enters history.
            incognito = currentBrowserTab?.isIncognito == true,
        )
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
            pendingStorageCapture = request
            storageLaunchRequest++
            return
        }
        if (shouldBlockRoamingStart(stopOnRoaming, isRoaming)) {
            toast("Roaming is on — downloads are paused until you are back on your home network")
            return
        }
        if (isDailyCapReached(dailyCapUsedBytes, dailyCapBytes)) {
            toast("Daily mobile data cap reached")
            return
        }
        if (shouldWarnBeforeData(warnBeforeData, activeIsWifi)) {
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
            showDownloads()
        }
    }

    // ---- Capture notification (spec 016, §6 — the 1DM journey) ----
    /**
     * The capture notification is visible: media was caught on the
     * current page and the user has not dismissed it. One flow, not
     * two — the home feed card is gone; this is the entry.
     */
    val captureNotificationVisible: Boolean
        get() = pageUrl != null && detectedMedia.isNotEmpty() && !captureDismissed

    /** Dismisses the notification until new media is observed. */
    fun dismissCaptureNotification() {
        captureDismissed = true
    }

    /** Taps the notification — picks the file (the media panel); the panel's Download opens the editor. */
    fun openCaptureNotification() {
        mediaPanelOpen = true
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
    fun showTabCrashed(url: String?) {
        tabCrashed = TabCrashedInfo(url?.takeIf { it.isNotBlank() })
    }

    /** Clears the crash card (a later navigation committed, or the tab changed). */
    fun clearTabCrashed() {
        tabCrashed = null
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
        if (shouldWarnBeforeData(warnBeforeData, activeIsWifi)) {
            pendingWarnUrl = link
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
            showDownloads()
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

    private fun showDownloads() {
        filter = DlFilter.All
        go(NavTab.Downloads)
        toast("Download started")
    }

    private fun addDownload(name: String, ext: String, sizeMb: Float) {
        downloads.add(0, Download(nextId++, name, ext, sizeMb, 1f, DlStatus.Running, 5.2f))
        showDownloads()
    }

    fun toggleDownload(id: Long) {
        val i = downloads.indexOfFirst { it.id == id }
        if (i < 0) return
        val d = downloads[i]
        if (d.status == DlStatus.Done) return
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

    fun mobileSpeedOf(d: Download): Float = when {
        !dualEnabled || d.status != DlStatus.Running -> 0f
        !isDemo -> d.mobileSpeed
        d.sizeMb > 100f -> d.speed * DEMO_MOBILE_SHARE
        else -> 0f
    }

    fun usesDual(d: Download) = mobileSpeedOf(d) > 0f

    fun effectiveSpeed(d: Download) = d.speed + mobileSpeedOf(d)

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
     * Demo mode keeps the preview's own per-row split, as before.
     */
    val mobileSpeed: Float
        get() = if (isDemo) {
            downloads.map { mobileSpeedOf(it) }.sum()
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

/** Pending pairing offer, mapped from PairingManager.PairingOffer (key/link never logged). */
data class PairingOfferInfo(
    val link: String,
    val key: String,
    val expiresAtMs: Long,
)

/**
 * Auto-off mapping. The real setting (EngineSettings.mcpAutoOffMinutes)
 * is an Int clamped to 5–480 with no "never" value, so "Never" maps to
 * the 480-minute maximum and the UI says so; "Screen off" keeps the
 * minutes and stops the server on screen-off instead.
 */
fun autoOffMinutesFor(label: String): Int = when (label) {
    "Never" -> 480
    else -> 30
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
 * Dual effective state (Bug 2 Phase A, owner's rule exact): ON only
 * when the user's preference is ON AND Wi-Fi AND cellular are both
 * available. A single transport — or the preference off — means OFF.
 */
internal fun dualEnabledEffective(
    preference: Boolean,
    wifiAvailable: Boolean,
    cellularAvailable: Boolean,
): Boolean = preference && wifiAvailable && cellularAvailable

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
    "FORBIDDEN", "LINK_EXPIRED" -> "Link expired"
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
