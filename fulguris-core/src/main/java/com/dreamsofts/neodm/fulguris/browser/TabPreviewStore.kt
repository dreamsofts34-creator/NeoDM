package com.dreamsofts.neodm.fulguris.browser

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import com.dreamsofts.neodm.fulguris.utils.FileUtils
import com.dreamsofts.neodm.fulguris.utils.FulgurisLog
import com.dreamsofts.neodm.fulguris.view.WebPageTab
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileOutputStream
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Live tab previews for the grid tab switcher.
 *
 * NEW for NeoDM (spec 019): Fulguris has no tab previews — its tab
 * drawer is a plain list. NeoDM's Chrome-like switcher shows a live
 * card per tab, so the preview is captured from the tab's WebView
 * itself: on page finish and when a tab goes to the background (the
 * host calls [capture] at both points).
 *
 * A preview is a downscaled draw of the WebView's current viewport
 * (max 480 px wide, RGB_565). It is kept in a small memory LRU and
 * on disk under the app cache dir, keyed by tab id. A tab with no
 * preview yet returns null — the switcher shows its favicon + title
 * instead, never a fake image.
 */
@Singleton
class TabPreviewStore @Inject constructor(
    private val application: Application
) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val memCache = object : LruCache<Int, Bitmap>(FileUtils.megabytesToBytes(4).toInt()) {
        override fun sizeOf(key: Int, value: Bitmap) = value.byteCount
    }

    private val previewDir: File
        get() = File(application.cacheDir, "tab-previews").apply { mkdirs() }

    private fun previewFile(tabId: Int): File = File(previewDir, "tab-$tabId.jpg")

    /**
     * Capture the tab's WebView into a preview bitmap (memory + disk).
     * Must be called on the main thread; calls from another thread are
     * re-posted to the main thread. No-op when the tab has no WebView
     * yet or the WebView has no size.
     */
    fun capture(tab: WebPageTab) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            Handler(Looper.getMainLooper()).post { capture(tab) }
            return
        }
        val webView = tab.webView ?: return
        if (webView.width <= 0 || webView.height <= 0) return
        try {
            val scale = (MAX_PREVIEW_WIDTH_PX.toFloat() / webView.width).coerceAtMost(1f)
            val w = (webView.width * scale).toInt().coerceAtLeast(1)
            val h = (webView.height * scale).toInt().coerceAtLeast(1)
            val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.RGB_565)
            val canvas = Canvas(bitmap)
            canvas.scale(scale, scale)
            webView.draw(canvas)
            synchronized(memCache) {
                memCache.put(tab.id, bitmap)
            }
            val file = previewFile(tab.id)
            scope.launch {
                try {
                    FileOutputStream(file).use {
                        bitmap.compress(Bitmap.CompressFormat.JPEG, 85, it)
                        it.flush()
                    }
                } catch (e: Exception) {
                    FulgurisLog.w(e, "Failed to save tab preview for tab ${tab.id}")
                }
            }
        } catch (e: Exception) {
            FulgurisLog.w(e, "Failed to capture tab preview for tab ${tab.id}")
        }
    }

    /**
     * The preview for a tab: memory first, then disk. Null when no
     * preview was captured yet — the caller shows favicon + title
     * instead, never a fake image.
     */
    fun preview(tabId: Int): Bitmap? {
        synchronized(memCache) {
            memCache.get(tabId)?.let { return it }
        }
        val file = previewFile(tabId)
        if (!file.exists()) return null
        return try {
            BitmapFactory.decodeFile(file.path)?.also { bitmap ->
                synchronized(memCache) {
                    memCache.put(tabId, bitmap)
                }
            }
        } catch (e: Exception) {
            FulgurisLog.w(e, "Failed to read tab preview for tab $tabId")
            null
        }
    }

    /** Drop a tab's preview (tab closed). */
    fun remove(tabId: Int) {
        synchronized(memCache) {
            memCache.remove(tabId)
        }
        scope.launch {
            previewFile(tabId).delete()
        }
    }

    /** Drop all previews. */
    fun clear() {
        synchronized(memCache) {
            memCache.evictAll()
        }
        scope.launch {
            previewDir.listFiles()?.forEach { it.delete() }
        }
    }

    companion object {
        /** Previews are downscaled to at most this width. */
        const val MAX_PREVIEW_WIDTH_PX = 480
    }
}
