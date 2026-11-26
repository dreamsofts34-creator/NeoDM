package com.dreamsofts.neodm.harness.scenarios

import com.dreamsofts.neodm.harness.Body
import com.dreamsofts.neodm.harness.ServeResult
import com.dreamsofts.neodm.harness.fileHeaders
import com.dreamsofts.neodm.harness.serveDeterministic

/**
 * Range-behavior scenarios (research.md Decision 12 items 1, 2, 7, 8, 11,
 * 12, 13, 21).
 */
object RangeScenarios {

    /** 1. `range-ok` — clean baseline: valid Range → 206, otherwise 200. */
    fun rangeOk(): Scenario = Scenario(
        name = "range-ok",
        handler = { ctx, req -> serveDeterministic(ctx, req, "range-ok") },
        serverBehavior = "Clean baseline. Valid Range answers 206 + Content-Range; " +
            "no Range answers 200 with the full body. Strong ETag, " +
            "Accept-Ranges: bytes, Last-Modified.",
        expectedEngineBehavior = "Downloads completely; the hash matches the " +
            "generator value. Resume uses Range + If-Range.",
        usedByPhase = "Phase 0.4 verification (SC-001); every phase's baseline",
    )

    /** 2. `no-range` — always 200 full body, `Accept-Ranges: none`, Range ignored. */
    fun noRange(): Scenario = Scenario(
        name = "no-range",
        handler = { ctx, req ->
            serveDeterministic(ctx, req, "no-range", acceptRanges = "none", honorRange = false)
        },
        serverBehavior = "Always 200 with the full body; Accept-Ranges: none; " +
            "any Range header is ignored.",
        expectedEngineBehavior = "The engine must not expect 206; it downloads " +
            "the whole file in one go and cannot resume by range.",
        usedByPhase = "Phase 1.4 resume (range support detection)",
    )

    /** 12. `range-200` — a Range request answers 200 with the full body. */
    fun range200(): Scenario = Scenario(
        name = "range-200",
        handler = { ctx, req ->
            serveDeterministic(ctx, req, "range-200", honorRange = false)
        },
        serverBehavior = "A Range request answers 200 with the full body; " +
            "the Range is ignored (Accept-Ranges: bytes is still sent).",
        expectedEngineBehavior = "The engine must detect the 200-to-Range and " +
            "treat the body as the whole file (or restart), never stitch a " +
            "full body onto a partial one.",
        usedByPhase = "Phase 1.4 resume (misbehaving servers)",
    )

    /** 13. `out-of-range-416` — in-range behaves as range-ok; out-of-range → 416. */
    fun outOfRange416(): Scenario = Scenario(
        name = "out-of-range-416",
        handler = { ctx, req -> serveDeterministic(ctx, req, "out-of-range-416") },
        serverBehavior = "In-range requests behave as range-ok; an out-of-range " +
            "Range answers 416 + Content-Range: bytes */<size>.",
        expectedEngineBehavior = "The engine treats 416 as 'the file changed " +
            "or the offset is past the end' and restarts from byte 0 (or " +
            "re-probes), never looping on the same range.",
        usedByPhase = "Phase 1.4 resume (stale offsets)",
    )

    /** 7. `weak-etag` — ETag `W/"..."`; `If-Range` with it → 200 full. */
    fun weakEtag(): Scenario = Scenario(
        name = "weak-etag",
        handler = { ctx, req ->
            serveDeterministic(ctx, req, "weak-etag", weak = true)
        },
        serverBehavior = "ETag is sent as W/\"<size>-<gen>\"; If-Range with a " +
            "weak validator answers 200 with the full body. Otherwise " +
            "behaves as range-ok.",
        expectedEngineBehavior = "The engine must never use a weak ETag for " +
            "resume validation; a weak If-Range means 'send the whole file'.",
        usedByPhase = "Phase 1.4 resume (ETag validation)",
    )

    /** 11. `head-405` — HEAD → 405 + `Allow: GET`; GET behaves as range-ok. */
    fun head405(): Scenario = Scenario(
        name = "head-405",
        handler = { ctx, req ->
            if (req.method == "HEAD") {
                val headers = fileHeaders(ctx, "\"${ctx.config.fileSize}-1\"")
                headers["Allow"] = "GET"
                ServeResult(405, headers, Body.Empty, "head-405")
            } else {
                serveDeterministic(ctx, req, "head-405")
            }
        },
        serverBehavior = "HEAD answers 405 + Allow: GET; GET behaves as range-ok.",
        expectedEngineBehavior = "The engine must not probe with HEAD here; it " +
            "falls back to a GET probe (or treats 405 as 'probe differently').",
        usedByPhase = "Phase 1.4 probe (HEAD fallback)",
    )

    /**
     * 8. `http2-only` — registered as a route behaving as `range-ok` on the
     * cleartext and TLS listeners. The h2-only behavior is a property of
     * the 18444 listener (T038), not of this route: there, HTTP/1.1 fails
     * at the handshake and HTTP/2 works.
     */
    fun http2Only(): Scenario = Scenario(
        name = "http2-only",
        handler = { ctx, req -> serveDeterministic(ctx, req, "http2-only") },
        serverBehavior = "Registered route behaving as range-ok on the " +
            "cleartext and TLS listeners. On the TLS HTTP/2-only listener " +
            "(port 18444) HTTP/1.1 fails at the handshake; HTTP/2 works.",
        expectedEngineBehavior = "The engine negotiates HTTP/2 on the h2-only " +
            "listener and never falls back to HTTP/1.1 there.",
        usedByPhase = "Phase 1.4 transport (HTTP/2)",
    )

    /**
     * 21. `wifi-mobile-switch` — documentation-only: serves range-ok
     * content so a download can be in flight while the tester switches
     * networks. The server cannot switch a phone's radio; the SCENARIOS.md
     * entry is the manual on-device procedure.
     */
    fun wifiMobileSwitch(): Scenario = Scenario(
        name = "wifi-mobile-switch",
        handler = { ctx, req -> serveDeterministic(ctx, req, "wifi-mobile-switch") },
        serverBehavior = "Serves range-ok content. The server cannot switch " +
            "a phone's radio — see SCENARIOS.md for the manual on-device " +
            "procedure (which network, when to switch, what to observe).",
        expectedEngineBehavior = "The download survives the network switch: " +
            "it pauses on the dropped Wi-Fi connection and resumes over " +
            "mobile data from the paused offset.",
        usedByPhase = "Phase 1.4 pause/resume (manual on-device check)",
    )
}
