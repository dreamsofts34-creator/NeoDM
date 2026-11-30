package com.dreamsofts.neodm.harness.scenarios

import com.dreamsofts.neodm.harness.Body
import com.dreamsofts.neodm.harness.RangeSupport
import com.dreamsofts.neodm.harness.serveRanged

/**
 * Verification scenarios (Phase 2.7, FR-701–FR-703).
 */
object VerifyScenarios {

    /**
     * `corrupted-byte` — the deterministic file with exactly one byte
     * flipped at `size / 2`, on every request (probe, workers, and any
     * re-fetch all see the same flipped byte, so a retry can never heal
     * it). Same `Content-Length` and same generation-1 strong ETag as
     * the true file, so the engine downloads it as a normal file and
     * only verification catches it: the enqueue carries the true
     * expected hash, the download enters VERIFYING and fails with
     * `HASH_MISMATCH`, nothing is published.
     *
     * The flip is `byte + 1 mod 256` at the mid-file offset, applied by
     * [Body.Flipped] at stream time — the scenario never allocates the
     * file, and the flipped byte is deterministic per file size.
     */
    fun corruptedByte(): Scenario {
        return Scenario(
            name = "corrupted-byte",
            handler = { ctx, req ->
                val size = ctx.config.fileSize
                val flipAt = size / 2
                val etag = RangeSupport.strongEtag(size, 1)
                serveRanged(
                    ctx = ctx,
                    req = req,
                    scenario = "corrupted-byte",
                    size = size,
                    etag = etag,
                    ifRangeEtag = etag,
                    sliceBody = { range -> Body.Flipped(range.start, range.endInclusive, flipAt) },
                    fullBody = Body.Flipped(0, size - 1, flipAt),
                )
            },
            serverBehavior = "Serves the deterministic file with the byte " +
                "at size/2 incremented by 1 (mod 256) on every request, " +
                "with the true generation-1 Content-Length and ETag. A " +
                "re-fetch sees the same flipped byte — the corruption is " +
                "in the file, not the connection.",
            expectedEngineBehavior = "The download enters VERIFYING and " +
                "fails with HASH_MISMATCH against the true expected hash; " +
                "the pending MediaStore entry is deleted, nothing is " +
                "published, and the FAILED row is terminal (no auto-retry " +
                "of the same bytes).",
            usedByPhase = "Phase 2.7 checksum verification (T039)",
        )
    }
}
