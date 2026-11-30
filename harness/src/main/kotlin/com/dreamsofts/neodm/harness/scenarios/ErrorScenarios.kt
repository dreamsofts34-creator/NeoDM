package com.dreamsofts.neodm.harness.scenarios

import com.dreamsofts.neodm.harness.Body
import com.dreamsofts.neodm.harness.ServeResult
import com.dreamsofts.neodm.harness.jsonError
import com.dreamsofts.neodm.harness.serveDeterministic
import com.dreamsofts.neodm.harness.textResult
import java.util.concurrent.atomic.AtomicInteger

/**
 * Error scenarios (research.md Decision 12 items 15, 16, 17, 20).
 */
object ErrorScenarios {

    /**
     * 15. `rate-limited-429` — the FIRST request in the run answers 429 +
     * `Retry-After: <n>` (default 5 s); later requests behave as range-ok.
     * Deterministic per run (research.md R8): counters are per-scenario,
     * and tests use a fresh harness instance. A `retryAfter` query
     * parameter overrides the configured value for the run (Phase 2.4
     * T046: `?retryAfter=600` proves the 300 s cap from recorded delays).
     */
    fun rateLimited429(): Scenario {
        val served = AtomicInteger(0)
        return Scenario(
            name = "rate-limited-429",
            handler = { ctx, req ->
                if (served.getAndIncrement() == 0) {
                    val retryAfter = req.query["retryAfter"]?.toLongOrNull()
                        ?.takeIf { it > 0 } ?: ctx.config.retryAfter
                    val headers = linkedMapOf(
                        "Content-Type" to "application/json",
                        "Retry-After" to retryAfter.toString(),
                    )
                    ServeResult(
                        status = 429,
                        headers = headers,
                        body = Body.Raw(
                            ("{\"error\":\"rate_limited\",\"message\":\"slow down\"," +
                                "\"retry_after\":$retryAfter}")
                                .toByteArray(Charsets.UTF_8),
                        ),
                        scenario = "rate-limited-429",
                    )
                } else {
                    serveDeterministic(ctx, req, "rate-limited-429")
                }
            },
            serverBehavior = "The first request in the run answers 429 + " +
                "Retry-After: <n> (default 5 s, `retryAfter` query parameter " +
                "overrides); later requests behave as range-ok.",
            expectedEngineBehavior = "The engine backs off for Retry-After " +
                "seconds and retries; it does not hammer the server or fail " +
                "the download on a 429.",
            usedByPhase = "Phase 2.x retry policy (429 handling)",
        )
    }

    /** 16. `unavailable-503` — first request 503 + `Retry-After: 5`; later range-ok. */
    fun unavailable503(): Scenario {
        val served = AtomicInteger(0)
        return Scenario(
            name = "unavailable-503",
            handler = { ctx, req ->
                if (served.getAndIncrement() == 0) {
                    val retryAfter = req.query["retryAfter"]?.toLongOrNull()
                        ?.takeIf { it > 0 } ?: ctx.config.retryAfter
                    val headers = linkedMapOf(
                        "Content-Type" to "application/json",
                        "Retry-After" to retryAfter.toString(),
                    )
                    ServeResult(
                        status = 503,
                        headers = headers,
                        body = Body.Raw(
                            ("{\"error\":\"unavailable\",\"message\":\"try again later\"," +
                                "\"retry_after\":$retryAfter}")
                                .toByteArray(Charsets.UTF_8),
                        ),
                        scenario = "unavailable-503",
                    )
                } else {
                    serveDeterministic(ctx, req, "unavailable-503")
                }
            },
            serverBehavior = "The first request in the run answers 503 + " +
                "Retry-After: 5; later requests behave as range-ok.",
            expectedEngineBehavior = "The engine treats 503 as transient: it " +
                "waits out Retry-After and retries instead of failing.",
            usedByPhase = "Phase 2.x retry policy (503 handling)",
        )
    }

    /**
     * 17. `connection-limit` — counts concurrent connections
     * (`AtomicInteger`, incremented on request start, decremented when the
     * response finishes). Connection N+1 (default N=2) answers 403 with
     * JSON `{"error":"connection_limit"}`; earlier connections are
     * unaffected. Responses stream in 8 KiB chunks with a small delay so
     * concurrent-connection tests observe the overlap deterministically.
     */
    fun connectionLimit(): Scenario {
        val active = AtomicInteger(0)
        return Scenario(
            name = "connection-limit",
            handler = { ctx, req ->
                val count = active.incrementAndGet()
                if (count > ctx.config.connectionLimit) {
                    active.decrementAndGet()
                    jsonError(
                        status = 403,
                        code = "connection_limit",
                        message = "too many concurrent connections " +
                            "(limit ${ctx.config.connectionLimit})",
                        scenario = "connection-limit",
                    )
                } else {
                    val result = serveDeterministic(ctx, req, "connection-limit")
                    // Small per-chunk delay keeps the connection counted as
                    // concurrent long enough for the N+1th request to arrive.
                    result.copy(
                        throttleBytesPerSecond = 4L * 1024 * 1024,
                        onComplete = { active.decrementAndGet() },
                    )
                }
            },
            serverBehavior = "Counts concurrent connections. Connection N+1 " +
                "(default N=2) answers 403 {\"error\":\"connection_limit\"}; " +
                "earlier connections are unaffected; the counter decrements " +
                "on close.",
            expectedEngineBehavior = "The engine respects the host's connection " +
                "limit (at most N concurrent connections) and queues or " +
                "retries the rest instead of failing.",
            usedByPhase = "Phase 2.6 host connection limits",
        )
    }

