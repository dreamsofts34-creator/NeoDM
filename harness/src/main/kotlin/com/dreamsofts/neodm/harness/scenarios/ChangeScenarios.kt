package com.dreamsofts.neodm.harness.scenarios

import com.dreamsofts.neodm.harness.Body
import com.dreamsofts.neodm.harness.RangeSupport
import com.dreamsofts.neodm.harness.serveDeterministic
import com.dreamsofts.neodm.harness.serveRanged
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Change / chunked scenarios (research.md Decision 12 items 6, 9, 10).
 */
object ChangeScenarios {

    /**
     * 6. `mid-download-change` — generation flips 1 → 2 once a response
     * has served ≥ fault-offset bytes of generation 1. Content and ETag
     * change together, atomically from the client's point of view
     * (research.md Decision 11).
     */
    fun midDownloadChange(): Scenario {
        // One generation counter per tag (`?t=`): the tag is the tests'
        // isolation key, and the flip is per-download state — a single
        // global counter let one test's flip poison every later test on
        // the same harness (T045: the single-stream mid-download-change
        // test flips on its first request, so the 2-connection
        // validator-mismatch test that ran after it saw gen-2 from the
        // probe on and never observed a change, hence no FILE_CHANGED).
        // Untagged requests share the "default" counter, preserving the
        // documented single-generation behaviour for them.
        val generations = ConcurrentHashMap<String, AtomicInteger>()
        return Scenario(
            name = "mid-download-change",
            handler = { ctx, req ->
                val size = ctx.config.fileSize
                val offset = ctx.config.effectiveFaultOffset
                val generation = generations.getOrPut(req.query["t"] ?: "default") { AtomicInteger(1) }
                val gen = generation.get()
                val result = serveDeterministic(ctx, req, "mid-download-change", generation = gen)
                // Flip once, after a generation-1 response served at least
                // fault-offset bytes. The response just built still carries
                // generation-1 content and ETag; the NEXT request sees 2.
                if (gen == 1 && result.body.length >= offset) {
                    generation.compareAndSet(1, 2)
                }
                result
            },
            serverBehavior = "Generation flips 1 → 2 once a response has served " +
                "≥ --fault-offset bytes of generation 1. Content and ETag " +
                "change together: generation 2 bytes are ((i + 1) mod 256) " +
                "with ETag \"<size>-2\". A later Range + If-Range with the " +
                "old ETag answers 200 with the full new generation. The " +
                "generation is scoped per `?t=` tag, so tagged downloads " +
                "do not share one flip.",
            expectedEngineBehavior = "The engine detects the ETag/content change " +
                "and restarts the download; it never stitches old and new " +
                "bytes together.",
            usedByPhase = "Phase 1.4 integrity (mid-download change)",
        )
    }

    /**
     * 9. `gzip-range` — the entity IS the gzip stream of the file:
     * `Content-Encoding: gzip`, Range applies to the compressed bytes,
     * `Content-Range` reflects compressed offsets. Pre-compressed once per
     * run (deterministic gzip with fixed mtime). Exists to catch engines
     * that don't send `Accept-Encoding: identity` on ranged requests.
     */
    fun gzipRange(): Scenario = Scenario(
        name = "gzip-range",
        handler = { ctx, req ->
            val gzip = ctx.gzipBytes
            val size = gzip.size.toLong()
            val etag = RangeSupport.strongEtag(size, 1)
            serveRanged(
                ctx = ctx,
                req = req,
                scenario = "gzip-range",
                size = size,
                etag = etag,
                ifRangeEtag = etag,
                extraHeaders = mapOf("Content-Encoding" to "gzip"),
                sliceBody = { range -> Body.Gzip(range.start, range.endInclusive) },
                fullBody = Body.Gzip(0, size - 1),
            )
        },
        serverBehavior = "The entity is the gzip stream of the file: " +
            "Content-Encoding: gzip, Range applies to the compressed bytes, " +
            "Content-Range reflects compressed offsets. Pre-compressed once " +
            "per run (deterministic gzip, fixed mtime).",
        expectedEngineBehavior = "The engine sends Accept-Encoding: identity " +
            "on ranged requests (or handles a gzipped range correctly); it " +
            "never gunzips a partial range as if it were the whole file.",
        usedByPhase = "Phase 1.4 probe (Accept-Encoding on ranges)",
    )

    /** 10. `chunked` — no `Content-Length`, `Transfer-Encoding: chunked`, full body. */
    fun chunked(): Scenario = Scenario(
        name = "chunked",
        handler = { ctx, req ->
            val result = serveDeterministic(ctx, req, "chunked")
            result.copy(omitContentLength = true)
        },
        serverBehavior = "No Content-Length; Transfer-Encoding: chunked; " +
            "the full body is sent.",
        expectedEngineBehavior = "The engine reads a chunked body to the end " +
            "without a declared length and verifies the hash afterwards.",
        usedByPhase = "Phase 1.4 transfer (unknown length)",
    )
}
