/*
 * The contents of this file are subject to the Common Public Attribution License Version 1.0.
 * (the "License"); you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at:
 * https://github.com/Slion/Fulguris/blob/main/LICENSE.CPAL-1.0.
 * The License is based on the Mozilla Public License Version 1.1, but Sections 14 and 15 have been
 * added to cover use of software over a computer network and provide for limited attribution for
 * the Original Developer. In addition, Exhibit A has been modified to be consistent with Exhibit B.
 *
 * Software distributed under the License is distributed on an "AS IS" basis, WITHOUT WARRANTY OF
 * ANY KIND, either express or implied. See the License for the specific language governing rights
 * and limitations under the License.
 *
 * The Original Code is Fulguris.
 *
 * The Original Developer is the Initial Developer.
 * The Initial Developer of the Original Code is Stéphane Lenclud.
 *
 * All portions of the code written by Stéphane Lenclud are Copyright © 2020 Stéphane Lenclud.
 * All Rights Reserved.
 *
 * Forked from Fulguris into NeoDM (spec 019): re-packaged to
 * com.dreamsofts.neodm.fulguris.view. Adaptations:
 * - A plain `WebViewEx(context)` constructor: the tab builds the
 *   WebView programmatically instead of inflating `R.layout.webview`
 *   (the fork has no layouts; the layout only existed to set the
 *   scrollbar colour, which the tab now sets in code).
 * - The blob-download progress / confirm dialog no longer cast the
 *   context to `WebBrowserActivity`, show a Material dialog, or
 *   decide the snackbar gravity from `configPrefs.toolbarsBottom`:
 *   they go through the host (`FulgurisHost.onBlobDownloadProgress`,
 *   `showBlobDownloadConfirm`, `showMessage`). The host owns the UI.
 * - `getDefaultVideoPoster` returns null (the WebView's own default
 *   poster) instead of loading `ic_filmstrip`; `getVideoLoadingProgressView`
 *   returns a programmatic ProgressBar instead of inflating a layout.
 * - Everything else is unchanged: nested-scroll + blob JS bridges,
 *   `blobFilenames` capture map, `blobDownloadPreConfirmed` flag,
 *   print, destruction protocol, loadUrl logging.
 */

package com.dreamsofts.neodm.fulguris.view

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintJob
import android.print.PrintManager
import android.text.format.Formatter
import android.util.AttributeSet
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.webkit.JavascriptInterface
import android.webkit.MimeTypeMap
import android.webkit.WebView
import android.widget.ProgressBar
import com.dreamsofts.neodm.fulguris.R
import com.dreamsofts.neodm.fulguris.download.isBlobDataUrlOversize
import com.dreamsofts.neodm.fulguris.extensions.ihs
import com.dreamsofts.neodm.fulguris.utils.FulgurisLog

/**
 * Specialising WebView could be useful at some point.
 * We may want to get rid of [WebPageTab].
 *
 * We used that to try debug our issue with ALT + TAB scrolling back to the top of the page.
 * We could not figure out that issue though.
 */
class WebViewEx : WebView {
    /** Programmatic construction (the tab builds its WebView in code). */
    constructor(context: Context) : super(context) {
        initNestedScrollDetection()
    }

    constructor(context: Context, attrs: AttributeSet?) : super(context, attrs) {
        initNestedScrollDetection()
    }

    constructor(context: Context, attrs: AttributeSet?, defStyleAttr: Int) : super(context, attrs, defStyleAttr) {
        initNestedScrollDetection()
    }

    //
    lateinit var proxy: WebPageTab

    /**
     * True when the current touch gesture started on a nested CSS scrollable element
     * (e.g. a div with overflow:auto/scroll whose content overflows).
     * Set from JavaScript via [NestedScrollBridge] on `touchstart`, reset on `touchend`/`touchcancel`.
     * Read from [PullRefreshLayout.canChildScrollUp] on the UI thread.
     */
    @Volatile
    var isTouchOnNestedScrollable: Boolean = false

    @SuppressLint("JavascriptInterface")
    private fun initNestedScrollDetection() {
        addJavascriptInterface(NestedScrollBridge(), NESTED_SCROLL_JS_INTERFACE)
        addJavascriptInterface(BlobDownloadBridge(), BLOB_JS_INTERFACE)
    }

