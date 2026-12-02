package com.dreamsofts.neodm.fulguris.adblock

import com.dreamsofts.neodm.fulguris.pipeline.ResourceTypeHint

/**
 * The step 11 resource-type hint waiter (spec 025 Batch C, §7 —
 * Batch B's follow-up): the hint from the engine's compiled rules,
 * gated on the engine's generation counter.
 *
 * The pipeline calls this on the WebView thread (inside
 * `shouldInterceptRequest`), so it must NEVER block: when the
 * engine's completed generation is at least the requested one (a
 * compile has finished — generation ≥ 0 means "a generation
 * exists"), the engine's hint is used; otherwise the extension hint
 * (`ResourceTypeHint.fromUrl`). The "async" half is the compile
 * itself — it runs off-thread and the waiter sees the new generation
 * the moment it completes. The §3.5 document-start script half (which
 * reports script/stylesheet URLs whose extension does not reveal
 * their type) lands with Batch D.
 */
class ResourceTypeHintWaiter(
    /** The engine's completed generation (-1 = nothing compiled yet). */
    private val completedGeneration: () -> Long,
    /** The engine's hint for a URL (null when no rule pins a type). */
    private val engineHintFor: (String) -> ResourceTypeHint?,
) {
    /** The hint for [url] at the requested [generation] (or the extension hint when that generation is not complete). */
    fun awaitHint(url: String, generation: Long): ResourceTypeHint {
        if (generation >= 0 && completedGeneration() >= generation) {
            engineHintFor(url)?.let { return it }
        }
        return ResourceTypeHint.fromUrl(url)
    }

    /** The hint for [url] at the current completed generation. */
    fun hintFor(url: String): ResourceTypeHint = awaitHint(url, completedGeneration())
}
