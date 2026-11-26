package com.dreamsofts.neodm.harness

import com.dreamsofts.neodm.harness.scenarios.RedirectChain
import com.dreamsofts.neodm.harness.scenarios.SignedUrl

/**
 * Request dispatch (plan §Design 2, contracts/http-api.md): one routing
 * decision for every request, shared by the Ktor adapter and the raw-Netty
 * h2 adapter.
 *
 * - `/__harness/log` → the request log (FR-005); `/__harness/sign` →
 *   signed-URL issuance; any other path under `/__harness/` → 404
 *   `unknown_harness_endpoint` (the prefix is reserved, never a scenario).
 * - `/redirect-chain/step2` → the redirect-chain handler (exempt from the
 *   `file.bin`-only rule).
 * - `/{scenario}/{file}` → the registry; unknown scenario → 404
 *   `unknown_scenario` with the known list (never a silent fallback to
 *   clean behavior, FR-007); any filename other than `file.bin` → 404
 *   `file_not_found`.
 * - Anything else (`/{file}` with no scenario, deeper paths) → 404
 *   `not_found`.
 */
object ScenarioEngine {

    fun dispatch(ctx: ServeContext, req: HarnessRequest): ServeResult {
        val path = req.path
        if (path.startsWith("/__harness/")) {
            return when {
                path == "/__harness/log" && req.method == "GET" -> logResult(ctx)
                path == "/__harness/sign" && req.method == "GET" -> SignedUrl.issue(ctx, req)
                else -> jsonError(
                    404, "unknown_harness_endpoint",
                    "unknown harness endpoint '$path'",
                )
            }
        }
        if (path == "/redirect-chain/step2") {
            return RedirectChain.handle(ctx, req)
        }
        val segments = path.split('/').filter { it.isNotEmpty() }
        if (segments.size != 2) {
            return jsonError(404, "not_found", "no such path '$path'")
        }
        val (scenarioName, file) = segments
        val scenario = ctx.registry.lookup(scenarioName)
            ?: return unknownScenario(ctx, scenarioName)
        if (file != "file.bin") {
            return jsonError(
                404, "file_not_found",
                "only file.bin is served, not '$file'",
                scenario = scenarioName,
            )
        }
        return scenario.handler(ctx, req)
    }

    private fun logResult(ctx: ServeContext): ServeResult {
        val json = ctx.log.toJson()
        return ServeResult(
            status = 200,
            headers = linkedMapOf("Content-Type" to "application/json"),
            body = Body.Raw(json.toByteArray(Charsets.UTF_8)),
            scenario = null,
        )
    }

    private fun unknownScenario(ctx: ServeContext, name: String): ServeResult {
        val known = ctx.registry.knownNames()
            .joinToString(prefix = "[", postfix = "]") { RequestLog.jsonString(it) }
        return jsonError(
            status = 404,
            code = "unknown_scenario",
            message = "unknown scenario '$name'",
            extraJson = "\"scenario\":${RequestLog.jsonString(name)},\"known\":$known",
        )
    }
}
