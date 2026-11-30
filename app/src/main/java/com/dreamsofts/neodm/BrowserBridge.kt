package com.dreamsofts.neodm

import com.dreamsofts.neodm.browser.CaptureSink
import com.dreamsofts.neodm.data.SourceType
import com.dreamsofts.neodm.engine.DownloadEngine
import com.dreamsofts.neodm.engine.EnqueueRequest
import kotlinx.coroutines.withTimeout
import javax.inject.Inject

/**
 * The app-side browser→engine bridge (Phase 4.2, T031, contracts
 * §2.3): a browser capture assembled by `DownloadCapture` is enqueued
 * through the normal add-flow (`sourceType=BROWSER`) and passes the
 * probe with the browser-tracked referrer and the opaque `cookieRef`.
 *
 * This is also the [CaptureSink] implementation the browser UI (4.6)
 * passes to the engine when it creates it, so a capture is enqueued
 * exactly once: the `BrowserDownloadListener` observes the event for
 * UI display; the sink enqueues. The UI must never enqueue from the
 * listener itself — that would double-enqueue.
 *
 * Session cookies: [addWithCookies] forwards the request as assembled.
 * `cookieRef` stays null until the Phase 3.6 Keystore+Tink store
 * exists — a login-protected capture enqueues without a session and
 * the engine 403s honestly; the bridge never fabricates a reference
 * from a cookie value (see `DownloadCaptureTest`).
 *
 * Dead browser process: a wedged engine would hang the browser UI.
 * `withTimeout` (2 min — the probe's own retry budget bounds realistic
 * time) fails the handoff with a reason instead; a capture never
 * silently vanishes and never stalls the engine.
 */
class BrowserBridge @Inject constructor(
    private val engine: DownloadEngine,
) : CaptureSink {

    /**
     * Enqueues a browser capture. Requires `sourceType=BROWSER` —
     * a capture from anywhere else is a wiring bug, not a download.
     */
    suspend fun addWithCookies(request: EnqueueRequest): Long {
        require(request.sourceType == SourceType.BROWSER) {
            "BrowserBridge only handles browser captures (sourceType=BROWSER)"
        }
        return withTimeout(ADD_TIMEOUT_MS) { engine.enqueue(request) }
    }

    override suspend fun submit(request: EnqueueRequest) {
        addWithCookies(request)
    }

    companion object {
        /** The enqueue handoff timeout (the probe's own budget bounds realistic time). */
        const val ADD_TIMEOUT_MS: Long = 120_000L
    }
}
