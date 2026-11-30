package com.dreamsofts.neodm.harness

import com.dreamsofts.neodm.harness.scenarios.ManifestScenarios
import com.dreamsofts.neodm.harness.scenarios.MediaScenarios
import com.dreamsofts.neodm.harness.scenarios.RedirectChain
import com.dreamsofts.neodm.harness.scenarios.RedirectLoop
import com.dreamsofts.neodm.harness.scenarios.SignedPlaylistScenarios
import com.dreamsofts.neodm.harness.scenarios.SignedUrl

/**
 * Request dispatch (plan §Design 2, contracts/http-api.md): one routing
 * decision for every request, shared by the Ktor adapter and the raw-Netty
 * h2 adapter.
 *
 * - `/__harness/log` → the request log (FR-005); `/__harness/connections`
 *   → the TCP-accept log (FR-030); `/__harness/ftp-log` → the FTP
 *   command log (Phase 2.9, FR-908); `/__harness/proxy-log` → the
 *   proxy log (Phase 2.10, T055); `/__harness/sign` →
 *   signed-URL issuance; any other path under `/__harness/` → 404
 *   `unknown_harness_endpoint` (the prefix is reserved, never a scenario).
 * - `/redirect-chain/step2` → the redirect-chain handler (exempt from the
 *   `file.bin`-only rule).
 * - `/redirect-loop/loop` → the redirect-loop handler (exempt from the
 *   `file.bin`-only rule).
 * - `/cookie-gated-page/page` → the cookie-gated-page handler (exempt
 *   from the `file.bin`-only rule; the file itself is served by the
 *   normal `/{scenario}/{file}` route). Phase 4.2, T035.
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
                path == "/__harness/connections" && req.method == "GET" -> connectionsResult(ctx)
                path == "/__harness/ftp-log" && req.method == "GET" -> ftpLogResult(ctx)
                path == "/__harness/proxy-log" && req.method == "GET" -> proxyLogResult(ctx)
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
        if (path == "/redirect-loop/loop") {
            return RedirectLoop.handle(ctx, req)
        }
        if (path == "/cookie-gated-page/page") {
            return MediaScenarios.handle(ctx, req)
        }
        // Gate fix 2026-11-28: the Phase 5 manifest + signed-playlist
        // scenarios were registered in Main.kt (extraScenarios) but
        // never reachable — their handlers match on req.path
        // ("/manifests/..." / "/signed-playlist/...") while the
        // dispatcher below only serves "/<name>/file.bin". Same
        // precedent as /cookie-gated-page/page above: prefix routes
        // for the multi-path extension scenarios.
        if (path.startsWith("/manifests/")) {
            return ManifestScenarios.handle(ctx, req)
        }
        if (path.startsWith("/signed-playlist/")) {
            return SignedPlaylistScenarios.handle(ctx, req)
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

    private fun connectionsResult(ctx: ServeContext): ServeResult {
        val json = ctx.connections.toJson()
        return ServeResult(
            status = 200,
            headers = linkedMapOf("Content-Type" to "application/json"),
            body = Body.Raw(json.toByteArray(Charsets.UTF_8)),
            scenario = null,
        )
    }

    private fun ftpLogResult(ctx: ServeContext): ServeResult {
        val json = ctx.ftpLog.toJson()
        return ServeResult(
            status = 200,
            headers = linkedMapOf("Content-Type" to "application/json"),
            body = Body.Raw(json.toByteArray(Charsets.UTF_8)),
            scenario = null,
        )
    }

    /** Phase 2.10 (T055): `GET /__harness/proxy-log` → the proxy log as JSON. */
    private fun proxyLogResult(ctx: ServeContext): ServeResult {
        val json = ctx.proxyLog.toJson()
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
