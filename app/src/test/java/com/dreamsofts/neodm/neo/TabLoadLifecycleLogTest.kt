package com.dreamsofts.neodm.neo

import android.os.Looper
import com.dreamsofts.neodm.logging.NeoLog
import com.neodm.ui.model.NeoState
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

/**
 * Phone verdict #3 §D: every tab-load stage writes one NeoLog
 * line (stage + tab id + host only), so the Debug-logs export
 * shows the last load stage before a crash. Driven through the
 * real host (same pattern as [CrashLoopRearmTest]): the home tab
 * keeps the finish path cheap (no history/preview branch), and
 * the host-extraction itself is covered by NeoLogTest's `hostOf`
 * unit test — here each test asserts its stage line is emitted
 * with the right tab id.
 */
@RunWith(RobolectricTestRunner::class)
class TabLoadLifecycleLogTest {

    private lateinit var tempDir: File

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("neodm-lifecycle-log-test").toFile()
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
        assertTrue("host must finish init before the lifecycle is driven", host.tabsReady)
        host.openTab(null, incognito = false)
        return host
    }

    private fun messages(): List<String> = NeoLog.entries().map { it.message }

    @Test
    fun `openOrLoadUrl logs load-started with tab id and host only`() {
        val host = hostWithHomeTab()
        val tab = host.currentTab()!!
        NeoLog.initForTest(tempDir) // clear the openTab lines
        host.openOrLoadUrl("https://www.google.com/search?q=secret-token")

        val lines = messages()
        assertTrue(
            "load-started line missing: $lines",
            lines.any { it == "load-started tab=${tab.id} url=www.google.com" },
        )
        assertTrue("query string must never be logged: $lines", lines.none { it.contains("secret-token") })
    }

    @Test
    fun `onTabChanged logs tab-changed with the tab id`() {
        val host = hostWithHomeTab()
        val tab = host.currentTab()!!
        NeoLog.initForTest(tempDir)
        host.onTabChanged(tab)

        assertTrue(
            "tab-changed line missing: ${messages()}",
            messages().any { it.startsWith("tab-changed tab=${tab.id} url=") },
        )
    }

    @Test
    fun `onPageStarted logs page-started with the tab id`() {
        val host = hostWithHomeTab()
        val tab = host.currentTab()!!
        NeoLog.initForTest(tempDir)
        host.onPageStarted(tab)

        assertTrue(
            "page-started line missing: ${messages()}",
            messages().any { it.startsWith("page-started tab=${tab.id} url=") },
        )
    }

    @Test
    fun `onPageFinished logs page-finished with the tab id`() {
        val host = hostWithHomeTab()
        val tab = host.currentTab()!!
        NeoLog.initForTest(tempDir)
        host.onPageFinished(tab)

        assertTrue(
            "page-finished line missing: ${messages()}",
            messages().any { it.startsWith("page-finished tab=${tab.id} url=") },
        )
    }

    @Test
    fun `registerView logs view-registered with the tab id`() {
        val host = hostWithHomeTab()
        val tab = host.currentTab()!!
        val view = host.engineWebView(tab.id)!!
        NeoLog.initForTest(tempDir)
        host.registerView(view, tab.id)

        assertTrue(
            "view-registered line missing: ${messages()}",
            messages().any { it.startsWith("view-registered tab=${tab.id} url=") },
        )
    }
}
