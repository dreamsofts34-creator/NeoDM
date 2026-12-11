package com.dreamsofts.neodm.neo

import android.webkit.WebView
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/**
 * VS Engine step 1b regression tests (build-14 phone verdict): the
 * in-page playlist fallback must fetch with NO Referer — the browser
 * would otherwise send the top page as Referer, the same poison
 * Referer that 403'd the direct fetch (twimg anti-hotlink).
 *
 * The script is asserted directly (no WebView evaluation): the
 * transport's fetch only runs against a live page.
 */
@RunWith(RobolectricTestRunner::class)
class VsPageFetchTransportTest {

    private fun transport(): VsPageFetchTransport {
        val view = WebView(RuntimeEnvironment.getApplication())
        return VsPageFetchTransport(view)
    }

    @Test
    fun `in-page fetch sends no Referer`() {
        val script = transport().buildFetchScript(
            "vs1",
            "https://video.twimg.com/playlist.m3u8",
        )

        assertTrue(
            "the fetch init must carry referrerPolicy no-referrer: $script",
            script.contains("referrerPolicy:'no-referrer'"),
        )
    }

    @Test
    fun `in-page fetch keeps the session and follows redirects`() {
        val script = transport().buildFetchScript(
            "vs1",
            "https://video.twimg.com/playlist.m3u8",
        )

        // Cookies still travel (credentials:'include') and redirects
        // are followed — only the Referer is dropped.
        assertTrue(script.contains("credentials:'include'"))
        assertTrue(script.contains("redirect:'follow'"))
        // The URL and request id are embedded (quoted, never raw).
        // JSONObject.quote escapes '/' as '\/' — the embedded URL
        // carries escaped slashes (the same JS string value at
        // runtime), so the raw URL never appears in the script.
        assertTrue(script.contains("https:\\/\\/video.twimg.com\\/playlist.m3u8"))
        assertTrue(script.contains("vs1"))
    }
}
