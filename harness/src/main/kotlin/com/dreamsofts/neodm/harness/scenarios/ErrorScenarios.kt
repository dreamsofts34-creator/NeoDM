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
     * and tests use a fresh harness instance.
     */
    fun rateLimited429(): Scenario {
        val served = AtomicInteger(0)
        return Scenario(
            name = "rate-limited-429",
            handler = { ctx, req ->
                if (served.getAndIncrement() == 0) {
                    val headers = linkedMapOf(
                        "Content-Type" to "application/json",
                        "Retry-After" to ctx.config.retryAfter.toString(),
                    )
                    ServeResult(
                        status = 429,
                        headers = headers,
                        body = Body.Raw(
                            ("{\"error\":\"rate_limited\",\"message\":\"slow down\"," +
                                "\"retry_after\":${ctx.config.retryAfter}}")
                                .toByteArray(Charsets.UTF_8),
                        ),
                        scenario = "rate-limited-429",
                    )
                } else {
                    serveDeterministic(ctx, req, "rate-limited-429")
                }
            },
            serverBehavior = "The first request in the run answers 429 + " +
                "Retry-After: <n> (default 5 s); later requests behave as range-ok.",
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
                    val headers = linkedMapOf(
                        "Content-Type" to "application/json",
                        "Retry-After" to ctx.config.retryAfter.toString(),
                    )
                    ServeResult(
                        status = 503,
                        headers = headers,
                        body = Body.Raw(
                            ("{\"error\":\"unavailable\",\"message\":\"try again later\"," +
                                "\"retry_after\":${ctx.config.retryAfter}}")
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
}
