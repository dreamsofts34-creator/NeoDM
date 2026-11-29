package com.dreamsofts.neodm.harness.scenarios

import com.dreamsofts.neodm.harness.Body
import com.dreamsofts.neodm.harness.RangeSupport
import com.dreamsofts.neodm.harness.ServeResult
import com.dreamsofts.neodm.harness.serveDeterministic
import com.dreamsofts.neodm.harness.serveRanged
import java.util.concurrent.atomic.AtomicInteger

/**
 * Network scenarios (Phase 2.11, FR-1106).
 *
 * The portal page bytes are the same literal as the fake harness's
 * mirror (`FakeHarness` "captive-portal" branch) — keep the two in sync:
 * the harness tests assert the published genuine-HTML file contains
 * "Wi-Fi sign-in required", and the transfer leg asserts the .part never
 * contains "Wi-Fi sign-in".
 */
object NetworkScenarios {

    /** The captive-portal sign-in page (a small static HTML document). */
    val PORTAL_HTML: String =
        "<!DOCTYPE html><html><head><title>Wi-Fi sign-in required</title></head>" +
            "<body><h1>Wi-Fi sign-in required</h1><p>Sign in to continue.</p></body></html>"

    private val PORTAL_BYTES: ByteArray
        get() = PORTAL_HTML.toByteArray(Charsets.UTF_8)

    private fun portalResult(): ServeResult = ServeResult(
        status = 200,
        headers = linkedMapOf(
            "Content-Type" to "text/html; charset=utf-8",
            // Deliberately no ETag / Last-Modified: a portal page is not
            // the file — it must never be a resumable validator.
            "Cache-Control" to "no-store",
        ),
        body = Body.Raw(PORTAL_BYTES),
        scenario = "captive-portal",
    )

    /**
     * `captive-portal` — a Wi-Fi captive portal that answers HTML where
     * the file was expected. Modes via `?mode=`:
     *
     * - `always` (default): the first request — probe included — gets
     *   the portal page; later requests get the real file. The portal
     *   "clears" by count, so the engine's park → resume cycle is
     *   provable without a control endpoint.
     * - `transfer`: the probe (`Range: bytes=0-0`) gets real file
     *   headers; the first transfer request gets the portal page; later
     *   requests get the real file. Proves the download-path detector
     *   (the probe already passed).
     * - `genuine-html`: every request answers the HTML document as the
     *   file itself — `Content-Type: text/html` with
     *   `Content-Disposition: attachment; filename="page.html"` — so a
     *   real `.html` download is provably not misread as a portal.
     *
     * Counts are closure state (same pattern as `rateLimited429`):
     * [ScenarioRegistry.build] creates fresh handler instances per
     * harness start, so a fresh harness is a fresh portal.
     */
    fun captivePortal(): Scenario {
        val alwaysServed = AtomicInteger(0)
        val transferPortalServed = AtomicInteger(0)
        return Scenario(
            name = "captive-portal",
            handler = { ctx, req ->
                when (req.query["mode"] ?: "always") {
                    "transfer" -> {
                        if (req.range == "bytes=0-0") {
                            // The probe: real file headers.
                            serveDeterministic(ctx, req, "captive-portal")
                        } else if (transferPortalServed.getAndIncrement() == 0) {
                            // The first transfer request: the portal page.
                            portalResult()
                        } else {
                            serveDeterministic(ctx, req, "captive-portal")
                        }
                    }
                    "genuine-html" -> {
                        // The HTML document IS the file: ranged serving
                        // over its bytes, with the HTML content type and
                        // a filename the engine derives as page.html.
                        val doc = PORTAL_BYTES
                        val etag = RangeSupport.strongEtag(doc.size.toLong(), 1)
                        serveRanged(
                            ctx = ctx,
                            req = req,
                            scenario = "captive-portal",
                            size = doc.size.toLong(),
                            etag = etag,
                            ifRangeEtag = etag,
                            extraHeaders = mapOf(
                                "Content-Type" to "text/html; charset=utf-8",
                                "Content-Disposition" to "attachment; filename=\"page.html\"",
                            ),
                            sliceBody = { range ->
                                Body.Raw(
                                    doc.copyOfRange(
                                        range.start.toInt(),
                                        (range.endInclusive + 1).toInt(),
                                    ),
                                )
                            },
                            fullBody = Body.Raw(doc),
                        )
                    }
                    else -> {
                        // Default: first request is the portal, then the
                        // real file (the portal "clears" by count).
                        if (alwaysServed.getAndIncrement() == 0) {
                            portalResult()
                        } else {
                            serveDeterministic(ctx, req, "captive-portal")
                        }
                    }
                }
            },
            serverBehavior = "Answers the captive-portal sign-in page " +
                "(200, text/html, no validators) where the file was " +
                "expected — at the probe in `always` mode, on the first " +
                "transfer request in `transfer` mode — then serves the " +
                "real deterministic file. `genuine-html` serves the HTML " +
                "document as the file itself, with filename page.html.",
            expectedEngineBehavior = "The HTML answer parks the download " +
                "in WAITING_NETWORK with reason CAPTIVE_PORTAL, notifies " +
                "the user, and never writes portal bytes to the .part; " +
                "once the portal clears the download resumes from its " +
                "offset. A genuine .html download completes normally.",
            usedByPhase = "Phase 2.11 captive-portal detection (T066)",
        )
    }
}