    /**
     * 20. `disk-full` — 507 Insufficient Storage with a plain-text body
     * naming the error code `simulated_disk_full`. A server cannot fail a
     * client's disk writes; the observable signal is a storage-failure
     * status. No real disk is ever filled.
     */
    fun diskFull(): Scenario = Scenario(
        name = "disk-full",
        handler = { _, _ ->
            textResult(
                status = 507,
                text = "507 Insufficient Storage: simulated_disk_full — " +
                    "this is a simulated storage failure; no real disk " +
                    "was filled.",
                scenario = "disk-full",
            )
        },
        serverBehavior = "507 Insufficient Storage with a plain-text body " +
            "naming the error code simulated_disk_full and stating this is " +
            "a simulated storage failure. No real disk is ever filled.",
        expectedEngineBehavior = "The engine surfaces a clear storage-failure " +
            "error to the user instead of silently truncating or reporting " +
            "success. True on-device disk-full is tested on-device.",
        usedByPhase = "Phase 1.x error surfacing (storage failures)",
    )

    /**
     * Phase 2.4 (T023, FR-006 first-request leg): `forbidden-first-request`
     * — EVERY request answers 403 `{"error":"forbidden"}`, including the
     * probe. The engine must enter `REFRESHING_LINK`, never a retry loop.
     */
    fun forbiddenFirstRequest(): Scenario = Scenario(
        name = "forbidden-first-request",
        handler = { _, _ ->
            jsonError(
                status = 403,
                code = "forbidden",
                message = "access forbidden",
                scenario = "forbidden-first-request",
            )
        },
        serverBehavior = "Every request answers 403 " +
            "{\"error\":\"forbidden\"}, including the probe.",
        expectedEngineBehavior = "The engine treats the first-request 403 " +
            "as AUTH_EXPIRED and enters REFRESHING_LINK; it never retries " +
            "a 403 and never emits host-limit evidence.",
        usedByPhase = "Phase 2.4 retry policy (FR-004/FR-006 evidence rule)",
    )

    /**
     * Phase 2.4 (T023, FR-006 mid-download leg): `forbidden-all-connections`
     * — the FIRST request serves normally (the probe succeeds), then EVERY
     * subsequent connection answers 403 `{"error":"forbidden"}`. The engine
     * must take the same refresh path as `forbidden-first-request`, with no
     * host-limit event: no worker ever transfers a byte, so no sibling is
     * transferring when any 403 arrives.
     *
     * Note on the research text (Decision 14): it describes this hook as
     * "403 on every connection after `--fault-offset`". A byte/range
     * trigger cannot deterministically produce this leg: a range-start
     * trigger fires HOST_LIMIT first (a sibling is still transferring
     * when the later segment's 403 arrives), and a cumulative-bytes
     * trigger never fires at all (in-flight requests are never cancelled,
     * so no new connection arrives after the offset is crossed). The
     * first-request trigger proves the same engine branch — every segment
     * connection 403s with no sibling transferring — deterministically.
     */
    fun forbiddenAllConnections(): Scenario {
        val served = AtomicInteger(0)
        return Scenario(
            name = "forbidden-all-connections",
            handler = { ctx, req ->
                if (served.getAndIncrement() == 0) {
                    serveDeterministic(ctx, req, "forbidden-all-connections")
                } else {
                    jsonError(
                        status = 403,
                        code = "forbidden",
                        message = "access forbidden",
                        scenario = "forbidden-all-connections",
                    )
                }
            },
            serverBehavior = "The first request serves normally; every " +
                "subsequent connection answers 403 {\"error\":\"forbidden\"}.",
            expectedEngineBehavior = "The engine treats the all-connections " +
                "403 as AUTH_EXPIRED and enters REFRESHING_LINK with no " +
                "host-limit event; it never retries a 403.",
            usedByPhase = "Phase 2.4 retry policy (FR-004/FR-006 evidence rule)",
        )
    }
}
