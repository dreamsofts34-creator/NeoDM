package com.dreamsofts.neodm.harness.scenarios

import com.dreamsofts.neodm.harness.Body
import com.dreamsofts.neodm.harness.RangeSupport
import com.dreamsofts.neodm.harness.ServeResult
import com.dreamsofts.neodm.harness.fileHeaders
import com.dreamsofts.neodm.harness.serveDeterministic

/**
 * Fault scenarios (research.md Decision 12 items 3, 4, 5, 14). The drop,
 * reset, and truncation faults fire at `--fault-offset` (default 50% of
 * the file size) — never from timing (FR-015).
 */
object FaultScenarios {

    /** 3. `slow` — range-ok behavior throttled to `--slow-rate` (256 KiB/s). */
    fun slow(): Scenario = Scenario(
        name = "slow",
        handler = { ctx, req ->
            val result = serveDeterministic(ctx, req, "slow")
            result.copy(throttleBytesPerSecond = ctx.config.slowRate)
        },
        serverBehavior = "Behaves as range-ok but throttled to --slow-rate " +
            "(default 256 KiB/s), streamed in 8 KiB chunks — a full 10 MiB " +
            "download takes ~40 s (tens of seconds, not minutes).",
        expectedEngineBehavior = "The download completes, slowly; progress " +
            "and speed reporting stay truthful and the engine does not time " +
            "out a merely slow server.",
        usedByPhase = "Phase 1.4 speed reporting; Phase 2.x speed limiter",
    )

    /**
     * 4. `dropped-connection` — stream to `--fault-offset` with NO
     * `Content-Length` declared, flush, close the connection (FIN). The
     * next request resumes normally with `Range` honored. Unlike
     * `truncated-body`, no length is declared (research.md Decision 4 / R7).
     */
    fun droppedConnection(): Scenario = Scenario(
        name = "dropped-connection",
        handler = { ctx, req ->
            val size = ctx.config.fileSize
            val offset = ctx.config.effectiveFaultOffset
            if (req.range != null) {
                // A resume request: serve the requested range normally
                // (206, 416, or 200 per the range rules).
                serveDeterministic(ctx, req, "dropped-connection")
            } else {
                val headers = fileHeaders(
                    ctx, RangeSupport.strongEtag(size, 1),
                )
                headers["Connection"] = "close"
                ServeResult(
                    status = 200,
                    headers = headers,
                    body = Body.Bytes(0, size - 1, 1),
                    scenario = "dropped-connection",
                    omitContentLength = true,
                    closeAfterBytes = offset,
                )
            }
        },
        serverBehavior = "Streams to --fault-offset (default 50% of the file) " +
            "with NO Content-Length declared, flushes, then closes the " +
            "connection (FIN). The next request resumes normally; Range is " +
            "honored.",
        expectedEngineBehavior = "The download PAUSES on the drop (no failure, " +
            "no restart from byte 0), resumes from the paused offset, " +
            "completes with a matching hash, and no byte range is fetched twice.",
        usedByPhase = "Phase 1.4 pause/resume (SC-002)",
    )

    /**
     * 5. `reset-connection` — as `dropped-connection`, but the close is a
     * TCP RST (SO_LINGER 0), per spike S-2 (research.md "Spike outcomes").
     */
    fun resetConnection(): Scenario = Scenario(
        name = "reset-connection",
        handler = { ctx, req ->
            val size = ctx.config.fileSize
            val offset = ctx.config.effectiveFaultOffset
            if (req.range != null) {
                serveDeterministic(ctx, req, "reset-connection")
            } else {
                val headers = fileHeaders(
                    ctx, RangeSupport.strongEtag(size, 1),
                )
                headers["Connection"] = "close"
                ServeResult(
                    status = 200,
                    headers = headers,
                    body = Body.Bytes(0, size - 1, 1),
                    scenario = "reset-connection",
                    omitContentLength = true,
                    resetAfterBytes = offset,
                )
            }
        },
        serverBehavior = "As dropped-connection, but the connection closes " +
            "with a TCP RST (SO_LINGER 0) at --fault-offset instead of a " +
            "clean FIN. The next request resumes normally.",
        expectedEngineBehavior = "The download pauses on the reset (it does " +
            "not report a failure for a reset mid-body) and resumes from " +
            "the paused offset.",
        usedByPhase = "Phase 1.4 pause/resume (reset handling)",
    )

    /**
     * 14. `truncated-body` — declares the FULL `Content-Length`, then
     * closes after `--fault-offset` bytes (EOF early). The client must be
     * able to tell the file is incomplete (hash mismatch / short read).
     */
    fun truncatedBody(): Scenario = Scenario(
        name = "truncated-body",
        handler = { ctx, req ->
            val size = ctx.config.fileSize
            val offset = ctx.config.effectiveFaultOffset
            if (req.range != null) {
                serveDeterministic(ctx, req, "truncated-body")
            } else {
                val headers = fileHeaders(
                    ctx, RangeSupport.strongEtag(size, 1),
                )
                headers["Connection"] = "close"
                ServeResult(
                    status = 200,
                    headers = headers,
                    body = Body.Bytes(0, size - 1, 1),
                    scenario = "truncated-body",
                    contentLengthOverride = size,
                    closeAfterBytes = offset,
                )
            }
        },
        serverBehavior = "Declares Content-Length: <full size>, then closes " +
            "the connection after --fault-offset bytes (EOF before " +
            "Content-Length bytes are sent).",
        expectedEngineBehavior = "The engine detects the short read (fewer " +
            "bytes than Content-Length) and never accepts the file as " +
            "complete; it retries/resumes instead.",
        usedByPhase = "Phase 1.4 integrity (short-read detection)",
    )
}
