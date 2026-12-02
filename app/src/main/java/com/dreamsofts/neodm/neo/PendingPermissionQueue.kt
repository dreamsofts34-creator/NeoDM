package com.dreamsofts.neodm.neo

import com.dreamsofts.neodm.browser.SitePermission

/**
 * One queued site-permission request (spec 025 H, P-3 — spec 022
 * deferred). The old code held a single slot per kind
 * (`pendingWebRtcOrigin` / `pendingGeolocationOrigin`); two
 * simultaneous requests clobbered each other and the second
 * callback was never answered. The queue holds every request in
 * arrival order; the host shows one dialog at a time and, on answer
 * or dismiss, completes the head and shows the next.
 *
 * The callbacks are the WebView's own — answering them is what
 * unblocks the page, so a request is completed exactly once: the
 * head is removed when the user answers (or dismisses, which the
 * dialog routes to NeverAllow = deny).
 */
sealed interface PendingPermissionRequest {
    val origin: String

    /** A camera/microphone request (WebView `onPermissionRequest`). */
    data class WebRtc(
        override val origin: String,
        val permissions: List<SitePermission>,
        val onDecision: (granted: Boolean) -> Unit,
    ) : PendingPermissionRequest

    /** A location request (WebView geolocation callback). */
    data class Geolocation(
        override val origin: String,
        val onResult: (granted: Boolean, remember: Boolean) -> Unit,
    ) : PendingPermissionRequest
}

/** FIFO queue of [PendingPermissionRequest]s — the host's single pending-request store. */
class PendingPermissionQueue {
    private val queue = ArrayDeque<PendingPermissionRequest>()

    val size: Int get() = queue.size
    val isEmpty: Boolean get() = queue.isEmpty()

    /**
     * Enqueues [request]. Returns true when it became the head (the
     * queue was empty) — the caller shows its dialog then; a
     * non-head request waits its turn and its dialog is shown when
     * the head is completed.
     */
    fun enqueue(request: PendingPermissionRequest): Boolean {
        val wasEmpty = queue.isEmpty()
        queue += request
        return wasEmpty
    }

    /** The request whose dialog is showing (null = none pending). */
    fun head(): PendingPermissionRequest? = queue.firstOrNull()

    /** Removes and returns the head (null = none pending). */
    fun completeHead(): PendingPermissionRequest? = queue.removeFirstOrNull()

    /**
     * Denies every queued request (browser teardown) — each
     * callback fires with its deny value, so no page is left
     * hanging on an unanswered request.
     */
    fun denyAll() {
        while (true) {
            when (val request = queue.removeFirstOrNull()) {
                null -> return
                is PendingPermissionRequest.WebRtc -> request.onDecision(false)
                is PendingPermissionRequest.Geolocation -> request.onResult(false, false)
            }
        }
    }
}
