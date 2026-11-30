package com.dreamsofts.neodm.browser

import com.dreamsofts.neodm.data.SourceType
import com.dreamsofts.neodm.engine.EnqueueRequest
import java.net.URLDecoder
import java.util.Base64

/**
 * `blob:` / `data:` handling + POST-form detection (Phase 4.2,
 * FR-413/FR-414, contracts §2.4–§2.5).
 *
 * Pure Kotlin — no WebView, no JS in the classifier — so the
 * classification is JVM unit-testable (`BlobDownloadTest`). The
 * classification is the gate-verifiable behaviour; WebView behaviour
 * (the JS bridge reading a blob) is proven on-device only (Phase 8.2).
 *
 * Honest limit, recorded here (not hidden): the engine cannot fetch
 * `blob:` / `data:` URLs — `transportForScheme` rejects every scheme
 * except http/https/ftp/ftps. So extracted bytes do NOT go through
 * `enqueue`: [BlobDownload.handle] returns the bytes to the caller and
 * the 4.6 browser UI saves them (no download row is created by this
 * lane, and no fake row is ever written). A future engine "add bytes"
 * seam would turn `BytesReady` into an enqueue; until then the gap is
 * named here and in `logs/phase3-dependency.md`.
 */
object BlobDownloadClassifier {

    fun classify(url: String, method: String, contentType: String?): BlobOutcome {
        if (method.equals("POST", ignoreCase = true)) return BlobOutcome.PostForm
        return when {
            url.lowercase().startsWith("blob:") -> BlobOutcome.Extractable
            url.lowercase().startsWith("data:") -> classifyDataUrl(url)
            else -> BlobOutcome.NotBlob
        }
    }

    private fun classifyDataUrl(url: String): BlobOutcome {
        val comma = url.indexOf(',')
        if (comma < 0) return BlobOutcome.NotExtractable("Malformed data: URL — no data section.")
        val header = url.substring(5, comma)
        val mediaType = header.substringBefore(';').ifBlank { "text/plain" }.lowercase()
        if (mediaType == "text/html") {
            return BlobOutcome.NotExtractable("A data: page is not a downloadable file.")
        }
        return BlobOutcome.Extractable
    }
}

/** The classification of one URL for blob/data/POST handling. */
sealed interface BlobOutcome {
    /** The bytes can be obtained: `blob:` via the JS bridge (the page must cooperate), `data:` by decoding the URL itself. */
    data object Extractable : BlobOutcome

    /** The URL cannot yield bytes (the reason is user-visible). */
    data class NotExtractable(val reason: String) : BlobOutcome

    /** A POST-form download: the engine will GET and may 403 / fetch wrong bytes — warn + confirm first. */
    data object PostForm : BlobOutcome

    /** Not a blob/data/POST case at all — the normal handoff applies. */
    data object NotBlob : BlobOutcome
}

/** The result of handling one blob/data/POST download. */
sealed interface BlobHandleResult {
    /**
     * Bytes were extracted. The caller (4.6 browser UI) saves them —
     * no engine row exists for blob/data bytes (see the file header).
     * `bytes` is a `ByteArray`, so equality is by reference; compare
     * contents with `contentEquals`.
     */
    data class BytesReady(val bytes: ByteArray, val fileName: String?, val mimeType: String?) : BlobHandleResult

    /** Not extractable: clear "not supported" UI + reason, no download row. */
    data class NotSupported(val reason: String) : BlobHandleResult

    /** POST-form: the user confirms before the engine GETs the URL. */
    data class NeedsConfirmation(val reason: String, val request: EnqueueRequest) : BlobHandleResult

    /** Not a blob/data/POST case — the normal handoff applies. */
    data object NotBlob : BlobHandleResult
}

/**
 * Handles one `blob:` / `data:` / POST-form download.
 *
 * [extractBytes] is the JS-bridge reader for `blob:` URLs: it returns
 * the bytes when the page cooperates, null when it does not. `data:`
 * URLs are decoded directly (the bytes are in the URL) and never touch
 * the bridge.
 */
class BlobDownload(
    private val extractBytes: suspend (url: String) -> ByteArray?,
) {
    suspend fun handle(
        url: String,
        method: String,
        contentType: String?,
        fileName: String?,
    ): BlobHandleResult {
        return when (val outcome = BlobDownloadClassifier.classify(url, method, contentType)) {
            BlobOutcome.Extractable -> {
                val bytes = if (url.lowercase().startsWith("data:")) {
                    decodeDataUrl(url)
                } else {
                    extractBytes(url)
                } ?: return BlobHandleResult.NotSupported(
                    "This page does not allow the file to be read.",
                )
                BlobHandleResult.BytesReady(bytes, fileName, contentType)
            }
            is BlobOutcome.NotExtractable -> BlobHandleResult.NotSupported(outcome.reason)
            BlobOutcome.PostForm -> BlobHandleResult.NeedsConfirmation(
                reason = "This download came from a form. NeoDM will request the file again " +
                    "and it may fail or fetch the wrong file.",
                request = EnqueueRequest(url = url, sourceType = SourceType.BROWSER),
            )
            BlobOutcome.NotBlob -> BlobHandleResult.NotBlob
        }
    }

    /** Decodes a `data:` URL's bytes (base64 or percent-encoded). Null when malformed. */
    private fun decodeDataUrl(url: String): ByteArray? {
        val comma = url.indexOf(',')
        if (comma < 0) return null
        val header = url.substring(5, comma)
        val data = url.substring(comma + 1)
        return try {
            if (header.contains(";base64", ignoreCase = true)) {
                Base64.getDecoder().decode(data)
            } else {
                URLDecoder.decode(data, "UTF-8").toByteArray(Charsets.UTF_8)
            }
        } catch (_: Exception) {
            null
        }
    }
}
