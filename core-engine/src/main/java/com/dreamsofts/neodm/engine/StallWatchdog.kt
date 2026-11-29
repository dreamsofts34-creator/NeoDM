package com.dreamsofts.neodm.engine

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Stall watchdog (T047, FR-033, research Decision 9).
 * No bytes received for more than [thresholdMs] (default 20 s) on an open
 * connection → the connection is dropped and the unfinished work is
 * re-queued from its offset. A slow-but-moving connection (harness `slow`,
 * 256 KiB/s) never trips it, because bytes keep arriving.
 *
 * The download client runs with `readTimeout = 0` — OkHttp's default 10 s
 * read timeout would fire *before* this 20 s rule and misclassify stalls
 * as timeouts — so the watchdog, not the socket timeout, owns stalling.
 */
class StallWatchdog(
    private val thresholdMs: Long = DEFAULT_THRESHOLD_MS,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    companion object {
        const val DEFAULT_THRESHOLD_MS = 20_000L
    }

    /** Pure check, unit-testable with a fake clock: stalled when silence exceeds the threshold. */
    fun isStalled(lastByteAtMs: Long): Boolean =
        clockMs() - lastByteAtMs > thresholdMs

    /**
     * Ticker: polls [lastByteAtMs] about once a second and calls [onStall]
     * once when the connection goes silent. The caller drops the
     * connection in [onStall] (typically `call.cancel()`); the read loop
     * then surfaces the stall as a retryable failure and re-queues from
     * the durable offset (one retry attempt).
     */
    fun watch(
        scope: CoroutineScope,
        lastByteAtMs: () -> Long,
        onStall: () -> Unit,
    ): Job = scope.launch {
        while (isActive) {
            delay(1_000)
            if (isStalled(lastByteAtMs())) {
                onStall()
                break
            }
        }
    }
}
