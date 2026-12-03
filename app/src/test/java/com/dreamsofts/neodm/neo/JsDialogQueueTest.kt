package com.dreamsofts.neodm.neo

import android.os.Looper
import com.neodm.ui.model.NeoState
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

/**
 * Spec 025 H (§15) + 2026-12-03 gap audit C1: the host's JS-dialog
 * queue, driven through the real [FulgurisBrowserHost] — a second
 * tab's alert while one is showing waits its turn, and both pages'
 * results are answered in order (the old single slot clobbered the
 * first, leaving its script hung on an unanswered JsResult).
 */
@RunWith(RobolectricTestRunner::class)
class JsDialogQueueTest {

    private fun awaitReady(host: FulgurisBrowserHost, timeoutMs: Long = 10_000) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!host.tabsReady && System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idleFor(100, TimeUnit.MILLISECONDS)
            Thread.sleep(50)
        }
    }

    @Test
    fun `second js dialog waits and both results are answered in order`() {
        val app = RuntimeEnvironment.getApplication()
        val state = NeoState()
        val host = FulgurisBrowserHost(app, state)
        // Production wires this in MainActivity — without it the
        // state's answers never reach the host.
        state.browserBridge = host
        awaitReady(host)
        assertTrue("host must finish init before the dialogs are driven", host.tabsReady)

        val results = mutableListOf<String?>()
        host.showJsDialog("alert", "https://a.example/", "First", "") { results += it }
        host.showJsDialog("alert", "https://b.example/", "Second", "") { results += it }

        assertEquals("First", state.jsDialog?.message)
        state.answerJsDialog("")
        assertEquals(listOf(""), results)
        assertEquals("Second", state.jsDialog?.message)
        state.answerJsDialog("")
        assertEquals(listOf("", ""), results)
        assertNull(state.jsDialog)
    }
}
