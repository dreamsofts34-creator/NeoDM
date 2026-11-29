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
 * Shared file (created by lane 4A, T035): lane 4B's T038 (SC-4.5
 * media pages) and T095 (500-image gallery) append their scenarios
 * here — do not create a second media file.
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

    /** Media pages (Phase 4.3, T038, SC-4.5). */
    const val DIRECT_MP4_PAGE_PATH: String = "/media-pages/direct"
    const val DIRECT_MP4_PATH: String = "/media-pages/clip.mp4"
    const val HLS_PAGE_PATH: String = "/media-pages/hls"
    const val HLS_PLAYLIST_PATH: String = "/media-pages/stream.m3u8"
    const val HLS_SEGMENT_0_PATH: String = "/media-pages/seg-0.ts"
    const val HLS_SEGMENT_1_PATH: String = "/media-pages/seg-1.ts"
    const val MSE_PAGE_PATH: String = "/media-pages/mse"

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
            DIRECT_MP4_PAGE_PATH -> directMp4PageResult()
            DIRECT_MP4_PATH -> serveDeterministic(ctx, req, "media-direct-mp4")
            HLS_PAGE_PATH -> hlsPageResult()
            HLS_PLAYLIST_PATH -> hlsPlaylistResult()
            HLS_SEGMENT_0_PATH, HLS_SEGMENT_1_PATH -> hlsSegmentResult(req)
            MSE_PAGE_PATH -> msePageResult()
            else -> jsonError(
                status = 404,
                code = "not_found",
                message = "no such path '${req.path}'",
                scenario = "cookie-gated-page",
            )
        }
    }

    /**
     * Direct-MP4 page (T038, SC-4.5): a page with a direct `.mp4` file.
     * The sniffer must observe the `.mp4` URL (VIDEO, direct file) and
     * the panel must offer it for download.
     */
    fun directMp4Page(): Scenario = Scenario(
        name = "media-direct-mp4",
        handler = { ctx, req -> handle(ctx, req) },
        serverBehavior = "GET $DIRECT_MP4_PAGE_PATH answers 200 HTML with a " +
            "<video> + link to $DIRECT_MP4_PATH. GET $DIRECT_MP4_PATH serves " +
            "deterministic bytes (range-capable).",
        expectedEngineBehavior = "The sniffer observes the .mp4 URL as VIDEO " +
            "(direct file); the panel lists it with type + size where known.",
        usedByPhase = "Phase 4.3 media sniffer (SC-4.5)",
    )

    /**
     * HLS page (T038, SC-4.5): a page whose media is a `.m3u8` playlist.
     * The sniffer must observe the playlist URL (PLAYLIST) and the panel
     * must route it to the extractor — never to the direct add-flow.
     * Segments (`.ts`) are player fragments, not panel entries.
     */
    fun hlsPage(): Scenario = Scenario(
        name = "media-hls",
        handler = { ctx, req -> handle(ctx, req) },
        serverBehavior = "GET $HLS_PAGE_PATH answers 200 HTML linking " +
            "$HLS_PLAYLIST_PATH. GET $HLS_PLAYLIST_PATH answers a small " +
            "EXTM3U playlist (two segments). Segments serve small raw bodies.",
        expectedEngineBehavior = "The sniffer observes the .m3u8 URL as " +
            "PLAYLIST; the panel routes it to the extractor.",
        usedByPhase = "Phase 4.3 media sniffer (SC-4.5)",
    )

    /**
     * MSE/blob page (T038, SC-4.5): a page that streams with an in-page
     * player (`MediaSource` + `blob:` URL). No direct media URL exists
     * anywhere on the page — the sniffer must observe nothing, and the
     * panel must state "nothing observable" with the reason + the
     * extractor suggestion (FR-419).
     */
    fun mseBlobPage(): Scenario = Scenario(
        name = "media-mse-blob",
        handler = { ctx, req -> handle(ctx, req) },
        serverBehavior = "GET $MSE_PAGE_PATH answers 200 HTML whose script " +
            "creates a MediaSource and a blob: URL. No fetchable media URL exists.",
        expectedEngineBehavior = "The sniffer observes nothing; the panel " +
            "states nothing-observable with the reason and suggests the extractor.",
        usedByPhase = "Phase 4.3 media sniffer (SC-4.5)",
    )

    private fun directMp4PageResult(): ServeResult {
        val html = """
            <!doctype html>
            <html><head><meta charset="utf-8"><title>Direct MP4</title></head>
            <body>
            <p>A page with a direct media file.</p>
            <video src="$DIRECT_MP4_PATH" controls></video>
            <a href="$DIRECT_MP4_PATH">Download clip.mp4</a>
            </body></html>
        """.trimIndent()
        return ServeResult(
            status = 200,
            headers = linkedMapOf("Content-Type" to "text/html; charset=utf-8"),
            body = Body.Raw(html.toByteArray(Charsets.UTF_8)),
            scenario = "media-direct-mp4",
        )
    }

    private fun hlsPageResult(): ServeResult {
        val html = """
            <!doctype html>
            <html><head><meta charset="utf-8"><title>HLS stream</title></head>
            <body>
            <p>A page whose media is an HLS playlist.</p>
            <video src="$HLS_PLAYLIST_PATH" controls></video>
            <a href="$HLS_PLAYLIST_PATH">Open the playlist</a>
            </body></html>
        """.trimIndent()
        return ServeResult(
            status = 200,
            headers = linkedMapOf("Content-Type" to "text/html; charset=utf-8"),
            body = Body.Raw(html.toByteArray(Charsets.UTF_8)),
            scenario = "media-hls",
        )
    }

    private fun hlsPlaylistResult(): ServeResult {
        val playlist = """
            #EXTM3U
            #EXT-X-VERSION:3
            #EXT-X-TARGETDURATION:10
            #EXT-X-MEDIA-SEQUENCE:0
            #EXTINF:10.0,
            $HLS_SEGMENT_0_PATH
            #EXTINF:10.0,
            $HLS_SEGMENT_1_PATH
            #EXT-X-ENDLIST
        """.trimIndent()
        return ServeResult(
            status = 200,
            headers = linkedMapOf("Content-Type" to "application/vnd.apple.mpegurl"),
            body = Body.Raw(playlist.toByteArray(Charsets.UTF_8)),
            scenario = "media-hls",
        )
    }

    private fun hlsSegmentResult(req: HarnessRequest): ServeResult {
        // Small placeholder segment bodies (188 bytes, TS sync byte).
        // The gate checks the sniffer observes the playlist, not segment
        // decoding — segments are never decoded here.
        val bytes = ByteArray(188) { 0x47 }
        return ServeResult(
            status = 200,
            headers = linkedMapOf("Content-Type" to "video/mp2t"),
            body = Body.Raw(bytes),
            scenario = "media-hls",
        )
    }

    private fun msePageResult(): ServeResult {
        val html = """
            <!doctype html>
            <html><head><meta charset="utf-8"><title>In-page player</title></head>
            <body>
            <p>This page streams with an in-page player (blob/MSE).</p>
            <script>
            const ms = new MediaSource();
            const url = URL.createObjectURL(ms);
            const v = document.createElement('video');
            v.src = url;
            document.body.appendChild(v);
            </script>
            </body></html>
        """.trimIndent()
        return ServeResult(
            status = 200,
            headers = linkedMapOf("Content-Type" to "text/html; charset=utf-8"),
            body = Body.Raw(html.toByteArray(Charsets.UTF_8)),
            scenario = "media-mse-blob",
        )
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
