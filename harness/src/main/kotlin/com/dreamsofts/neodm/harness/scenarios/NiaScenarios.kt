package com.dreamsofts.neodm.harness.scenarios

import com.dreamsofts.neodm.harness.Body
import com.dreamsofts.neodm.harness.ServeResult
import com.dreamsofts.neodm.harness.jsonError
import com.dreamsofts.neodm.harness.serveDeterministic
import java.util.concurrent.atomic.AtomicInteger

/**
 * Phase 6.1 + 6.4 scenarios (spec 011, T038): the weak/fast hosts for
 * the NIA A/B legs (SC-6.1) and the killed link for the health-check
 * leg (SC-6.4).
 *
 * Registered via `Main.kt`'s `extraScenarios` (the documented
 * extension pattern, FR-010) — never in `ScenarioRegistry.FIRST_LIST`,
 * so `EXPECTED_COUNT` stays 28 and `ScenariosDocTest` (which asserts
 * exactly the 28 first-list scenarios against SCENARIOS.md) is
 * unaffected. The in-process fake mirrors all three in `FakeHarness`.
 */
object NiaScenarios {

    /**
     * The weak host's connection limit: at most this many concurrent
     * connections are served; the rest answer 429. The A/B legs use
     * it with a fixed-32 blast (28 refusals) against the adaptive
     * controller (starts at 8, so at most 4 refusals in the first
     * wave, then the reduced cap holds).
     */
    const val WEAK_HOST_LIMIT = 4

    /** Per-connection throttle on the weak host (keeps the first connections in flight). */
    const val WEAK_HOST_THROTTLE_BYTES_PER_SEC = 4L * 1024 * 1024

    /** `Retry-After` the weak host sends with its 429s (seconds). */
    const val WEAK_HOST_RETRY_AFTER_SECONDS = 1L

    /**
     * `nia-weak-host` — a host with a hard 4-connection limit and a
     * slow pipe. The 5th+ concurrent connection answers 429 +
     * `Retry-After: 1`; the first four are throttled to 4 MiB/s, so
     * they stay in flight long enough for the 5th+ request to arrive
     * while they are open (the same overlap mechanism as the 2.6
     * `connection-limit` scenario, but with a 429 — the signal the
     * adaptive controller reacts to — and a scenario-local limit that
     * does not depend on the harness's global `--connection-limit`).
     * The curve is flat: adding a connection past the limit never
     * helps, so the controller must not add.
     */
    fun weakHost(): Scenario {
        val active = AtomicInteger(0)
        return Scenario(
            name = "nia-weak-host",
            handler = { ctx, req ->
                val count = active.incrementAndGet()
                if (count > WEAK_HOST_LIMIT) {
                    active.decrementAndGet()
                    val headers = linkedMapOf(
                        "Content-Type" to "application/json",
                        "Retry-After" to WEAK_HOST_RETRY_AFTER_SECONDS.toString(),
                    )
                    ServeResult(
                        status = 429,
                        headers = headers,
                        body = Body.Raw(
                            ("{\"error\":\"rate_limited\",\"message\":\"too many concurrent connections " +
                                "(limit $WEAK_HOST_LIMIT)\",\"retry_after\":$WEAK_HOST_RETRY_AFTER_SECONDS}")
                                .toByteArray(Charsets.UTF_8),
                        ),
                        scenario = "nia-weak-host",
                    )
                } else {
                    val result = serveDeterministic(ctx, req, "nia-weak-host")
                    result.copy(
                        throttleBytesPerSecond = WEAK_HOST_THROTTLE_BYTES_PER_SEC,
                        onComplete = { active.decrementAndGet() },
                    )
                }
            },
            serverBehavior = "Counts concurrent connections. Connection 5+ " +
                "answers 429 + `Retry-After: 1`; the first four are throttled " +
                "to 4 MiB/s so they stay in flight; the counter decrements " +
                "on close.",
            expectedEngineBehavior = "The adaptive controller starts at 8, " +
                "takes the 429s, drops the live count, and never opens a new " +
                "connection until the back-off expires; a fixed-32 blast " +
                "takes far more refusals. The run completes with a hash match.",
            usedByPhase = "Phase 6.1 adaptive segment count",
        )
    }

    /**
     * `nia-fast-host` — a full-speed range-ok host under its own name,
     * so the A/B legs read as adaptive-vs-fixed on the same host. Each
     * connection is throttled to 16 MiB/s — not a slow host, but a host
     * with per-connection fairness (the way a real fast host behaves):
     * the aggregate scales with the connection count, so the
     * controller's marginal-gain evaluation sees rising throughput and
     * grows toward the ceiling. Without the per-connection cap the
     * loopback aggregate would saturate at 8 connections and the curve
     * would read flat for reasons that have nothing to do with the host.
     */
    const val FAST_HOST_THROTTLE_BYTES_PER_SEC = 16L * 1024 * 1024

    fun fastHost(): Scenario = Scenario(
        name = "nia-fast-host",
        handler = { ctx, req ->
            serveDeterministic(ctx, req, "nia-fast-host").copy(
                throttleBytesPerSecond = FAST_HOST_THROTTLE_BYTES_PER_SEC,
            )
        },
        serverBehavior = "Deterministic ranged bytes, each connection " +
            "throttled to 16 MiB/s (per-connection fairness) — the " +
            "aggregate scales with the connection count; no limit.",
        expectedEngineBehavior = "Adaptive and fixed-32 both complete " +
            "with a hash match and zero host-limit evidence; adaptive is " +
            "equal-or-better once the controller has grown to the ceiling.",
        usedByPhase = "Phase 6.1 adaptive segment count",
    )

    /**
     * `nia-killed-link` — the link is dead: every request answers 404,
     * probe included. The health check must flag it DEAD and offer
     * the refresh path (SC-6.4). A 404 is used deliberately: a 403 is
     * ambiguous (auth-gated vs expired) and the health verdict for it
     * is UNKNOWN, never a false DEAD (FR-646).
     */
    fun killedLink(): Scenario = Scenario(
        name = "nia-killed-link",
        handler = { _, _ ->
            jsonError(
                status = 404,
                code = "not_found",
                message = "link no longer available",
                scenario = "nia-killed-link",
            )
        },
        serverBehavior = "Every request answers 404 " +
            "`{\"error\":\"not_found\"}` — the link was killed server-side.",
        expectedEngineBehavior = "The health-check worker flags the link " +
            "DEAD and the list offers refresh; a download attempt fails " +
            "terminally instead of retrying a dead link.",
        usedByPhase = "Phase 6.4 dead-link health check",
    )
}
