package com.dreamsofts.neodm.fulguris.pipeline

/**
 * The localhost remapping step (spec 025 Batch B, §2 step 5 —
 * 1DM's `processLocalhost(url, AtomicBoolean)`).
 *
 * 1DM remaps localhost URLs for its local start page / proxy; the
 * flag reports whether the URL was remapped (a remapped request also
 * counts as XHR-consumed in step 7 and is NOT recorded in the
 * resource list in step 14). 1DM's remapping table is undecoded
 * (§28.2).
 *
 * NeoDM has no local start page server and no local proxy — the
 * browser's start page is Compose, and the engine's loopback file
 * server lives in `:core-network` (proxy bypass only, never a
 * browser remap). So the production processor is a no-op that
 * returns the URL unchanged with `processed = false`. The step
 * still exists in the pipeline, in the exact 1DM position, so a
 * future local page/proxy plugs in here without reordering anything.
 */
interface LocalhostProcessor {
    /** Remap [url] if it is a localhost URL; report whether it was remapped. */
    fun process(url: String): LocalhostResult
}

/** The result of [LocalhostProcessor.process]. */
data class LocalhostResult(
    /** The URL after remapping (the input URL when untouched). */
    val url: String,
    /** True when the URL was remapped. */
    val processed: Boolean,
)

/** The no-op processor: NeoDM has no localhost remapping. */
object NoOpLocalhostProcessor : LocalhostProcessor {
    override fun process(url: String): LocalhostResult = LocalhostResult(url, false)
}
