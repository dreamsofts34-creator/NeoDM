package com.dreamsofts.neodm.downloads

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/**
 * Batch probe coordinator (Phase 3.8, FR-3.8-01/02/03, contracts §8.1,
 * T058/T059).
 *
 * Probes a pasted/imported link list, at most [MAX_CONCURRENT] probes
 * at a time (contract §8.1). A probe failure is a result with a
 * reason, never an exception out of [probeAll] — one bad link never
 * blocks the batch. Results come back in input order. Progress is
 * reported after every probe, so the list can update live while the
 * batch is still probing.
 *
 * The probe itself is an injected function: the 3.1 probe-then-add
 * path (lane A/B) plugs in here when it lands — this coordinator never
 * re-implements probing.
 */
data class BatchProbeResult(
    val url: String,
    val success: Boolean,
    val fileName: String? = null,
    val sizeBytes: Long? = null,
    /** Human-readable reason when [success] is false. */
    val reason: String? = null,
)

class BatchProber(
    private val probe: suspend (String) -> BatchProbeResult,
    private val maxConcurrent: Int = MAX_CONCURRENT,
) {
    suspend fun probeAll(
        urls: List<String>,
        onProgress: (probed: Int, total: Int) -> Unit = { _, _ -> },
    ): List<BatchProbeResult> = coroutineScope {
        val semaphore = Semaphore(maxConcurrent)
        val probed = AtomicInteger(0)
        urls.map { url ->
            async {
                val result = try {
                    semaphore.withPermit { probe(url) }
                } catch (e: Exception) {
                    BatchProbeResult(url, success = false, reason = e.message ?: "PROBE_FAILED")
                }
                onProgress(probed.incrementAndGet(), urls.size)
                result
            }
        }.awaitAll()
    }

    companion object {
        /** Contract §8.1: at most 4 concurrent probes. */
        const val MAX_CONCURRENT: Int = 4
    }
}