    /**
     * Set this callback before calling evaluateJavascript with the blob-reading script.
     * It will be invoked on the main thread with the data URL ("data:<mime>;base64,...")
     * and the filename captured from the HTML5 download attribute (may be empty).
     */
    var onBlobDownload: ((dataUrl: String, filename: String) -> Unit)? = null

    /**
     * Map of URL → filename, populated by [BlobDownloadBridge.onFilename]
     * when BlobHook.js intercepts an anchor click whose `download` attribute
     * names the file (blob: and ordinary URLs alike — the WebView's download
     * listener never receives the attribute itself). Consumed (removed) by
     * [com.dreamsofts.neodm.fulguris.download.FulgurisDownloadListener] when the matching download starts, so the
     * dialog and the saved file use the attribute's name.
     */
    val blobFilenames: MutableMap<String, String> = mutableMapOf()

    /**
     * Set to true when the user confirmed a blob download via the early dialog shown
     * from [BlobDownloadBridge.onConfirmDownload]. [com.dreamsofts.neodm.fulguris.download.FulgurisDownloadListener] checks
     * this to skip showing a duplicate dialog when onDownloadStart fires.
     */
    @Volatile
    var blobDownloadPreConfirmed: Boolean = false

    /**
     * JavaScript interface that lets injected page scripts tell us whether the current
     * touch gesture started on a nested scrollable CSS element.
     */
    inner class NestedScrollBridge {
        @JavascriptInterface
        fun setNestedScrollable(value: Boolean) {
            isTouchOnNestedScrollable = value
        }
    }

