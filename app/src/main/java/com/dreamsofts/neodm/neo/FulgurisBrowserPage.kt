package com.dreamsofts.neodm.neo

import android.view.View
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import com.dreamsofts.neodm.browser.BrowserPullToRefresh
import com.dreamsofts.neodm.browser.MediaKind
import com.dreamsofts.neodm.browser.MediaObservation
import com.dreamsofts.neodm.browser.MediaPanel
import com.dreamsofts.neodm.browser.MediaSource
import com.dreamsofts.neodm.fulguris.view.WebViewEx
import com.neodm.ui.model.NeoState

/**
 * The real WebView page for NeoDmApp.pageContent — Fulguris-core
 * edition (spec 019).
 *
 * Exact signature for the coordinator:
 * ```kotlin
 * val host = remember { FulgurisBrowserHost(context, state) }
 * state.browserBridge = host
 * NeoDmApp(
 *     state = state,
 *     pageContent = { url -> FulgurisBrowserPage(state = state, host = host, url = url) },
 * )
 * ```
 * `pageContent` itself is `@Composable (url: String) -> Unit`; this
 * function is the body the coordinator passes per URL. It renders a
 * real [WebViewEx] via AndroidView (never a bare host, never a fake
 * URL — [NeoState.openPage] only ever sets full https URLs), reports
 * real load progress into [NeoState.pageProgress] through the host,
 * keeps [NeoState.canGoBack]/[NeoState.canGoForward] live from the
 * WebView history, and feeds the sniffer so the media FAB and the
 * feed card show real detected media.
 *
 * Tab-switch fix (spec 013): the AndroidView is keyed by the tab id
 * AND the view generation, so switching tabs creates a fresh view
 * bound to the new tab — and a renderer crash (which makes the core
 * create a fresh WebView) recreates the AndroidView for it.
 *
 * Tab resolution (spec 016, §4): the page renders the HOST's current
 * tab — never a tab found by an exact URL string match (the recorded
 * URL lags during navigation / redirects). A tab without a WebView
 * loads its URL (frozen tabs restore first); a bare WebView is never
 * shown.
 *
 * Pull-to-refresh (spec 015, §4): pulling down at the top of a page
 * reloads it (Chrome's gesture), via the existing
 * [BrowserPullToRefresh]. Fullscreen video (spec 015, §4): a video's
 * fullscreen button shows the custom view fullscreen over the page.
 *
 * Before the core finishes restoring the session ([FulgurisBrowserHost.tabsReady])
 * there is no tab to show — the page shows a spinner, never a fake
 * page. The restore takes ~1ms after launch, so this is barely visible.
 */
