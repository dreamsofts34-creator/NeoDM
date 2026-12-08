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
 * NEW for NeoDM (spec 019): this class replaces Fulguris's
 * `LightningDownloadListener` (a BroadcastReceiver around Android's
 * DownloadManager). It keeps Fulguris's mechanisms — the storage
 * permission gate below API 33, the close-empty-tab step, the
 * BlobHook-captured `download`-attribute filename, the pre-confirmed
 * blob shortcut, the MIME-from-extension detection, the extension-
 * mismatch "Download as" offer, the blob read-out via JS + base64
 * and the MediaStore save — but the DESTINATION changes:
 *  - a normal download is handed to the host as a
 *    [BrowserDownloadRequest]; the host shows the download-editor
 *    dialog and hands the confirmed download to NeoDM's engine
 *    (`addDownload`) with the WebView session's cookies / referer /
 *    user-agent. It is NOT enqueued in Android's DownloadManager.
 *  - a blob download is read out of the page by the core (the
 *    DownloadManager cannot resolve `blob:` URLs) and saved via
 *    MediaStore; the host is told via `onBlobDownloadSaved`.
 * There is NO BroadcastReceiver and NO
 * `DownloadManager.ACTION_DOWNLOAD_COMPLETE` registration, so the
 * receiver leak Fulguris's comment describes (1000-receiver limit)
 * is gone by construction. The streaming-viewer check (open A/V in
 * an external app instead of downloading) is deliberately NOT
 * carried over: it was never a NeoDM behaviour.
 */

package com.dreamsofts.neodm.fulguris.download

import android.Manifest
import android.content.ContentValues
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.text.format.Formatter
import android.view.View
import android.webkit.DownloadListener
import android.webkit.MimeTypeMap
import com.dreamsofts.neodm.fulguris.FulgurisHost
import com.dreamsofts.neodm.fulguris.R
import com.dreamsofts.neodm.fulguris.js.JsScripts
import com.dreamsofts.neodm.fulguris.utils.FulgurisLog
import com.dreamsofts.neodm.fulguris.utils.guessFileNameWithoutExtensionChange
import com.dreamsofts.neodm.fulguris.utils.hasExtensionMismatch
import com.dreamsofts.neodm.fulguris.view.WebPageTab
import java.io.IOException

