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
 * WebView history.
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
