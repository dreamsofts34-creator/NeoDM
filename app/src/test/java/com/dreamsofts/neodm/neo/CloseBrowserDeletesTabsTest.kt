package com.dreamsofts.neodm.neo

import android.os.Looper
import com.dreamsofts.neodm.fulguris.browser.SessionsManager
import com.neodm.ui.model.NeoState
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

/**
 * Spec 025 H (§13) + 2026-12-03 gap audit A1: the crash card's
 * "Close browser" action deletes the saved tabs — driven through
 * the real [FulgurisBrowserHost]. The session file the host's init
 * wrote must be gone right after `closeBrowser()`, so the next
 * launch cannot restore the crashed tab (the crash loop). The
 * no-rewrite guard itself is pinned at the core level
 * (`DeleteSavedTabsTest`); this test pins the host wiring.
 */
@RunWith(RobolectricTestRunner::class)
class CloseBrowserDeletesTabsTest {

    private fun awaitReady(host: FulgurisBrowserHost, timeoutMs: Long = 10_000) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!host.tabsReady && System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idleFor(100, TimeUnit.MILLISECONDS)
            Thread.sleep(50)
        }
    }

    @Test
    fun `closeBrowser deletes the saved session file`() {
        val app = RuntimeEnvironment.getApplication()
        val state = NeoState()
        val host = FulgurisBrowserHost(app, state)
        awaitReady(host)
        assertTrue("host must finish init before closeBrowser is driven", host.tabsReady)

        // CI-fix-30: the init's session save is async (IO
        // dispatcher) AND the init can launch it twice (the
        // restore switch's save + a title-change save), whose two
        // concurrent writes race the shared temp/backup files and
        // can delete the only copy — polling the file on a wall
        // clock cannot distinguish "slow write" from "write lost
        // to the race", which is why this test flaked on CI (run
        // 47160231721: the 10 s poll ran full and the file was
        // never there). Await the REAL save completion instead:
        // quiescence, then a fresh save driven here, then
        // quiescence again (see `FulgurisBrowserHost
        // .awaitSessionFileSaved`). The 10 s bound stays as a
        // failure timeout — a save that never completes must fail
        // the test, not hang it — it is not a poll. File
        // existence (not a bundle read-back) is the signal: the
        // session bundle holds WebView state that Robolectric
        // cannot always unparcel, but the delete under test is a
        // file delete either way.
        runBlocking {
            withTimeout(10_000) { host.awaitSessionFileSaved() }
        }

        val sessions = SessionsManager(app)
        assertTrue(
            "the init must have a current session",
            sessions.currentSessionName().isNotBlank(),
        )
        val name = sessions.fileNameFromSessionName(sessions.currentSessionName())
        val sessionFile = java.io.File(app.filesDir, name)
        assertTrue("the init must have written a session file to delete", sessionFile.exists())

        host.closeBrowser()

        assertTrue(
            "the session file must be gone right after closeBrowser",
            !sessionFile.exists(),
        )
    }
}