class FulgurisDownloadListener(
    private val tab: WebPageTab,
    private val host: FulgurisHost
) : DownloadListener {

    private val context get() = tab.context

    override fun onDownloadStart(
        url: String, userAgent: String,
        contentDisposition: String, mimetype: String, contentLength: Long
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            // No permissions needed anymore from Android 13
            doDownloadStart(url, userAgent, contentDisposition, mimetype, contentLength)
        } else {
            host.requestAndroidPermissions(
                arrayOf(
                    Manifest.permission.READ_EXTERNAL_STORAGE,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE
                )
            ) { granted ->
                if (granted) {
                    doDownloadStart(url, userAgent, contentDisposition, mimetype, contentLength)
                } else {
                    host.showMessage(context.getString(R.string.download_permission_denied))
                }
            }
        }

        // Some download link spawn an empty tab, just close it then
        host.closeCurrentTabIfEmpty()
    }

    private fun doDownloadStart(
        url: String, userAgent: String,
        contentDisposition: String, mimetype: String, contentLength: Long
    ) {
        // Get original filename WITHOUT extension changes to check for mismatches
        var originalFileName = guessFileNameWithoutExtensionChange(url, contentDisposition, mimetype, null)

        // BlobHook.js may have already captured the real filename from the
        // HTML5 download attribute (on any anchor click, blob: or not) and
        // sent it to us via the JS bridge. The WebView's download listener
        // never receives the download attribute itself, so without this the
        // file would be saved under the URL's basename.
        val webView = tab.webView
        var capturedFilename: String? = null
        if (webView != null) {
            synchronized(webView.blobFilenames) {
                capturedFilename = webView.blobFilenames.remove(url)
            }
            if (capturedFilename != null) {
                originalFileName = capturedFilename
                FulgurisLog.d("Download: using captured download-attribute filename: %s", originalFileName)
            }
            if (url.startsWith("blob:")) {
                // If the user already confirmed this download via the early dialog
                // shown from BlobHook.js (onConfirmDownload), skip the duplicate dialog
                // and proceed directly to downloading the blob data.
                if (webView.blobDownloadPreConfirmed) {
                    webView.blobDownloadPreConfirmed = false
                    FulgurisLog.d("Blob download pre-confirmed, skipping dialog")
                    downloadBlobUrl(url, originalFileName, showPending = false)
                    return
                }
            }
        }

        // If server sends generic octet-stream, infer MIME type from file extension
        // Notably the case for Fulguris APK download from slions.net
        val mimeTypeDetectedFromExtension = mimetype == "application/octet-stream" || mimetype.isBlank()
        val fileType = when {
            mimeTypeDetectedFromExtension -> {
                val extension = originalFileName.substringAfterLast('.', "").lowercase()
                if (extension.isNotEmpty()) {
                    val detectedMimeType = MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension)
                    FulgurisLog.d("Server sent octet-stream for .$extension file, detected MIME type: $detectedMimeType")
                    detectedMimeType ?: mimetype.ifEmpty { context.getString(R.string.unknown_file_type) }
                } else {
                    mimetype.ifEmpty { context.getString(R.string.unknown_file_type) }
                }
            }
            mimetype.isNotEmpty() -> mimetype
            else -> context.getString(R.string.unknown_file_type)
        }

        FulgurisLog.d("Final MIME type for display: $fileType (original server MIME: $mimetype)")

        // Only check for extension mismatch if server provided a real MIME type (not octet-stream)
        // If we detected type from extension, don't offer "Download as" button since we already fixed it
        val (hasMismatch, correctedFilename) = if (!mimeTypeDetectedFromExtension) {
            hasExtensionMismatch(originalFileName, mimetype)
        } else {
            Pair(false, null)
        }

        FulgurisLog.d("Downloading: $originalFileName (mimetype: $mimetype, hasMismatch: $hasMismatch, correctedFilename: $correctedFilename)")

        // Hand the download to the host: it shows the download-editor
        // dialog and hands the confirmed download to NeoDM's engine with
        // the WebView session's cookies / referer / user-agent. For a
        // blob URL the host calls back into [confirmBlobDownload] after
        // its dialog instead of starting an engine download.
        host.onDownloadRequested(
            BrowserDownloadRequest(
                url = url,
                filename = originalFileName,
                mimeType = fileType,
                contentLength = contentLength,
                userAgent = userAgent,
                referer = tab.url,
                // Blob (and other non-HTTP) URLs carry no cookies; asking
                // the CookieManager about one is meaningless and can
                // throw on some WebView implementations.
                cookies = if (url.startsWith("http://") || url.startsWith("https://")) {
                    host.cookiesForTab(tab, url)
                } else {
                    null
                },
                isBlob = url.startsWith("blob:"),
                correctedFilename = if (hasMismatch) correctedFilename else null,
                // Spec 025 §9 (gap fix 2026-12-03, Gap 17): the raw
                // header travels with the request — the hand-off
                // carries it through the editor into the enqueue.
                contentDisposition = contentDisposition,
            )
        )
    }

    /**
     * Called by the host after the user confirms a blob download in
     * the download-editor dialog. Reads the blob out of the page and
     * saves it (see [downloadBlobUrl]).
     */
    fun confirmBlobDownload(request: BrowserDownloadRequest) {
        downloadBlobUrl(request.url, request.filename, showPending = true)
    }

    /**
     * Handle a blob: URL download by reading the blob data from the WebView via JavaScript
     * and writing the bytes directly to disk. The Android DownloadManager cannot resolve
     * blob: URLs since they are in-memory object URLs created by the page.
     */
    private fun downloadBlobUrl(blobUrl: String, filename: String, showPending: Boolean = true) {
        val webView = tab.webView ?: run {
            FulgurisLog.w("Cannot download blob: no WebView available")
            host.showMessage(context.getString(R.string.cannot_download))
            return
        }

        if (showPending) {
            host.showMessage(context.getString(R.string.download_pending) + ' ' + filename)
        }

        webView.onBlobDownload = { dataUrl, jsFilename ->
            // Prefer the filename captured from the HTML5 download attribute by BlobHook.js;
            // fall back to the filename derived from the URL shown in the download dialog.
            val finalFilename = jsFilename.ifBlank { filename }
            FulgurisLog.d("Blob download complete, saving as: %s (JS filename: '%s')", finalFilename, jsFilename)
            saveBlobDataUrl(dataUrl, finalFilename)
        }

        // Set the blob URL for the script to read, then evaluate the blob-reading JS
        val escapedUrl = blobUrl.replace("\\", "\\\\").replace("'", "\\'")
        webView.evaluateJavascript("window._fulgurisBlobUrl = '$escapedUrl';", null)
        webView.evaluateJavascript(JsScripts.blobDownload, null)
    }

    /**
     * Decode a base64 data URL received from [downloadBlobUrl] and write it to the download directory.
     *
     * Spec 021 A-17: the old code decoded the WHOLE base64 payload
     * into one byte array (`Base64.decode`) — a 200 MB blob held the
     * ~267 MB data-URL string AND a 200 MB byte array at once, an OOM
     * on a low-end phone. The bytes are now streamed: a
     * `java.util.Base64` decoder stream decodes the payload in 64 KB chunks straight
     * into the output stream, so the only whole-file allocation left
     * is the data-URL string the JS bridge delivers (the JS-side size
     * guard in `JsScripts.blobDownload` refuses blobs over
     * [MAX_BLOB_BYTES] before reading them; this function's guard is
     * the defence in depth for any path that bypasses it).
     */
    private fun saveBlobDataUrl(dataUrl: String, filename: String) {
        val saver = Thread {
            var uri: android.net.Uri? = null
            try {
                val mimeType = dataUrl.substringAfter("data:", "").substringBefore(";", "application/octet-stream")
                    .ifBlank { "application/octet-stream" }

                // Use MediaStore (minSdk is 29, so the Q+ path is the only one).
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, filename)
                    put(MediaStore.Downloads.MIME_TYPE, mimeType)
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val resolver = context.contentResolver
                uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: throw IOException("MediaStore insert returned null")
                val out = resolver.openOutputStream(uri)
                    ?: throw IOException("Could not open output stream for $uri")
                out.use { stream ->
                    when (val result = writeBlobDataUrl(dataUrl, stream) { percent ->
                        Handler(Looper.getMainLooper()).post {
                            // B-9: never throw into the main-thread
                            // dispatch from a host callback.
                            try {
                                host.onBlobDownloadProgress(percent, "Saving")
                            } catch (t: Throwable) {
                                FulgurisLog.e(t, "Blob save progress notification failed")
                            }
                        }
                    }) {
                        is BlobSaveResult.TooLarge -> {
                            // The guard tripped: drop the pending entry
                            // and tell the user why, instead of OOMing.
                            resolver.delete(uri, null, null)
                            notifyBlobSaveFailed(R.string.blob_too_large)
                            return@Thread
                        }
                        is BlobSaveResult.Saved -> {
                            FulgurisLog.d("Blob saved: %s (%d bytes)", filename, result.bytesWritten)
                        }
                    }
                }
                values.clear()
                values.put(MediaStore.Downloads.IS_PENDING, 0)
                resolver.update(uri, values, null, null)

                Handler(Looper.getMainLooper()).post {
                    // B-9: never throw into the main-thread dispatch
                    // from a host callback.
                    try {
                        host.onBlobDownloadSaved(filename, uri)
                    } catch (t: Throwable) {
                        FulgurisLog.e(t, "Blob save completion notification failed for %s", filename)
                    }
                }
            } catch (t: Throwable) {
                // B-9: Throwable, not Exception — an Error mid-save
                // (e.g. OOM while decoding) must still clean up and
                // fail visibly instead of dying silently.
                FulgurisLog.e(t, "Failed to save blob download as %s", filename)
                runCatching { uri?.let { context.contentResolver.delete(it, null, null) } }
                notifyBlobSaveFailed()
            }
        }
        // B-9: starting the saver thread itself can fail (e.g. OOM
        // under memory pressure) — that throw lands on the caller's
        // (main) thread, so it must surface as a failed download,
        // never a crash.
        try {
            saver.start()
        } catch (t: Throwable) {
            FulgurisLog.e(t, "Could not start blob save thread for %s", filename)
            notifyBlobSaveFailed()
        }
    }

    /**
     * B-9: report a failed blob save to the host on the main thread.
     * Never throws — a throwing host callback must not take the
     * caller down with it. The blob path has no engine download row
     * (it saves straight to MediaStore), so
     * [FulgurisHost.onBlobDownloadFailed] + the reason message IS the
     * failed-download surface. [messageRes] is resolved inside the
     * guard: a resource lookup must not throw out of the caller either.
     */
    private fun notifyBlobSaveFailed(messageRes: Int = R.string.problem_download) {
        Handler(Looper.getMainLooper()).post {
            try {
                host.onBlobDownloadFailed()
                host.showMessage(context.getString(messageRes))
            } catch (t: Throwable) {
                FulgurisLog.e(t, "Blob save failure notification failed")
            }
        }
    }

}

