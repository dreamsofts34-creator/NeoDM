package com.dreamsofts.neodm.neo

/**
 * One queued page JS dialog (spec 025 H, §15 — 2026-12-03 gap audit
 * C1). The old code held a single slot (`pendingJsResult`); a second
 * tab's alert while the first was showing clobbered the first, and
 * the first page's `JsResult` was never answered (its script hung).
 * The queue holds every request in arrival order; the host shows one
 * dialog at a time and, on answer, completes the head and shows the
 * next — the same shape as [PendingPermissionQueue] (P-3).
 */
data class PendingJsDialog(
    val kind: String,
    val url: String,
    val message: String,
    val defaultValue: String,
    val onResult: (String?) -> Unit,
)

/**
 * One queued ask-before-open-new-tab request (spec 025 H, §15 —
 * 2026-12-03 gap audit C2). The old code held a single slot
 * (`pendingAskOpenTab`, a bare `Message`); a second `window.open`
 * while the first confirm was showing overwrote the first transport,
 * and the first tab never opened. The queue holds the transport +
 * the domain each confirm is about, in arrival order.
 */
data class PendingAskOpenTab(
    val resultMsg: android.os.Message,
    val domain: String,
)

/**
 * One queued blocked pop-up (spec 025, Gap 13 / re-audit R-3,
 * 2026-12-03). The old code held a single slot
 * (`pendingBlockedPopup`); a second blocked pop-up overwrote the
 * first's held `Message`, and the first tab could never open. The
 * queue holds the transport + the domain + the notice URL, in
 * arrival order; the notice shows the head (with a count of the
 * rest) and acting on / dismissing it surfaces the next.
 */
data class PendingBlockedPopup(
    val resultMsg: android.os.Message,
    val domain: String,
    val popupUrl: String?,
)

/**
 * FIFO queue of pending prompts of one kind — the host's single
 * pending-request store per kind. Mirrors [PendingPermissionQueue]:
 * [enqueue] returns true when the request became the head (the
 * caller shows its dialog then); a non-head request waits its turn
 * and its dialog is shown when the head is completed.
 */
class PendingPromptQueue<T> {
    private val queue = ArrayDeque<T>()

    val size: Int get() = queue.size
    val isEmpty: Boolean get() = queue.isEmpty()

    /** Enqueues [item]. Returns true when it became the head (the queue was empty). */
    fun enqueue(item: T): Boolean {
        val wasEmpty = queue.isEmpty()
        queue += item
        return wasEmpty
    }

    /** The request whose dialog is showing (null = none pending). */
    fun head(): T? = queue.firstOrNull()

    /** Removes and returns the head (null = none pending). */
    fun completeHead(): T? = queue.removeFirstOrNull()
}
