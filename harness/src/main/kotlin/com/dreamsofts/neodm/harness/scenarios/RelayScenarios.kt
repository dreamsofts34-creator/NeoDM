package com.dreamsofts.neodm.harness.scenarios

import com.dreamsofts.neodm.harness.Body
import com.dreamsofts.neodm.harness.ServeResult

/**
 * Phase 7.4 scenarios (spec 011, T077): deterministic relay failure
 * modes for the combined gate's relay legs (SC-7.4).
 *
 * The harness speaks HTTP, not WebSocket, so these are relay-shaped
 * HTTP stand-ins, not the relay itself: each answers a tool-call-shaped
 * request with a fixed `tool_result` JSON body, then misbehaves the
 * way a broken relay would — dropped mid-response, reset before any
 * byte, or 10 s slow. The real relay protocol (WSS frames) is proven
 * by `McpRelayTest` (fake factory) + the T082 `wrangler dev` smoke
 * check; these scenarios give the gate a repeatable failure surface
 * for the phone-side error handling (relay error + disconnected state,
 * no duplicated commands).
 *
 * Registered via `Main.kt`'s `extraScenarios` (the documented
 * extension pattern, FR-010) — never in `ScenarioRegistry.FIRST_LIST`,
 * so `EXPECTED_COUNT` stays 28 and `ScenariosDocTest` is unaffected.
 * No `FakeHarness` mirror: the relay scenarios are only reachable
 * through the real harness (the `:mcp` relay tests use a fake
 * WebSocket factory, not the file harness).
 */
object RelayScenarios {

    /** The fixed tool-result body every relay scenario answers with. */
    private const val TOOL_RESULT_JSON =
        """{"type":"tool_result","id":"relay-smoke","result":{"paused":0}}"""

    /** `relay-dropped` — answers, then drops the connection mid-body. */
    fun dropped(): Scenario = Scenario(
        name = "relay-dropped",
        handler = { _, _ ->
            val body = TOOL_RESULT_JSON.toByteArray(Charsets.UTF_8)
            ServeResult(
                status = 200,
                headers = linkedMapOf("Content-Type" to "application/json"),
                body = Body.Raw(body),
                scenario = "relay-dropped",
                // Cut the body in half, then FIN — the client sees a
                // truncated tool result, i.e. a relay that died
                // mid-command. The phone must surface a relay error
                // and must NOT retry the possibly-executed command.
                closeAfterBytes = (body.size / 2).toLong(),
            )
        },
        serverBehavior = "Answers a tool-result JSON, then closes the " +
            "connection after half the body (FIN mid-response).",
        expectedEngineBehavior = "The relay client surfaces a clear " +
            "relay error + disconnected state; the command is not " +
            "re-sent on reconnect.",
        usedByPhase = "Phase 7.4 relay (SC-7.4)",
    )

    /** `relay-reset` — TCP RST before any response byte. */
    fun reset(): Scenario = Scenario(
        name = "relay-reset",
        handler = { _, _ ->
            ServeResult(
                status = 200,
                headers = linkedMapOf("Content-Type" to "application/json"),
                body = Body.Raw(TOOL_RESULT_JSON.toByteArray(Charsets.UTF_8)),
                scenario = "relay-reset",
                resetBeforeResponse = true,
            )
        },
        serverBehavior = "Resets the connection before sending any " +
            "response byte (no status line, no headers).",
        expectedEngineBehavior = "The relay client reports the reset " +
            "as a relay error, shows disconnected, and reconnects " +
            "with back-off.",
        usedByPhase = "Phase 7.4 relay (SC-7.4)",
    )

    /** `relay-slow` — 10 s delay, then the tool result. */
    fun slow(): Scenario = Scenario(
        name = "relay-slow",
        handler = { _, _ ->
            ServeResult(
                status = 200,
                headers = linkedMapOf("Content-Type" to "application/json"),
                body = Body.Raw(TOOL_RESULT_JSON.toByteArray(Charsets.UTF_8)),
                scenario = "relay-slow",
                // Non-blocking (Ktor `delay()` — the event-loop thread
                // stays free, per the harness-fix rule).
                delayBeforeResponseMs = 10_000L,
            )
        },
        serverBehavior = "Waits 10 s (non-blocking), then answers " +
            "the tool-result JSON.",
        expectedEngineBehavior = "The relay client waits out the slow " +
            "relay (no false timeout at 10 s) and delivers the result.",
        usedByPhase = "Phase 7.4 relay (SC-7.4)",
    )
}
