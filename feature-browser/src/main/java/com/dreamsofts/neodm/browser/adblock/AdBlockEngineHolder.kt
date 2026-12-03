package com.dreamsofts.neodm.browser.adblock

import android.content.Context
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * The process-wide ad-block engine (spec 025 Batch C, §7): one
 * [AdBlock] per process, built once and shared by the browser host
 * (the pipeline's engine) and the Settings screen (the controller).
 * The WebView lives in the main process, so this holder lives there
 * too; the `:browser` process never touches it.
 *
 * The engine is usable immediately after [get] — requests use the
 * last completed generation, and before the first compile completes
 * the engine is empty (fail-open: nothing blocked). [start] runs in
 * the background and compiles the bundled list first, so the gap is
 * one background compile.
 */
object AdBlockEngineHolder {
    @Volatile
    private var instance: AdBlock? = null

    /** The shared engine, built on first call. */
    fun get(context: Context): AdBlock {
        return instance ?: synchronized(this) {
            instance ?: build(context.applicationContext).also { instance = it }
        }
    }

    /** Drops the shared engine (tests only — the next [get] rebuilds it). */
    fun resetForTest() {
        synchronized(this) { instance = null }
    }

    private fun build(appContext: Context): AdBlock {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val db = FilterDb.open(appContext)
        val filterDir = File(appContext.filesDir, "filters").apply { mkdirs() }
        val store = RoomAdBlockStore(db, filterDir)
        val prefs = FilterPrefs.fromContext(appContext)
        val adBlock = AdBlock(
            store = store,
            prefs = prefs,
            fetch = { url -> httpGet(url) },
            ownListText = { NeoDmFilters.loadAsset(appContext) },
            scope = scope,
        )
        scope.launch {
            try {
                adBlock.start()
            } catch (t: Throwable) {
                // Phone-failure audit (spec 025, 2026-12-03): the old
                // `catch (Exception)` let an Error escape — an
                // OutOfMemoryError compiling the filter lists on a
                // low-RAM device is an uncaught coroutine exception,
                // and the default handler kills the process. Fail-open
                // the same way for any Throwable (cancellation is
                // not a failure: it is rethrown).
                if (t is CancellationException) throw t
                // The engine stays empty (fail-open: nothing blocked)
                // when the bundled list cannot load — a missing or
                // corrupt asset, a failed seed, or a failed compile
                // must never escape as an uncaught coroutine exception
                // (on a device that would kill the process; in a test
                // JVM it poisons the next runTest). The next start
                // recompiles from the lists.
            }
        }
        return adBlock
    }

    /**
     * The default list fetch: a plain HTTPS GET (no new dependency —
     * the lists are static text over HTTPS; redirects are followed).
     */
    private fun httpGet(url: String): ByteArray {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 15_000
        connection.readTimeout = 30_000
        connection.setRequestProperty("User-Agent", "NeoDM/1.0 (ad-block list update)")
        connection.setRequestProperty("Accept", "text/plain, */*")
        try {
            val code = connection.responseCode
            if (code !in 200..299) throw IllegalStateException("HTTP $code for $url")
            return connection.inputStream.use { it.readBytes() }
        } finally {
            connection.disconnect()
        }
    }
}
