package com.dreamsofts.neodm.harness.scenarios

import com.dreamsofts.neodm.harness.Body
import com.dreamsofts.neodm.harness.HarnessRequest
import com.dreamsofts.neodm.harness.RangeSupport
import com.dreamsofts.neodm.harness.ServeContext
import com.dreamsofts.neodm.harness.ServeResult
import com.dreamsofts.neodm.harness.jsonError
import com.dreamsofts.neodm.harness.serveRanged

/**
 * Phase 5.5 (T131): the short-expiry playlist scenario for SC-5.5
 * (expire mid-download → re-resolve → resume; the byte count proves
 * no full re-download).
 *
 * One EXTRA scenario (registered via `extraScenarios` in `Main.kt`),
 * never in `ScenarioRegistry.FIRST_LIST` — `EXPECTED_COUNT` stays 28
 * and `ScenariosDocTest` still passes. Its SCENARIOS.md entry lives
 * under the `###` "Extension scenarios" section.
 *
 * The manifest (`/signed-playlist/playlist.m3u8`) is stable — it is
 * the page URL, not a signed link — but the segment URLs it carries
 * are signed with a short expiry (`?gen=<n>&exp=<epoch-ms>`). The
 * first manifest fetch (generation 1) staggers the expiries:
 * segments 0–1 expire 1500 ms after the fetch, segments 2–3 after
 * 500 ms. Every segment request sleeps 1000 ms before the expiry is
 * checked, so segments 0–1 are served (checked at ~1000 ms, inside
 * their 1500 ms) and segments 2–3 answer 410 (checked at ~1000 ms,
 * past their 500 ms) — the expiry lands mid-download, after the
 * download started and before it finished, exactly as a real
 * signature boundary does when a download spans it.
 *
 * The staggered expiry is a test artifact, stated plainly: a real
 * signed-URL service gives every segment the same expiry, and a
 * download spans the boundary when its later segments start after
 * it (a slow network, a large playlist). Here the stagger + the
 * 1 s serve delay deterministically reproduce that span on
 * localhost, where four 188-byte segments would otherwise complete
 * in milliseconds.
 *
 * A re-fetch of the manifest (generation ≥ 2 — the engine's refresh)
 * issues fresh signatures with a 60 s expiry for every segment, so
 * the resumed segments serve. A generation-1 segment re-requested
 * after its expiry 410s again (the signature is spent, not renewed
 * by asking again).
 *
 * Single-use per harness process (the generation counter is process-
 * global, like the `enc3` first-request sleep in `ManifestScenarios`):
 * the SC-5.5 test is the only fetcher of this manifest in a gate run,
 * and the gate restarts the harness fresh per run. A retry of the
 * test against the same harness process would see generation ≥ 2
 * (no stagger) and must restart the harness first.
 *
 * Segment bodies are the 188-byte TS placeholder (the sync byte) —
 * the gate checks re-resolution + segment accounting, not decoding.
 */
object SignedPlaylistScenarios {

    const val PLAYLIST_PATH: String = "/signed-playlist/playlist.m3u8"

    /** First-generation expiries per segment index (ms after the manifest fetch). */
    private val FIRST_GEN_EXPIRY_MS = longArrayOf(1500, 1500, 500, 500)

    /** The expiry a re-resolved manifest issues (ms after the re-fetch). */
    private const val REFRESHED_EXPIRY_MS: Long = 60_000

    /** The serve delay per segment request (ms) — spans the boundary. */
    private const val SERVE_DELAY_MS: Long = 1_000

    /** Manifest-fetch generation (1 = first fetch, 2+ = refreshes). */
    private val generation = java.util.concurrent.atomic.AtomicInteger(0)

    fun signedPlaylist(): Scenario = Scenario(
        name = "signed-playlist",
        handler = { ctx, req -> handle(ctx, req) },
        serverBehavior = "GET $PLAYLIST_PATH answers a 4-segment media " +
            "playlist with signed segment URLs (generation 1 staggers " +
            "the expiries: seg0/seg1 +1500 ms, seg2/seg3 +500 ms; a " +
            "re-fetch issues a 60 s expiry). Each segment request sleeps " +
            "1000 ms, then answers 410 past its expiry or the 188-byte " +
            "placeholder inside it.",
        expectedEngineBehavior = "Segments 0–1 complete; segments 2–3 " +
            "answer 410 mid-download → the extractor re-resolves the " +
            "manifest → the engine updates the expired segments' URLs " +
            "and resumes from the stopped segment (no full re-download).",
        usedByPhase = "Phase 5.5 re-resolution (SC-5.5)",
    )

    fun handle(ctx: ServeContext, req: HarnessRequest): ServeResult {
        return when (req.path) {
            PLAYLIST_PATH -> textResult(playlist(), "application/vnd.apple.mpegurl")
            else -> when {
                req.path.startsWith("/signed-playlist/") && req.path.endsWith(".ts") ->
                    serveSegment(ctx, req)
                else -> jsonError(
                    status = 404,
                    code = "not_found",
                    message = "no such path '${req.path}'",
                    scenario = "signed-playlist",
                )
            }
        }
    }

    private fun playlist(): String {
        val gen = generation.incrementAndGet()
        val now = System.currentTimeMillis()
        val lines = StringBuilder("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:6\n#EXT-X-MEDIA-SEQUENCE:0\n")
        for (index in 0 until 4) {
            val expiry = if (gen == 1) now + FIRST_GEN_EXPIRY_MS[index] else now + REFRESHED_EXPIRY_MS
            lines.append("#EXTINF:6.0,\n")
            lines.append("seg$index.ts?gen=$gen&exp=$expiry\n")
        }
        lines.append("#EXT-X-ENDLIST\n")
        return lines.toString()
    }

    private fun serveSegment(ctx: ServeContext, req: HarnessRequest): ServeResult {
        // The serve delay spans the signature boundary (see the KDoc).
        Thread.sleep(SERVE_DELAY_MS)
        val expiry = req.query["exp"]?.toLongOrNull()
        if (expiry != null && System.currentTimeMillis() > expiry) {
            return jsonError(
                status = 410,
                code = "link_expired",
                message = "the signed segment URL expired",
                scenario = "signed-playlist",
            )
        }
        return rangedBytes(ctx, req, tsPlaceholder(), "video/mp2t")
    }

    private fun textResult(text: String, contentType: String): ServeResult = ServeResult(
        status = 200,
        headers = linkedMapOf("Content-Type" to contentType),
        body = Body.Raw(text.toByteArray(Charsets.UTF_8)),
        scenario = "signed-playlist",
    )

    private fun rangedBytes(
        ctx: ServeContext,
        req: HarnessRequest,
        bytes: ByteArray,
        contentType: String,
    ): ServeResult {
        val etag = RangeSupport.strongEtag(bytes.size.toLong(), 1)
        return serveRanged(
            ctx = ctx,
            req = req,
            scenario = "signed-playlist",
            size = bytes.size.toLong(),
            etag = etag,
            ifRangeEtag = etag,
            extraHeaders = mapOf("Content-Type" to contentType),
            sliceBody = { range ->
                Body.Raw(bytes.sliceArray(range.start.toInt()..range.endInclusive.toInt()))
            },
            fullBody = Body.Raw(bytes),
        )
    }

    /** Small placeholder segment body (188 bytes, TS sync byte). */
    private fun tsPlaceholder(): ByteArray = ByteArray(188) { 0x47 }
}