@Composable
fun FulgurisBrowserPage(
    state: NeoState,
    host: FulgurisBrowserHost,
    url: String,
    modifier: Modifier = Modifier,
) {
    // The current tab's WebView (spec 016, §4): the host's current
    // tab first — it is snapshot state, so the page recomposes when
    // the new-tab handoff switches it. The URL match is only the
    // fallback for a fresh host with no current tab yet.
    val tabId = host.currentTabId
        ?: host.tabIdForUrl(url)
        ?: host.ensureCurrentTab(url)
    var lastDesktop by remember { mutableStateOf(state.desktopSite) }
    val generation = host.viewGeneration

    // The core has not finished restoring the session yet — no tab
    // to show. A spinner, never a fake page.
    if (tabId < 0) {
        Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator()
        }
        return
    }

    // Fullscreen video: the custom view fills the screen over the page.
    // Keyed on the view itself — a different video going fullscreen
    // re-creates the AndroidView for its view.
    if (state.fullscreenActive) {
        val fullscreenView = host.fullscreenView
        if (fullscreenView != null) {
            key(fullscreenView) {
                AndroidView(
                    factory = { fullscreenView },
                    modifier = Modifier.fillMaxSize(),
                )
            }
            return
        }
    }

    key(tabId, generation) {
        // E2E run 2 (F08): NO DisposableEffect unregister here. The
        // old effect unregistered `host.currentView` on dispose —
        // whatever view was current THEN, not the view this
        // composition owned. When a tab switch composed the new
        // tab's AndroidView first (registering the new live view as
        // current) and the old tab's effect disposed after, it
        // destroyed the NEW tab's live WebView. AndroidView's
        // onRelease below already unregisters exactly the view it
        // owned — that is the only disposal this page needs.
        BrowserPullToRefresh(
            isRefreshing = state.isPullRefreshing,
            onRefresh = {
                // Spec 021 C-02: the spinner is the pull's own flag,
                // never page progress (a plain navigation must not
                // show a refresh spinner). The host clears the flag
                // when the reload finishes or errors.
                state.isPullRefreshing = true
                host.reloadCurrent()
            },
            modifier = modifier.fillMaxSize(),
        ) {
            AndroidView(
                factory = { context ->
                    // A tab without a WebView loads its URL (frozen
                    // tabs restore first) — a bare WebView is never
                    // shown. The last resort (a tab that vanished
                    // between composition and the factory) opens the
                    // URL in a fresh tab; the empty View is
                    // unreachable in practice (openTab always creates
                    // the view) and only guards the factory contract.
                    val view = host.webViewOrRestore(tabId)
                        ?: host.engineWebView(host.ensureCurrentTab(url))
                    if (view == null) {
                        View(context)
                    } else {
                        host.registerView(view, tabId)
                        view
                    }
                },
                update = { view ->
                    if (lastDesktop != state.desktopSite) {
                        lastDesktop = state.desktopSite
                        host.setDesktopSite(state.desktopSite)
                    }
                },
                modifier = Modifier.fillMaxSize(),
                onRelease = { view ->
                    // The factory can return the empty fallback View
                    // (unreachable in practice); only a real WebView
                    // was ever registered.
                    if (view is WebViewEx) host.unregisterView(view, tabId)
                },
            )
        }
    }
}

/**
 * The real media sheet for the current page, wrapping the
 * feature-browser [MediaPanel]. Shown by the coordinator when
 * [NeoState.mediaPanelOpen] is true. Direct files open the download
 * editor (spec 016, §6 — name / folder / parts, then Start);
 * playlists open the real extractor route via
 * [NeoState.onOpenExtractor] (coordinator navigates to
 * `NeoDMDestination.Extractor.createRoute(url)`).
 *
 * Moved verbatim from NeoBrowser.kt (spec 019) — the sheet only uses
 * [NeoState.detectedMedia] + [MediaPanel], so it is host-independent.
 */
@Composable
fun NeoMediaSheet(state: NeoState, modifier: Modifier = Modifier) {
    if (!state.mediaPanelOpen) return
    val observations = state.detectedMedia.map { media ->
        MediaObservation(
            url = media.url,
            kind = when {
                media.isPlaylist -> MediaKind.PLAYLIST
                media.mimeType?.startsWith("audio/") == true -> MediaKind.AUDIO
                else -> MediaKind.VIDEO
            },
            source = if (media.isPlaylist) MediaSource.PLAYLIST else MediaSource.DIRECT,
            mimeType = media.mimeType,
            sizeBytes = media.sizeBytes,
        )
    }
    MediaPanel(
        observations = observations,
        // The sniffer cannot observe blob/MSE players; the panel states that limit itself.
        pageHasOnlyBlobOrMse = false,
        onPlaylistSelected = { playlistUrl ->
            state.mediaPanelOpen = false
            val open = state.onOpenExtractor
            if (open != null) open(playlistUrl)
            else state.toast("Extractor is not available")
        },
        onDownload = { mediaUrl ->
            state.mediaPanelOpen = false
            // The editor (spec 016, §6) — the download starts from
            // its Start button, never straight from the panel.
            val media = state.detectedMedia.firstOrNull { it.url == mediaUrl }
            if (media != null) state.openDownloadEditor(media)
            else state.openDownloadEditorForLink(mediaUrl)
        },
        onOpenExtractor = {
            state.mediaPanelOpen = false
            val page = state.pageUrl
            val open = state.onOpenExtractor
            if (page != null && open != null) open(page)
            else state.toast("Extractor is not available")
        },
        onDismiss = { state.mediaPanelOpen = false },
        // Spec 025 Batch F (§5): the Grabber (the full list with
        // multi-select / sort / search / filters / export).
        onOpenGrabber = {
            state.mediaPanelOpen = false
            state.openGrabber()
        },
        modifier = modifier,
    )
}
