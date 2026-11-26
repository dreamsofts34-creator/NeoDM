package com.dreamsofts.neodm.harness.scenarios

import com.dreamsofts.neodm.harness.HarnessRequest
import com.dreamsofts.neodm.harness.ServeContext
import com.dreamsofts.neodm.harness.ServeResult

/**
 * 19. `redirect-chain` (contracts/http-api.md §5): chain length fixed at 3.
 * Hop 1 (`GET /redirect-chain/file.bin`) 302s to the absolute URL of
 * `/redirect-chain/step2` on the SAME listener (same scheme, host, and
 * port as the request). Hop 2 (`GET /redirect-chain/step2`) 302s
 * cross-origin to `https://<host>:<tlsPort>/range-ok/file.bin`. Hop 3 is
 * the 200 with the file.
 *
 * The handler serves BOTH paths: routing dispatches `/redirect-chain/step2`
 * to this handler before the `file.bin`-only rule applies, so hop 1's
 * target never 404s.
 */
object RedirectChain {

    fun redirectChain(): Scenario = Scenario(
        name = "redirect-chain",
        handler = { ctx, req -> handle(ctx, req) },
        serverBehavior = "GET /redirect-chain/file.bin → 302 to the absolute " +
            "URL of /redirect-chain/step2 (same listener) → 302 to " +
            "https://<host>:<tlsPort>/range-ok/file.bin (cross-origin hop: " +
            "different scheme and port) → 200 with the file. Location " +
            "headers are absolute URLs; chain length is fixed at 3.",
        expectedEngineBehavior = "The engine follows the chain (including the " +
            "cross-origin hop), keeps the download's identity across " +
            "redirects, and verifies the final hash.",
        usedByPhase = "Phase 1.4 redirects (cross-origin chains)",
    )

    fun handle(ctx: ServeContext, req: HarnessRequest): ServeResult {
        val location = when (req.path) {
            "/redirect-chain/step2" ->
                "https://${req.host}:${ctx.urls.httpsPort}/range-ok/file.bin"
            else ->
                "${req.scheme}://${req.host}:${req.localPort}/redirect-chain/step2"
        }
        return ServeResult(
            status = 302,
            headers = linkedMapOf("Location" to location),
            body = com.dreamsofts.neodm.harness.Body.Empty,
            scenario = "redirect-chain",
        )
    }
}
