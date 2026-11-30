package com.dreamsofts.neodm.browser

import com.dreamsofts.neodm.engine.EnqueueRequest

/**
 * The browser→engine handoff sink (Phase 4.2, contracts §2.3): a
 * browser capture assembled by [DownloadCapture] is submitted here and
 * passes through the normal add-flow with `sourceType=BROWSER`.
 * Nothing starts silently. The app-side implementation is
 * `BrowserBridge` (`:app`), which enqueues through
 * [com.dreamsofts.neodm.engine.DownloadEngine.enqueue]; the browser
 * module never calls the engine directly.
 */
fun interface CaptureSink {
    suspend fun submit(request: EnqueueRequest)
}
