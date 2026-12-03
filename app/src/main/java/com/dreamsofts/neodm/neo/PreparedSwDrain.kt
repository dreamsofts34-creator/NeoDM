package com.dreamsofts.neodm.neo

import com.dreamsofts.neodm.engine.SwPreparedDrain
import com.dreamsofts.neodm.fulguris.sw.ServiceWorkerDownloadBridge
import java.io.OutputStream
import java.util.function.BooleanSupplier
import java.util.function.IntConsumer

/**
 * The bridge's `Prepared` as the engine's drain (spec 025 §4/§9,
 * gap fix 2026-12-03, Gap 1 — the SW hand-off drain).
 *
 * The hand-off consumes a `Prepared` for the download's URL and
 * wraps it here; the editor / direct start carries the wrapper in
 * the `EnqueueRequest`, and the engine drains it into the `.part`
 * file instead of fetching the URL over plain HTTP. The adapter is
 * a thin pass-through — the stream, its timeout, and its
 * single-start guard all stay the bridge's. The expected length is
 * the bridge's `ready` length when known (set when the `ready`
 * message validated), else the prepare length.
 */
class PreparedSwDrain(
    private val prepared: ServiceWorkerDownloadBridge.Prepared,
) : SwPreparedDrain {

    override val id: String get() = prepared.id

    override val expectedLength: Long
        get() {
            val ready = prepared.responseLength.get()
            return if (ready >= 0) ready else prepared.expectedLength
        }

    override fun drain(
        out: OutputStream,
        isCancelled: () -> Boolean,
        onProgress: (Int) -> Unit,
    ): Long = prepared.writeTo(
        out,
        BooleanSupplier { isCancelled() },
        IntConsumer { onProgress(it) },
    )

    override fun close() {
        prepared.close()
    }
}
