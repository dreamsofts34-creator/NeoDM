package com.dreamsofts.neodm.harness.scenarios

import com.dreamsofts.neodm.harness.HarnessRequest
import com.dreamsofts.neodm.harness.ServeContext
import com.dreamsofts.neodm.harness.ServeResult

/**
 * 22. `redirect-loop` (Phase 1 research Decision 2): a two-URL loop that
 * never terminates, so a client that follows redirects forever never
 * reaches a file.
 *
 * Hop A (`GET /redirect-loop/file.bin`) 302s to the absolute URL of
 * `/redirect-loop/loop` on the SAME listener. Hop B
 * (`GET /redirect-loop/loop`) 302s back to the absolute URL of
 * `/redirect-loop/file.bin`. The loop is unbounded by design — the
 * client must stop it (max 20 hops / repeated URL → `TOO_MANY_REDIRECTS`).
 *
 * The handler serves BOTH paths: routing dispatches `/redirect-loop/loop`
 * to this handler before the `file.bin`-only rule applies (same exemption
 * pattern as `/redirect-chain/step2`), so hop A's target never 404s.
 */
object RedirectLoop {

    fun redirectLoop(): Scenario = Scenario(
        name = "redirect-loop",
        handler = { ctx, req -> handle(ctx, req) },
        serverBehavior = "GET /redirect-loop/file.bin → 302 to the absolute " +
            "URL of /redirect-loop/loop (same listener) → 302 back to " +
            "/redirect-loop/file.bin, forever. Location headers are " +
            "absolute URLs; the loop never terminates on the server side.",
        expectedEngineBehavior = "The engine stops after at most 20 hops " +
            "(or on the repeated URL) and fails with a clear too-many-" +
            "redirects reason; it never follows the loop forever.",
        usedByPhase = "Phase 1.1 probe (redirect limit)",
    )

    fun handle(ctx: ServeContext, req: HarnessRequest): ServeResult {
        val location = when (req.path) {
            "/redirect-loop/loop" ->
                "${req.scheme}://${req.host}:${req.localPort}/redirect-loop/file.bin"
            else ->
                "${req.scheme}://${req.host}:${req.localPort}/redirect-loop/loop"
        }
        return ServeResult(
            status = 302,
            headers = linkedMapOf("Location" to location),
            body = com.dreamsofts.neodm.harness.Body.Empty,
            scenario = "redirect-loop",
        )
    }
}
