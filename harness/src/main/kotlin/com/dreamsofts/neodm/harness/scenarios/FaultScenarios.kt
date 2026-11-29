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
     * Phase 2.2 `slow-range` — range-ok behavior, but ONLY the request
     * whose parsed Range start equals the `slowStart` query parameter is
     * throttled to `slowRate` (contract `dynamic-resplitting.md` §3,
     * research Decision 9). The probe (`bytes=0-0`) and any thief range
     * (starting at a split point ≠ `slowStart`) are never throttled, so
     * exactly one segment's connection is slow and stealing it shows a
     * measurable speedup (SC-001). Query defaults: `slowStart` =
     * `fileSize - fileSize / 4` (the last quarter), `slowRate` = 4 MiB/s;
     * non-numeric or negative values fall back to the defaults instead
     * of failing the request.
     */
    fun slowRange(): Scenario = Scenario(
        name = "slow-range",
        handler = { ctx, req ->
            val size = ctx.config.fileSize
            val slowStart = req.query["slowStart"]?.toLongOrNull()
                ?.takeIf { it >= 0 } ?: (size - size / 4)
            val slowRate = req.query["slowRate"]?.toLongOrNull()
                ?.takeIf { it > 0 } ?: (4L * 1024 * 1024)
            val result = serveDeterministic(ctx, req, "slow-range")
            val start = when (val decision = RangeSupport.parseRange(req.range, size)) {
                is RangeSupport.RangeDecision.Serve -> decision.range.start
                else -> null
            }
            if (start != null && start == slowStart) {
                result.copy(throttleBytesPerSecond = slowRate)
            } else {
                result
            }
        },
        serverBehavior = "Behaves as range-ok, but only the request whose " +
            "Range start equals the slowStart query parameter (default " +
            "fileSize - fileSize / 4) is throttled to slowRate (default " +
            "4 MiB/s); every other request runs full speed.",
        expectedEngineBehavior = "The slow segment is stolen by freed " +
            "workers; the download finishes clearly faster than the " +
            "single-split baseline with a matching hash (SC-001/SC-002).",
        usedByPhase = "Phase 2.2 dynamic re-splitting (SC-001)",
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

    /**
     * Phase 2.4 (T023, FR-004 RST leg): `reset-on-connect` — a ranged
     * request whose Range start is at or after `--fault-offset` (default
     * 50% of the file) gets a TCP RST *before any byte* (no status line,
     * no headers): the client's `call.execute()` throws a "Connection
     * reset" `IOException`. Requests before the offset — the 1-byte probe
     * (`bytes=0-0`), the early segments, un-ranged requests — serve
     * normally, so a sibling is transferring when the reset lands and the
     * engine classifies it as host-limit evidence, not a retry.
     */
    fun resetOnConnect(): Scenario = Scenario(
        name = "reset-on-connect",
        handler = { ctx, req ->
            val size = ctx.config.fileSize
            val offset = ctx.config.effectiveFaultOffset
            val start = when (val decision = RangeSupport.parseRange(req.range, size)) {
                is RangeSupport.RangeDecision.Serve -> decision.range.start
                else -> null
            }
            if (start != null && start >= offset) {
                ServeResult(
                    status = 200,
                    headers = fileHeaders(ctx, RangeSupport.strongEtag(size, 1)),
                    body = Body.Bytes(start, size - 1, 1),
                    scenario = "reset-on-connect",
                    resetBeforeResponse = true,
                )
            } else {
                serveDeterministic(ctx, req, "reset-on-connect")
            }
        },
        serverBehavior = "A ranged request starting at or after " +
            "--fault-offset (default 50%) is reset with a TCP RST before " +
            "any response byte; earlier requests serve normally.",
        expectedEngineBehavior = "The engine classifies the connect-time " +
            "reset as host-limit evidence while a sibling transfers " +
            "(FR-004), returns the segment to the planner at its durable " +
            "offset, and consumes no retry attempt for it.",
        usedByPhase = "Phase 2.4 retry policy (FR-004 evidence rule)",
    )
}