    /**
     * JavaScript interface for receiving blob data URLs produced by the blob-download script.
     */
    inner class BlobDownloadBridge {
        @JavascriptInterface
        fun onData(dataUrl: String, filename: String) {
            val cb = onBlobDownload ?: return
            onBlobDownload = null
            Handler(Looper.getMainLooper()).post {
                try {
                    // B-9: native-side size guard (defence in depth for
                    // the JS-side 100 MB guard) — a data URL over the
                    // limit is refused with a logged failure, never
                    // handed to the saver.
                    if (isBlobDataUrlOversize(dataUrl)) {
                        FulgurisLog.w(
                            "Blob download refused: data URL too large (%d chars)",
                            dataUrl.length,
                        )
                        notifyBlobDownloadFailed(R.string.blob_too_large)
                        return@post
                    }
                    cb(dataUrl, filename)
                } catch (t: Throwable) {
                    // B-9: never throw into the WebView main-thread
                    // dispatch — an uncaught throw here kills the app
                    // (same class as the ArrayBuffer crash, 2026-12-05).
                    // Log and fail visibly instead.
                    FulgurisLog.e(t, "Blob download callback failed")
                    notifyBlobDownloadFailed(R.string.problem_download)
                }
            }
        }

        @JavascriptInterface
        fun onError(message: String) {
            onBlobDownload = null
            FulgurisLog.w("Blob download JS error: %s", message)
        }

        /**
         * The blob is over the 100 MB guard (spec 021 A-17) — the JS
         * refused to read it, so nothing was allocated on either side.
         * The user gets the reason, not silence.
         */
        @JavascriptInterface
        fun onTooLarge() {
            onBlobDownload = null
            Handler(Looper.getMainLooper()).post {
                // B-9: same never-throw guard as onData — the host
                // calls below run on the main thread with no other
                // catch above them.
                notifyBlobDownloadFailed(R.string.blob_too_large)
            }
        }

        /**
         * B-9: report a failed blob download to the host. Never throws
         * — a throwing host callback must not take the main thread
         * down with it. Only runs when the tab proxy is attached.
         * [messageRes] is resolved inside the guard: a resource
         * lookup must not throw out of the caller either.
         */
        private fun notifyBlobDownloadFailed(messageRes: Int) {
            try {
                if (::proxy.isInitialized) {
                    proxy.host.onBlobDownloadFailed()
                    proxy.host.showMessage(context.getString(messageRes))
                }
            } catch (t: Throwable) {
                FulgurisLog.e(t, "Blob download failure notification failed")
            }
        }

        /**
         * Called by BlobHook.js when it intercepts a click on an anchor with a
         * download attribute (blob: or ordinary URLs). This fires BEFORE
         * onDownloadStart, allowing the download dialog to show the correct
         * filename (the WebView's download listener never receives the
         * download attribute).
         */
        @JavascriptInterface
        fun onFilename(blobUrl: String, filename: String) {
            synchronized(blobFilenames) {
                // Entries are consumed by FulgurisDownloadListener when the
                // download starts; cap the map so a page that fires many
                // anchor clicks without downloads can't grow it unbounded.
                if (blobFilenames.size > 64) blobFilenames.clear()
                blobFilenames[blobUrl] = filename
            }
        }

        /**
         * Called by BlobHook.js when a large Response.blob() download is in progress.
         * Reports progress (loaded/total bytes) so the browser can show a progress bar.
         */
        @JavascriptInterface
        fun onProgress(loaded: Long, total: Long) {
            val percent = if (total > 0) (loaded * 100 / total).toInt().coerceIn(0, 100) else 0
            Handler(Looper.getMainLooper()).post {
                // B-9: same never-throw guard as onData — a throwing
                // host progress callback must not kill the main thread.
                try {
                    if (::proxy.isInitialized) {
                        proxy.host.onBlobDownloadProgress(percent)
                    }
                } catch (t: Throwable) {
                    FulgurisLog.e(t, "Blob download progress notification failed")
                }
            }
        }

        /**
         * Called by BlobHook.js when a Response with Content-Disposition: attachment
         * is about to be read as a blob. Asks the host to confirm the download
         * BEFORE the body is fetched, so the user can decide immediately.
         *
         * @param callbackId  JS callback identifier (window[callbackId](true/false))
         * @param filename    filename extracted from headers or URL
         * @param totalBytes  body size as a string (to avoid JS number issues)
         * @param contentType MIME type from the response
         */
        @JavascriptInterface
        fun onConfirmDownload(callbackId: String, filename: String, totalBytes: String, contentType: String) {
            // Validate callbackId to prevent JS injection
            if (!callbackId.matches(Regex("^_bc\\d+$"))) return

            val size = totalBytes.toLongOrNull() ?: 0L
            val sizeStr = if (size > 0) Formatter.formatFileSize(context, size)
                else context.getString(R.string.unknown_file_size)
            val displayName = filename.ifBlank { "download" }

            // Detect file type for display
            val ext = displayName.substringAfterLast('.', "").lowercase()
            val fileType = if (contentType.isNotBlank() && contentType != "application/octet-stream") {
                contentType
            } else if (ext.isNotEmpty()) {
                MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: contentType.ifBlank { context.getString(R.string.unknown_file_type) }
            } else {
                contentType.ifBlank { context.getString(R.string.unknown_file_type) }
            }

            Handler(Looper.getMainLooper()).post {
                if (!::proxy.isInitialized) {
                    evaluateJavascript("window['$callbackId'](false)", null)
                    return@post
                }
                proxy.host.showBlobDownloadConfirm(displayName, fileType, sizeStr) { confirmed ->
                    // The host may call back from any thread; WebView calls
                    // must run on the main thread.
                    Handler(Looper.getMainLooper()).post {
                        if (confirmed) {
                            blobDownloadPreConfirmed = true
                            // Show pending state immediately, before the body is fetched
                            proxy.host.showMessage(context.getString(R.string.download_pending) + ' ' + displayName)
                            evaluateJavascript("window['$callbackId'](true)", null)
                        } else {
                            evaluateJavascript("window['$callbackId'](false)", null)
                        }
                    }
                }
            }
        }
    }

    companion object {
        const val NESTED_SCROLL_JS_INTERFACE = "_fulgurisScroll"
        const val BLOB_JS_INTERFACE = "_fulgurisBlobDownload"
    }

    override fun dispatchKeyEvent(event: KeyEvent?): Boolean {

        /*
        if (event?.keyCode == KeyEvent.KEYCODE_TAB) {
            Log.v("WebViewEx","Tab: " + event.action.toString())
        }
        */

        return super.dispatchKeyEvent(event)
    }

