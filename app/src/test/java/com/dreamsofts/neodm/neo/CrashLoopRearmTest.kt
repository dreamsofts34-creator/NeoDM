package com.dreamsofts.neodm.neo

import android.os.Looper
import com.dreamsofts.neodm.runtime.SafeMode
import com.neodm.ui.model.NeoState
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

/**
 * Spec 025 crash-hardening, re-audit R1: the startup marker is
 * per-load, not one-shot per start. Every new main-frame navigation
 * of the current tab re-arms it ([FulgurisBrowserHost.onPageStarted])
 * and every page finish clears it ([FulgurisBrowserHost.onPageFinished]),
 * so a process death mid-load is flagged on the next start no
 * matter how many pages already finished cleanly in this start.
 * Driven through the real host with a real [SafeMode] over a temp
 * dir; a "process death" is simply a marker left behind (no finish
 * clears it), exactly what a real crash leaves.
 */
@RunWith(RobolectricTestRunner::class)
class CrashLoopRearmTest {

    private fun awaitReady(host: FulgurisBrowserHost, timeoutMs: Long = 10_000) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!host.tabsReady && System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idleFor(100, TimeUnit.MILLISECONDS)
            Thread.sleep(50)
        }
    }

    /** A host over a fresh SafeMode dir, with its home tab current. */
    private fun hostWithSafeMode(dir: File): Triple<NeoState, FulgurisBrowserHost, SafeMode> {
        val safeMode = SafeMode(dir)
        safeMode.onProcessStart() // the marker is written for this start
        val app = RuntimeEnvironment.getApplication()
        val state = NeoState()
        val host = FulgurisBrowserHost(app, state, safeMode = safeMode)
        state.browserBridge = host
        awaitReady(host)
        assertTrue("host must finish init before the marker is driven", host.tabsReady)
        // The home tab: its finish skips history/preview, so only
        // the marker moves when the host's finish/start run.
        host.openTab(null, incognito = false)
        return Triple(state, host, safeMode)
    }

    private fun marker(dir: File) = File(dir, SafeMode.MARKER_FILE_NAME)

    @Test
    fun `a crash after the first finish still flags the next start`() {
        val dir = Files.createTempDirectory("neodm-rearm-test").toFile()
        try {
            val (_, host, _) = hostWithSafeMode(dir)
            val tab = host.currentTab()!!
            // First finish clears the marker (the old one-shot
            // behaviour stopped here).
            host.onPageFinished(tab)
            assertFalse(marker(dir).exists())
            // A second navigation starts: the marker is re-armed.
            host.onPageStarted(tab)
            assertTrue(marker(dir).exists())
            // The process dies mid-load — no finish clears it.
            val next = SafeMode(dir)
            next.onProcessStart()
            assertTrue(next.lastStartCrashed)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `rearm then finish leaves the next start clean`() {
        val dir = Files.createTempDirectory("neodm-rearm-test").toFile()
        try {
            val (_, host, _) = hostWithSafeMode(dir)
            val tab = host.currentTab()!!
            host.onPageFinished(tab)
            assertFalse(marker(dir).exists())
            host.onPageStarted(tab)
            assertTrue(marker(dir).exists())
            host.onPageFinished(tab)
            assertFalse(marker(dir).exists())
            val next = SafeMode(dir)
            next.onProcessStart()
            assertFalse(next.lastStartCrashed)
        } finally {
            dir.deleteRecursively()
        }
    }
}
