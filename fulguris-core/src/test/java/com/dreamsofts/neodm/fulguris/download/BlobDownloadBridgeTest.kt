package com.dreamsofts.neodm.fulguris.download

import android.os.Looper
import android.util.Log
import com.dreamsofts.neodm.fulguris.view.WebViewEx
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowLog

/**
 * B-9 (backend stability audit §3/§8): the BlobDownloadBridge posted
 * its callback to the main handler with no guard — a throwing
 * callback (or an oversize payload) killed the app on the main
 * thread, the same class as the ArrayBuffer crash fixed 2026-12-05.
 * The bridge must log the failure and fail visibly, never throw.
 *
 * Runs under Robolectric: the bridge is exercised through a real
 * [WebViewEx] with no tab attached, so the tab proxy is
 * uninitialised and the host-notification step is skipped by the
 * `::proxy.isInitialized` check. What is asserted here is the
 * never-throw guard itself (a throwing callback must not escape the
 * main looper) and the log line it leaves behind. The
 * host-notification step is the listener's failure path
 * ([FulgurisDownloadListenerTest] covers the host hand-off).
 */
@RunWith(RobolectricTestRunner::class)
class BlobDownloadBridgeTest {

    private fun webView() = WebViewEx(RuntimeEnvironment.getApplication())

    private fun idleMainLooper() = shadowOf(Looper.getMainLooper()).idle()

    private fun loggedErrorMessages(): List<String> =
        ShadowLog.getLogs()
            .filter { it.tag == "Fulguris" && it.type == Log.ERROR }
            .map { it.msg }

    @Test
    fun `throwing blob callback is logged and does not crash`() {
        val view = webView()
        view.onBlobDownload = { _, _ -> throw RuntimeException("boom from callback") }
        view.BlobDownloadBridge().onData("data:text/plain;base64,aGVsbG8=", "hello.txt")

        // Pre-fix this rethrows the callback's RuntimeException out of
        // the main looper: the app died on the main thread.
        idleMainLooper()

        assertTrue(
            "expected the callback failure to be logged, got: ${loggedErrorMessages()}",
            loggedErrorMessages().any { it.contains("Blob download callback failed") },
        )
    }

    @Test
    fun `normal blob payload reaches the callback`() {
        val view = webView()
        val seen = mutableListOf<Pair<String, String>>()
        view.onBlobDownload = { dataUrl, filename -> seen += dataUrl to filename }
        view.BlobDownloadBridge().onData("data:text/plain;base64,aGVsbG8=", "hello.txt")
        idleMainLooper()
        assertEquals(listOf("data:text/plain;base64,aGVsbG8=" to "hello.txt"), seen)
    }

    @Test
    fun `onTooLarge and onProgress do not crash with no tab attached`() {
        val view = webView()
        val bridge = view.BlobDownloadBridge()
        bridge.onTooLarge()
        bridge.onProgress(50, 100)
        // Pre-fix a throwing host call here would escape the main
        // looper; with no tab attached the posted lambdas must simply
        // run and return.
        idleMainLooper()
    }

    @Test
    fun `oversize guard refuses payloads over the limit and accepts the boundary`() {
        // A small limit, so the test never allocates a 100 MB string:
        // the guard is purely a length check and the limit is a
        // parameter. The production limit is asserted below.
        assertTrue(isBlobDataUrlOversize("x".repeat(101), maxDataUrlLength = 100))
        assertFalse(isBlobDataUrlOversize("x".repeat(100), maxDataUrlLength = 100))
        assertFalse(isBlobDataUrlOversize("x".repeat(99), maxDataUrlLength = 100))
        // The production limit matches the 100 MB blob guard: base64
        // expands 3 bytes to 4 chars, plus header slack.
        assertEquals(MAX_BLOB_BYTES * 4 / 3 + 1024, MAX_BLOB_DATA_URL_LENGTH)
    }
}
