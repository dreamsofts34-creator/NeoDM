package com.dreamsofts.neodm.neo

import android.os.Looper
import com.dreamsofts.neodm.logging.LogLevel
import com.dreamsofts.neodm.logging.LogTags
import com.dreamsofts.neodm.logging.NeoLog
import com.neodm.ui.model.NeoState
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

/**
 * Lane A diagnostics (phone verdict #3 Bug A): every
 * `onRenderProcessGone` branch writes its own NeoLog line (the
 * core's FulgurisLog lines never reach NeoLog), every
 * `createWebView` stage writes one `tab-create` line, and every
 * tab creation writes one `tab-created` memory line — so the
 * Debug-logs export names the last stage before a tab-load crash.
 * Driven through the real host (same pattern as
 * [TabLoadLifecycleLogTest] / [FulgurisBrowserHandoffTest]).
 */
@RunWith(RobolectricTestRunner::class)
class TabCrashLifecycleLogTest {

    private lateinit var tempDir: File

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("neodm-crash-log-test").toFile()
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

    /** A host over a fresh state, with a parent tab current. */
    private fun hostWithParentTab(parentUrl: String = "https://example.com"): Triple<NeoState, FulgurisBrowserHost, Int> {
        val app = RuntimeEnvironment.getApplication()
        val state = NeoState()
        val host = FulgurisBrowserHost(app, state)
        state.browserBridge = host
        awaitReady(host)
        assertTrue("host must finish init before the crash is driven", host.tabsReady)
        val parent = host.openTab(parentUrl, incognito = false)
        return Triple(state, host, parent.engineTabId!!.toInt())
    }

    private fun messages(): List<String> = NeoLog.entries().map { it.message }

    @Test
    fun `background tab renderer crash logs render-process-gone with background true`() {
        val (state, host, _) = hostWithParentTab()
        val backgroundTab = host.currentTab()!!
        backgroundTab.renderProcessCrashed = true
        val foreground = host.openTab("https://example.org", incognito = false)
        val foregroundId = foreground.engineTabId!!.toInt()
        assertEquals(foregroundId, host.currentTabId)
        NeoLog.initForTest(tempDir)

        host.onRenderProcessGone(backgroundTab)

        assertNull("a background crash shows no card", state.tabCrashed)
        assertTrue(
            "background render-process-gone line missing: ${messages()}",
            messages().any {
                it == "render-process-gone tab=${backgroundTab.id} url=example.com didCrash=true background=true"
            },
        )
        assertEquals(
            "exactly one render-process-gone line — the foreground tab must not be named",
            1,
            messages().count { it.startsWith("render-process-gone") },
        )
    }

    @Test
    fun `killed current tab with no URL logs render-process-killed and removes it silently`() {
        val (state, host, _) = hostWithParentTab()
        val blank = host.openTab("about:blank", incognito = false)
        val blankId = blank.engineTabId!!.toInt()
        assertEquals(blankId, host.currentTabId)
        val tab = host.currentTab()!!
        // didCrash == false (the default): the system killed the
        // renderer and the tab never committed a URL.
        NeoLog.initForTest(tempDir)

        host.onRenderProcessGone(tab)

        assertNull("a silently removed tab shows no card", state.tabCrashed)
        assertTrue(
            "render-process-killed line missing: ${messages()}",
            messages().any {
                it == "render-process-killed tab=${tab.id} url=- didCrash=false removed-silently=true"
            },
        )
        assertTrue(
            "the blank tab must be gone from the switcher",
            state.tabs.none { it.engineTabId == blankId.toString() },
        )
    }

    @Test
    fun `current tab renderer crash logs render-process-gone error with retry count`() {
        val (state, host, _) = hostWithParentTab()
        val tab = host.currentTab()!!
        tab.renderProcessCrashed = true
        NeoLog.initForTest(tempDir)

        host.onRenderProcessGone(tab)

        assertTrue("the crash card must show", state.tabCrashed != null)
        val entry = NeoLog.entries().firstOrNull {
            it.message == "render-process-gone tab=${tab.id} url=example.com didCrash=true retry=1 canRetry=true"
        }
        assertTrue("crash render-process-gone line missing: ${messages()}", entry != null)
        assertEquals("the crashed branch logs at ERROR", LogLevel.ERROR, entry!!.level)
        assertEquals("the crashed branch logs under the crash tag", LogTags.CRASH, entry.tag)
    }

    @Test
    fun `second crash while the card shows logs card-already-showing and does not recount`() {
        val (state, host, _) = hostWithParentTab()
        val tab = host.currentTab()!!
        tab.renderProcessCrashed = true
        NeoLog.initForTest(tempDir)

        host.onRenderProcessGone(tab)
        host.onRenderProcessGone(tab)

        assertTrue("the crash card must show", state.tabCrashed != null)
        assertTrue(
            "card-already-showing line missing: ${messages()}",
            messages().any {
                it == "render-process-gone tab=${tab.id} url=example.com didCrash=true card-already-showing=true"
            },
        )
        assertTrue(
            "the second crash must not count as retry 2: ${messages()}",
            messages().none { it.contains("retry=2") },
        )
    }

    @Test
    fun `opening a tab logs all seven tab-create stages plus tab-created`() {
        val (_, host, parentId) = hostWithParentTab()
        val parentTab = host.currentTab()!!
        assertEquals(parentId, parentTab.id)

        val stages = listOf(
            "start",
            "client-built",
            "profile-bound",
            "settings-applied",
            "doc-start-installed",
            "sw-bridge-installed",
            "created",
        )
        for (stage in stages) {
            assertTrue(
                "tab-create stage $stage missing for the parent tab: ${messages()}",
                messages().any { it == "tab-create tab=$parentId stage=$stage url=example.com" },
            )
        }
        assertTrue(
            "tab-created memory line missing: ${messages()}",
            messages().any {
                it.startsWith("tab-created tab=$parentId mem-avail-mb=") &&
                    it.contains(" mem-total-mb=") && it.contains(" webview=")
            },
        )
    }

    @Test
    fun `onTabCreateStage logs one tab-create line for the given stage`() {
        val (_, host, _) = hostWithParentTab()
        val tab = host.currentTab()!!
        NeoLog.initForTest(tempDir)

        host.onTabCreateStage(tab.id.toLong(), "settings-applied", "example.com")

        assertTrue(
            "tab-create line missing: ${messages()}",
            messages().any { it == "tab-create tab=${tab.id} stage=settings-applied url=example.com" },
        )
    }

    @Test
    fun `onTabWebViewCreated logs tab-created with memory and webview version`() {
        val (_, host, _) = hostWithParentTab()
        val tab = host.currentTab()!!
        NeoLog.initForTest(tempDir)

        host.onTabWebViewCreated(tab)

        assertTrue(
            "tab-created line missing: ${messages()}",
            messages().any {
                it.startsWith("tab-created tab=${tab.id} mem-avail-mb=") &&
                    it.contains(" mem-total-mb=") && it.contains(" webview=")
            },
        )
    }
}