/**
 * The largest blob the in-memory base64 path will save (spec 021
 * A-17): a blob over 100 MB arrives from the JS bridge as one
 * ~133 MB+ data-URL string, and holding that plus the decode buffers
 * risks an OOM on a low-end phone. Larger blobs are refused with a
 * user-visible message (the JS side refuses them before reading).
 */
internal const val MAX_BLOB_BYTES: Long = 100L * 1024 * 1024

/**
 * The longest data-URL string the blob path will accept (B-9): the
 * base64 payload expands 3 bytes to 4 chars, plus the
 * "data:<mime>;base64," header (≤ 1 KiB of slack). A longer string
 * decodes to more than [MAX_BLOB_BYTES] — the bridge refuses it
 * before the saver ever sees it (defence in depth for the JS-side
 * guard in `JsScripts.blobDownload`); [writeBlobDataUrl]'s own
 * TooLarge check is the second layer.
 */
internal const val MAX_BLOB_DATA_URL_LENGTH: Long = MAX_BLOB_BYTES * 4 / 3 + 1024

/**
 * Native-side size guard (B-9): true when [dataUrl] is too long to
 * ever fit under [MAX_BLOB_BYTES]. Pure length check, so it runs
 * before any decode allocates.
 */
internal fun isBlobDataUrlOversize(
    dataUrl: String,
    maxDataUrlLength: Long = MAX_BLOB_DATA_URL_LENGTH,
): Boolean = dataUrl.length.toLong() > maxDataUrlLength

