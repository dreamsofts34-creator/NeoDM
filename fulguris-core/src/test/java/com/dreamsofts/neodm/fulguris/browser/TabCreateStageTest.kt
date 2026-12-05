package com.dreamsofts.neodm.fulguris.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Lane A diagnostics (phone verdict #3 Bug A): building a tab
 * reports every `createWebView` stage boundary to the host seam,
 * in order, with the tab id and the URL host only (never a full
 * URL). The app host turns each stage into one NeoLog line, so
 * the Debug-logs export shows the last creation stage before a
 * tab-load crash.
 */
@RunWith(RobolectricTestRunner::class)
class TabCreateStageTest {

    private val fixture = TabFailureFixture()

    @Before
    fun setUp() = fixture.setUp()

    @Test
    fun `tab construction reports all seven stages in order`() {
        val tab = fixture.newTab()

        val expected = listOf(
            "start",
            "client-built",
            "profile-bound",
            "settings-applied",
            "doc-start-installed",
            "sw-bridge-installed",
            "created",
        )
        assertEquals(
            "every createWebView stage must reach the host, in order: ${fixture.host.createStages}",
            expected,
            fixture.host.createStages.map { it.second },
        )
        assertEquals(
            "every stage carries this tab's id",
            List(expected.size) { tab.id.toLong() },
            fixture.host.createStages.map { it.first },
        )
        assertEquals(
            "every stage carries the URL host only, never the full URL",
            List(expected.size) { "example.com" },
            fixture.host.createStages.map { it.third },
        )
    }

    @Test
    fun `a throwing stage logger never breaks tab creation`() {
        // The seam is wrapped in runCatching: a host whose stage
        // sink throws on every stage must still leave a live
        // WebView. Without the guard the throw would abort
        // createWebView mid-way (the constructor catch would null
        // the view and record a thaw failure instead).
        fixture.host = object : TabFailureFixture.FakeHost(fixture.app) {
            override fun onTabCreateStage(tabId: Long, stage: String, urlHost: String) {
                throw IllegalStateException("stage sink down")
            }
        }
        val tab = fixture.newTab()
        assertNotNull("tab creation must complete with a live WebView", tab.webView)
    }
}
