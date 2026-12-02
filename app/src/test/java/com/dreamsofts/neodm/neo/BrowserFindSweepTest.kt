package com.dreamsofts.neodm.neo

import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.neodm.ui.model.NeoState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.util.concurrent.TimeUnit

/**
 * Round 2 behavioral sweep (spec 022, R2-2) — find-in-page across
 * navigations, driven through the REAL core path under Robolectric
 * (a real [FulgurisBrowserHost] + its real [TabsManager]; the
 * WebView is Robolectric's shadow — no device, no network).
 *
 * Chrome keeps the find bar per tab and re-applies the query when
 * the page commits. NeoDM's find state went stale: the counts from
 * the old page (e.g. "3 of 12") stayed on screen after navigating
 * to a page that does not contain the query at all — the "3 of 12"
 * was a lie about the new page. The commit/switch legs FAIL until
 * the fix lands (the host re-runs the open find on page commit and
 * on tab switch); the closed-bar leg is the control.
 *
 * The host restores the core's session asynchronously (`setupTabs`
 * runs on the Main scope with a 1 ms delay, after a DataStore read),
 * so every test idles the main looper first — opening a tab before
 * the restore completes would see it destroyed by the restore's
 * `shutdown()`.
 */
@RunWith(RobolectricTestRunner::class)
class BrowserFindSweepTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private fun awaitReady(host: FulgurisBrowserHost, timeoutMs: Long = 10_000) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!host.tabsReady && System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idleFor(100, TimeUnit.MILLISECONDS)
            Thread.sleep(50)
        }
    }

    private fun hostWithParentTab(parentUrl: String = "https://example.com"): Pair<NeoState, FulgurisBrowserHost> {
        val state = NeoState()
        val host = FulgurisBrowserHost(context, state)
        state.browserBridge = host
        awaitReady(host)
        assertTrue("the core must finish restoring before tabs open", host.tabsReady)
        host.openTab(parentUrl, incognito = false)
        return state to host
    }

    /** A find in progress: bar open, query set, engine reported "3 of 12". */
    private fun findInProgress(state: NeoState) {
        state.openFindBar()
        state.findQuery = "example"
        state.onFindResult(3, 12, true)
        assertEquals(3, state.findCurrent)
        assertEquals(12, state.findTotal)
    }

    @Test
    fun `find counts reset when the loaded page commits`() {
        val (state, host) = hostWithParentTab()
        findInProgress(state)
        // The page commits (a navigation lands) — the old counts are
        // about the old page and must go; the query re-runs on the
        // new page (the bridge call is pinned at the state level in
        // NeoStateBrowserTest — here the observable contract is the
        // reset counts).
        host.onPageFinished(host.currentTab()!!)
        assertEquals(0, state.findCurrent)
        assertEquals(0, state.findTotal)
        assertTrue("the bar stays open — Chrome keeps it per tab", state.findBarOpen)
        assertEquals("example", state.findQuery)
    }

    @Test
    fun `find counts reset when switching to another tab`() {
        val (state, host) = hostWithParentTab()
        findInProgress(state)
        host.openTab("https://other.example", incognito = false)
        assertEquals(0, state.findCurrent)
        assertEquals(0, state.findTotal)
        assertTrue("the bar stays open — Chrome keeps it per tab", state.findBarOpen)
        assertEquals("example", state.findQuery)
    }

    @Test
    fun `closed find bar is untouched by a page commit`() {
        val (state, host) = hostWithParentTab()
        assertFalse(state.findBarOpen)
        host.onPageFinished(host.currentTab()!!)
        assertFalse(state.findBarOpen)
        assertEquals(0, state.findCurrent)
        assertEquals(0, state.findTotal)
        assertEquals("", state.findQuery)
    }
}