/** The outcome of [writeBlobDataUrl]. */
sealed interface BlobSaveResult {
    /** The bytes were streamed to [out] (count in [bytesWritten]). */
    data class Saved(val bytesWritten: Long) : BlobSaveResult

    /** The payload decodes to [estimatedBytes] — over the guard. Nothing was written. */
    data class TooLarge(val estimatedBytes: Long) : BlobSaveResult
}

/**
 * Streams a base64 data URL ("data:<mime>;base64,...") into [out]
 * without ever holding the decoded file in memory: a
 * `java.util.Base64` decoder stream decodes the payload in 64 KB
 * chunks (pure JVM, present on Android API 26+ — minSdk is 29 — so
 * this stays unit-testable on the JVM without Robolectric).
 * [onProgress] fires with the percent written (0–100, only when it
 * changes). Returns [BlobSaveResult.TooLarge] (nothing written) when
 * the payload decodes to more than [maxBytes].
 *
 * @throws IllegalArgumentException when the data URL has no base64 payload.
 */
internal fun writeBlobDataUrl(
    dataUrl: String,
    out: java.io.OutputStream,
    maxBytes: Long = MAX_BLOB_BYTES,
    onProgress: (Int) -> Unit = {},
): BlobSaveResult {
    val base64 = dataUrl.substringAfter(",", "")
    if (base64.isEmpty()) throw IllegalArgumentException("Empty base64 payload in data URL")
    // Decoded size: 3 bytes per 4 base64 chars, minus padding.
    val padding = base64.count { it == '=' }
    val estimatedBytes = base64.length * 3L / 4 - padding
    if (estimatedBytes > maxBytes) return BlobSaveResult.TooLarge(estimatedBytes)
    val input = java.util.Base64.getMimeDecoder().wrap(
        java.io.ByteArrayInputStream(base64.toByteArray(Charsets.US_ASCII)),
    )
    val buffer = ByteArray(64 * 1024)
    var written = 0L
    var lastPercent = -1
    input.use { stream ->
        while (true) {
            val read = stream.read(buffer)
            if (read <= 0) break
            out.write(buffer, 0, read)
            written += read
            if (estimatedBytes > 0) {
                val percent = (written * 100 / estimatedBytes).toInt().coerceIn(0, 100)
                if (percent != lastPercent) {
                    lastPercent = percent
                    onProgress(percent)
                }
            }
        }
    }
    if (lastPercent != 100) onProgress(100)
    return BlobSaveResult.Saved(written)
}
