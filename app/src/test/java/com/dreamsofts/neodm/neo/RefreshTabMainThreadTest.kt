package com.dreamsofts.neodm.neo

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.dreamsofts.neodm.data.DownloadEntity
import com.dreamsofts.neodm.data.DownloadStatus
import com.neodm.ui.model.NeoState
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import android.os.Looper

/**
 * CI-fix-30 (F11, E2E run 4): the engine's refresh flow runs on an
 * engine worker thread (no Looper) and calls `openRefreshTab`, which
 * constructs a WebView through `tabsManager.newTab`. Before this fix
 * the construction ran on the caller's thread and threw
 * `WebView cannot be initialized on a thread that has no Looper`,
 * surfacing as the non-cancelable "Couldn't open tab" dialog that
 * blocked flows 03/08/09. The open must hop to the Main thread, so
 * this test drives it from a background thread and asserts the tab
 * is created with no failure dialog.
 */
@RunWith(RobolectricTestRunner::class)
class RefreshTabMainThreadTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private fun awaitReady(host: FulgurisBrowserHost, timeoutMs: Long = 10_000) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!host.tabsReady && System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idleFor(100, TimeUnit.MILLISECONDS)
            Thread.sleep(50)
        }
    }

    /** Pumps the Main looper until [latch] fires (or the deadline passes). */
    private fun pumpUntil(latch: CountDownLatch, timeoutMs: Long = 10_000): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (latch.count > 0 && System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idleFor(100, TimeUnit.MILLISECONDS)
            Thread.sleep(50)
        }
        return latch.count == 0L
    }

    private fun entity() = DownloadEntity(
        id = 7,
        url = "https://cdn.example.com/old/file.zip",
        fileName = "file.zip",
        referrer = "https://example.com/page",
        userAgent = "NeoDM-test",
        totalBytes = 4096,
        destination = "Download",
        partPath = "/tmp/file.zip.part",
        createdAt = 1000,
        updatedAt = 1000,
        status = DownloadStatus.FAILED,
        errorReason = "LINK_EXPIRED",
    )

    @Test
    fun `openRefreshTab from a worker thread creates the tab without the failure dialog`() {
        val state = NeoState()
        val host = FulgurisBrowserHost(context, state)
        state.browserBridge = host
        awaitReady(host)
        assertTrue("the core must finish restoring before tabs open", host.tabsReady)

        val info = BrowserRefreshCoordinator().attachmentFor(entity())
        val result = AtomicReference<String?>()
        val error = AtomicReference<Throwable?>()
        val done = CountDownLatch(1)
        // The engine's refresh await: a plain worker thread with no
        // Looper — exactly the thread run 4's F11 threw on.
        Thread {
            runCatching {
                result.set(runBlocking { host.openRefreshTab("https://example.com/page", info) })
            }.onFailure { error.set(it) }
            done.countDown()
        }.apply { isDaemon = true }.start()

        assertTrue("openRefreshTab must complete", pumpUntil(done))
        assertNull("openRefreshTab must not throw off the Main thread", error.get())
        val tabId = result.get()
        assertNotNull("the refresh tab must be created", tabId)
        assertFalse("no tab-create failure may be set", state.tabCreateFailed)
        assertNull(state.tabCreateFailedDetail)
        // The returned id is a live engine tab.
        assertNotNull(host.engineWebView(tabId!!.toInt()))
    }
}
