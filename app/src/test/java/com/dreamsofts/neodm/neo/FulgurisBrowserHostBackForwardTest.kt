package com.dreamsofts.neodm.neo

import android.os.Looper
import com.dreamsofts.neodm.logging.NeoLog
import com.neodm.ui.model.NeoState
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

/**
 * Sim run 5 S09: [FulgurisBrowserHost.backForwardEntries] must read
 * the current tab's WebView, not the hosted view. Dropping to the NTP
 * releases the AndroidView hosting (`unregisterView` nulls
 * `currentView`) while the tab keeps its WebView and its history —
 * so the old `currentView` read returned empty/-1 exactly when the
 * NTP is showing, and `goForward()`'s NTP-restore branch never
 * fired (menu Forward skipped example.com for wikipedia.org).
 *
 * Driven through the real host (same pattern as
 * [TabLoadLifecycleLogTest]); the history is seeded via
 * Robolectric's shadow WebView (`pushEntryToHistory` + `goBack`
 * step the shadow's index — no navigation happens).
 */
@RunWith(RobolectricTestRunner::class)
class FulgurisBrowserHostBackForwardTest {

    private lateinit var tempDir: File

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("neodm-backforward-test").toFile()
        NeoLog.initForTest(tempDir)
    }

    @After
    fun tearDown() {
        NeoLog.initForTest(null)
        tempDir.deleteRecursively()
    }

    private fun awaitReady(host: FulgurisBrowserHost, timeoutMs: Long = 10_000) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!host.tabsReady && System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idleFor(100, TimeUnit.MILLISECONDS)
            Thread.sleep(50)
        }
    }

    /** A host over a fresh state, with its home tab current. */
    private fun hostWithHomeTab(): FulgurisBrowserHost {
        val app = RuntimeEnvironment.getApplication()
        val state = NeoState()
        val host = FulgurisBrowserHost(app, state)
        state.browserBridge = host
        awaitReady(host)
        assertTrue("host must finish init before the history is driven", host.tabsReady)
        host.openTab(null, incognito = false)
        return host
    }

    @Test
    fun `backForwardEntries still returns the tab history after unregisterView (sim run 5 S09)`() {
        val host = hostWithHomeTab()
        val tab = host.currentTab()!!
        val view = tab.webView
        assertNotNull("home tab must own a live WebView", view)
        view!!
        // Tab 1's history is [example.com, wikipedia.org], at its
        // first entry — the WebView state Back #2 of the S09 flow
        // leaves it in (the NTP drop does not move the WebView).
        val shadow = shadowOf(view)
        shadow.pushEntryToHistory("https://example.com")
        shadow.pushEntryToHistory("https://www.wikipedia.org")
        view.goBack()
        // Hosted, the read works — this passed before the fix too.
        host.registerView(view, tab.id)
        val (hostedEntries, hostedIndex) = host.backForwardEntries()
        assertEquals(
            listOf("https://example.com", "https://www.wikipedia.org"),
            hostedEntries.map { it.url },
        )
        assertEquals(0, hostedIndex)
        // The NTP drop: AndroidView.onRelease calls unregisterView,
        // which nulls currentView — the tab still owns the view.
        host.unregisterView(view, tab.id)
        assertNull("currentView must be null after the NTP drop", host.currentView)
        assertTrue("the tab must keep its WebView across the drop", tab.webView === view)
        // Pre-fix this returned emptyList to -1 (currentView null);
        // post-fix the tab's list is still readable, so goForward()'s
        // NTP-restore branch can fire.
        val (entries, index) = host.backForwardEntries()
        assertEquals(
            listOf("https://example.com", "https://www.wikipedia.org"),
            entries.map { it.url },
        )
        assertEquals(0, index)
    }

    @Test
    fun `backForwardEntries with no history returns empty and -1`() {
        val app = RuntimeEnvironment.getApplication()
        val state = NeoState()
        val host = FulgurisBrowserHost(app, state)
        state.browserBridge = host
        awaitReady(host)
        assertTrue("host must finish init before the read", host.tabsReady)
        // A fresh host always has a home tab (closing the only tab
        // auto-creates another), so "no tab" is unreachable — the
        // fall-through is exercised through the tab that never
        // navigated instead: its shadow history is empty, index -1.
        // (The first draft asserted a fresh host has no tab; it does.)
        val tab = host.currentTab()
        assertNotNull("fresh host must start with a home tab", tab)
        val (entries, index) = host.backForwardEntries()
        assertEquals(emptyList<String>(), entries.map { it.url })
        assertEquals(-1, index)
    }
}