    /**
     * Start a print job, thus notably enabling saving a web page as PDF.
     */
    fun print() : PrintJob {
        val printManager: PrintManager = context.getSystemService(Context.PRINT_SERVICE) as PrintManager
        val printAdapter: PrintDocumentAdapter = createPrintDocumentAdapter(title as String)
        val jobName = title as String
        val builder: PrintAttributes.Builder = PrintAttributes.Builder()
        builder.setMediaSize(PrintAttributes.MediaSize.ISO_A4)
        return printManager.print(jobName, printAdapter, builder.build())
    }

    /**
     * E2E run 2 (F08): whether this view has been destroyed.
     * [WebView] exposes no destroyed state, yet every call on a
     * destroyed view (loadUrl, getUrl, …) is silently dropped by
     * Chromium with a `cr_AwContents` warning — the tab must be
     * able to tell a dead view from a live one and rebuild it
     * instead of loading into it. Set by [destroy] (every destroy
     * path funnels through it, including [destruction]).
     */
    @Volatile
    var isDestroyedView: Boolean = false
        private set

    /**
     * Marks the view destroyed before the platform destroy runs —
     * the flag must be set even if the platform call throws, so a
     * half-destroyed view is never mistaken for a live one.
     */
    override fun destroy() {
        isDestroyedView = true
        super.destroy()
    }

    /**
     * The destruction protocol (stop, pause, clear, detach, then
     * [destroy] — which marks [isDestroyedView], E2E run 2 F08).
     */
    private fun destruction() {
        FulgurisLog.d("destruction")
        stopLoading()
        onPause()
        clearHistory()
        visibility = View.GONE
        removeAllViews()
        destroyDrawingCache()
        destroy()
    }

    /**
     * Tell if this object should be destroyed.
     */
    private var iNeedDestruction = false

    /**
     * Does just that.
     */
    fun destroyIfNeeded() {
        FulgurisLog.d("destroyIfNeeded: $iNeedDestruction")
        if (iNeedDestruction) {
            destruction()
        }
    }

    /**
     * Destroy self if no parent else mark this as needing destruction.
     * This is was needed to accommodate for WebView animation.
     */
    fun autoDestruction() {
        FulgurisLog.d("autoDestruction: $parent")
        if (parent!=null) {
            // There is probably still an animation running
            iNeedDestruction = true
        } else {
            destruction()
        }
    }

    /**
     *
     */
    override fun onGenericMotionEvent(event: MotionEvent?): Boolean {
        //FulgurisLog.d("onGenericMotionEvent $event")
        return super.onGenericMotionEvent(event)
    }

    /**
     *
     */
    override fun onTouchEvent(event: MotionEvent?): Boolean {
        //FulgurisLog.d("onTouchEvent $event")
        return super.onTouchEvent(event)
    }

    /**
     *
     */
    override fun dispatchGenericMotionEvent(event: MotionEvent?): Boolean {
        //FulgurisLog.d("dispatchGenericMotionEvent $event")
        return super.dispatchGenericMotionEvent(event)
    }

    /**
     *
     */
    override fun dispatchTouchEvent(event: MotionEvent?): Boolean {
        //FulgurisLog.d("dispatchTouchEvent $event")
        return super.dispatchTouchEvent(event)
    }

    /**
     * Overrides [WebView.loadUrl(String)].
     *
     * E2E run 2 (F08): a load into a destroyed view is silently
     * dropped by Chromium — log it as an error and return instead
     * of calling through (the tab rebuilds a dead view before
     * loading, see [WebPageTab.loadUrl]; this guard is the last
     * line so no other caller can load into a dead view quietly).
     */
    override fun loadUrl(url: String) {
        if (isDestroyedView) {
            FulgurisLog.e("$ihs : loadUrl refused: WebView is destroyed, dropping $url")
            return
        }
        FulgurisLog.i("$ihs : loadUrl: $url")
        super.loadUrl(url)
    }

    /**
     * Overrides [WebView.loadUrl(String, Map)].
     */
    override fun loadUrl(url: String, additionalHttpHeaders: MutableMap<String, String>) {
        if (isDestroyedView) {
            FulgurisLog.e("$ihs : loadUrl refused: WebView is destroyed, dropping $url")
            return
        }
        FulgurisLog.i("$ihs : loadUrl: $url (${additionalHttpHeaders.size} headers)")
        super.loadUrl(url, additionalHttpHeaders)
    }

}
