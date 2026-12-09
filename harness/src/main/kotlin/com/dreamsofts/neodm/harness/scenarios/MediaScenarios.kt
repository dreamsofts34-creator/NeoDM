package com.dreamsofts.neodm.harness.scenarios

import com.dreamsofts.neodm.harness.Body
import com.dreamsofts.neodm.harness.HarnessRequest
import com.dreamsofts.neodm.harness.ServeContext
import com.dreamsofts.neodm.harness.ServeResult
import com.dreamsofts.neodm.harness.jsonError
import com.dreamsofts.neodm.harness.serveDeterministic

/**
 * Phase 4.2 (T035): the cookie-gated page for SC-4.3.
 *
 * Shared file (created by lane 4A, T035): later lanes append their
 * scenarios here — do not create a second media file.
 *
 * The scenario is an EXTRA (registered via `extraScenarios` in
 * `Main.kt`), never in `ScenarioRegistry.FIRST_LIST` — `EXPECTED_COUNT`
 * stays 28 and `ScenariosDocTest` still passes. Its SCENARIOS.md
 * entry lives under the `###` "Extension scenarios" section (the doc
 * test counts only `## <name>` headings matching `[a-z0-9-]+`).
 *
 * Why two paths: the page is the login step. A browser (or any
 * client) GETs `/cookie-gated-page/page`, which answers 200 HTML with
 * `Set-Cookie: neodm-session=gate-ok; Path=/cookie-gated-page`, and a
 * link to `/cookie-gated-page/file.bin`. The file answers 200/206
 * (deterministic bytes, strong ETag) only when the request carries
 * that session cookie — otherwise 403 `{"error":"forbidden",
 * "reason":"missing session cookie"}`. That is the whole proof:
 * without the session the engine 403s (the honest behaviour until
 * the Phase 3.6 store exists); with it the download completes.
 *
 * The session token is a fixed harness test token, never a real
 * credential. The cookie value is never written to the request log
 * (the log records method/path/range/status/bytes only).
 *
 * `HarnessRequest.cookie` (added by this lane) is what makes the gate
 * possible: the request model previously carried no headers at all.
 * All three adapters populate it (Ktor, h2-only, tls-both).
 */
object MediaScenarios {

    /** The session cookie the page sets and the file requires. */
    const val SESSION_COOKIE: String = "neodm-session=gate-ok"

    const val PAGE_PATH: String = "/cookie-gated-page/page"
    const val FILE_PATH: String = "/cookie-gated-page/file.bin"

    fun cookieGatedPage(): Scenario = Scenario(
        name = "cookie-gated-page",
        handler = { ctx, req -> handle(ctx, req) },
        serverBehavior = "GET $PAGE_PATH answers 200 HTML with " +
            "`Set-Cookie: $SESSION_COOKIE; Path=/cookie-gated-page` " +
            "and a link to the file. GET $FILE_PATH answers 200/206 " +
            "deterministic bytes only with that session cookie; " +
            "without it, 403 `forbidden` / `missing session cookie`.",
        expectedEngineBehavior = "Without the session the engine " +
            "403s (the honest behaviour until the Phase 3.6 store " +
            "exists); with the session — captured through the browser " +
            "— the download completes and the hash matches.",
        usedByPhase = "Phase 4.2 download handoff (SC-4.3)",
    )

    fun handle(ctx: ServeContext, req: HarnessRequest): ServeResult {
        return when (req.path) {
            PAGE_PATH -> pageResult()
            FILE_PATH -> fileResult(ctx, req)
            else -> jsonError(
                status = 404,
                code = "not_found",
                message = "no such path '${req.path}'",
                scenario = "cookie-gated-page",
            )
        }
    }

    private fun pageResult(): ServeResult {
        val html = """
            <!doctype html>
            <html><head><meta charset="utf-8"><title>Cookie-gated page</title></head>
            <body>
            <p>This page sets a session cookie, then links the gated file.</p>
            <a href="/cookie-gated-page/file.bin">Download the gated file</a>
            </body></html>
        """.trimIndent()
        return ServeResult(
            status = 200,
            headers = linkedMapOf(
                "Content-Type" to "text/html; charset=utf-8",
                "Set-Cookie" to "$SESSION_COOKIE; Path=/cookie-gated-page",
            ),
            body = Body.Raw(html.toByteArray(Charsets.UTF_8)),
            scenario = "cookie-gated-page",
        )
    }

    private fun fileResult(ctx: ServeContext, req: HarnessRequest): ServeResult {
        val hasSession = req.cookie
            ?.split(';')
            ?.map { it.trim() }
            ?.contains(SESSION_COOKIE) == true
        if (!hasSession) {
            return jsonError(
                status = 403,
                code = "forbidden",
                message = "missing session cookie",
                scenario = "cookie-gated-page",
            )
        }
        return serveDeterministic(ctx, req, "cookie-gated-page")
    }
}
