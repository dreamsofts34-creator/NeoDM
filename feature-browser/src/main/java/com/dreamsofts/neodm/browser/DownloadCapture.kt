package com.dreamsofts.neodm.browser

import com.dreamsofts.neodm.data.SourceType
import com.dreamsofts.neodm.engine.EnqueueRequest
import com.dreamsofts.neodm.runtime.CredentialRef
import java.net.URLDecoder

/**
 * `DownloadListener` capture (Phase 4.2, FR-409/FR-410, contracts
 * §2.1–§2.2): turns a `DownloadListener.onDownloadStart` event into an
 * [EnqueueRequest] for the normal add-flow (`sourceType=BROWSER`).
 *
 * Pure assembly — no WebView, no Android imports — so the handoff is
 * JVM unit-testable (`DownloadCaptureTest`). The engine's probe
 * re-derives MIME and length; this function carries them only as the
 * full capture tuple (the request type has no MIME/length field).
 *
 * Cookies: the handoff carries an opaque [CredentialRef] — never a
 * cookie VALUE. The value is never in the request, the row, a log, or
 * an IPC extra (enforced by the grep-backed test in
 * `DownloadCaptureTest`). Production cookie resolution rides the
 * `CredentialStore` (Phase 3.6 Keystore+Tink store): the store writer
 * reads the cookies through `BrowserEngine.cookiesFor` and the capture
 * carries only the reference it returns. Until 3.6 lands, `cookieRef`
 * is null and a login-protected capture enqueues without a session
 * (the engine 403s — the honest behaviour, not a silent fake).
 */
object DownloadCapture {

    /**
     * Assembles a capture into an [EnqueueRequest]. [referrer] is the
     * browser-tracked referrer (the tab's URL at download time);
     * [cookieRef] is the opaque reference from the credential store
     * (null until Phase 3.6). [contentLength]/[mimeType] are carried
     * for the caller (display/probe context) — the request type has no
     * field for them.
     */
    fun assembleCapture(
        url: String,
        userAgent: String?,
        contentDisposition: String?,
        mimeType: String?,
        contentLength: Long,
        referrer: String?,
        cookieRef: CredentialRef?,
    ): EnqueueRequest {
        // mimeType / contentLength are the full capture tuple (the
        // caller passes them for display/probe context); the request
        // type has no field for them — the engine probe re-derives both.
        // The Content-Disposition DOES travel (gap fix 2026-12-03,
        // Gap 17): the engine uses its filename when there is no
        // override and the probe yields no filename.
        return EnqueueRequest(
            url = url,
            fileNameOverride = fileNameFromDisposition(contentDisposition),
            userAgent = userAgent,
            referrer = referrer,
            cookieRef = cookieRef,
            contentDisposition = contentDisposition,
            sourceType = SourceType.BROWSER,
        )
    }

    /**
     * The file name from a `Content-Disposition` header. Prefers the
     * RFC 5987 extended form (`filename*=UTF-8''%...`), then a quoted
     * `filename="..."`, then a bare `filename=...` token. Null when
     * absent or unparseable (the engine then derives a name from the
     * URL). Percent-decoding is UTF-8; a malformed encoding yields
     * null, never a crash.
     */
    fun fileNameFromDisposition(disposition: String?): String? {
        if (disposition.isNullOrBlank()) return null
        val extended = Regex("""filename\*\s*=\s*([^;]+)""").find(disposition)
            ?.groupValues?.getOrNull(1)?.trim()
        if (extended != null) {
            val encoded = extended.substringAfter("''", extended)
            return try {
                URLDecoder.decode(encoded, "UTF-8")
            } catch (_: Exception) {
                null
            }?.takeIf { it.isNotBlank() }
        }
        val quoted = Regex("""filename\s*=\s*"([^"]*)"""").find(disposition)
            ?.groupValues?.getOrNull(1)
        if (quoted != null) return quoted.takeIf { it.isNotBlank() }
        val bare = Regex("""filename\s*=\s*([^;\s]+)""").find(disposition)
            ?.groupValues?.getOrNull(1)
        return bare?.takeIf { it.isNotBlank() }
    }
}
