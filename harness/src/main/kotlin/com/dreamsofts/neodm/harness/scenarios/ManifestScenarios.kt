package com.dreamsofts.neodm.harness.scenarios

import com.dreamsofts.neodm.harness.Body
import com.dreamsofts.neodm.harness.HarnessRequest
import com.dreamsofts.neodm.harness.RangeSupport
import com.dreamsofts.neodm.harness.ServeContext
import com.dreamsofts.neodm.harness.ServeResult
import com.dreamsofts.neodm.harness.jsonError
import com.dreamsofts.neodm.harness.serveRanged

/**
 * Phase 5.2 (T110): the harness manifest scenarios for SC-5.2/SC-5.3.
 *
 * Two EXTRA scenarios (registered via `extraScenarios` in `Main.kt`),
 * never in `ScenarioRegistry.FIRST_LIST` — `EXPECTED_COUNT` stays 28
 * and `ScenariosDocTest` still passes. Their SCENARIOS.md entries live
 * under the `###` "Extension scenarios" section.
 *
 * - `hls-manifests`: multi-variant master + 720p media (MAP +
 *   BYTERANGE) + live-style (no ENDLIST) + AES-128 (key rotation) +
 *   byterange playlists. Segment URLs are relative, so they resolve
 *   against the manifest URL on whatever host the harness runs on.
 * - `dash-manifests`: SegmentTemplate MPD + SegmentTimeline/CMAF MPD.
 *
 * Segment bodies are small placeholders (188-byte TS with the sync
 * byte, like `MediaScenarios.hlsSegmentResult`; short zeroed bytes
 * for init / fMP4). The gate checks parsing, download, and segment
 * accounting — NOT segment decoding. Real-media proof (remux → plays)
 * is Chunk 2's T113 question: if the gate needs valid media bytes,
 * a committed minimal media fixture replaces the placeholders (see
 * `logs/compile-5-2.md`); the placeholders are never claimed as
 * playable media.
 *
 * Phase 5.3 (T113): the AES-128 segments (`enc0`–`enc3`) are
 * encrypted at serve time (AES-CBC/PKCS5Padding, `segmentBytes`), so
 * the engine's decrypt path is exercised for real; the published
 * file must equal the plaintexts concatenated. The last AES segment
 * (`enc3`) answers slowly once per manifest fetch, so the
 * pause/resume leg can pause mid-download deterministically.
 * Follow-up (Phase 5 gate, 2026-11-29): the sleep used to fire on
 * the FIRST request in the harness process only, so whichever test
 * fetched `enc3` first (the AES completes leg) consumed it and the
 * pause leg's download finished in ~200 ms before `pause()` could
 * land — `pause()` is a no-op on a COMPLETED row, so the leg timed
 * out waiting for PAUSED. One slow slot per manifest fetch gives
 * every test its own slow window.
 *
 * The AES key files are fixed 16-byte test constants, never secrets.
 */
object ManifestScenarios {

    const val MASTER_PATH: String = "/manifests/master.m3u8"
    const val MEDIA_720P_PATH: String = "/manifests/720p.m3u8"
    const val MEDIA_1080P_PATH: String = "/manifests/1080p.m3u8"
    const val MEDIA_480P_PATH: String = "/manifests/480p.m3u8"
    const val AUDIO_PATH: String = "/manifests/audio/en.m3u8"
    const val LIVE_PATH: String = "/manifests/live.m3u8"
    const val AES128_PATH: String = "/manifests/aes128.m3u8"
    const val BYTERANGE_PATH: String = "/manifests/byterange.m3u8"
    const val DASH_TEMPLATE_PATH: String = "/manifests/manifest.mpd"
    const val DASH_TIMELINE_PATH: String = "/manifests/timeline.mpd"
    const val KEY1_PATH: String = "/manifests/key1.bin"
    const val KEY2_PATH: String = "/manifests/key2.bin"

    fun hlsManifests(): Scenario = Scenario(
        name = "hls-manifests",
        handler = { ctx, req -> handle(ctx, req) },
        serverBehavior = "GET $MASTER_PATH answers a multi-variant master " +
            "(1080p/720p/480p + audio). GET $MEDIA_720P_PATH answers a media " +
            "playlist (MAP + BYTERANGE). GET $LIVE_PATH answers a live-style " +
            "playlist (no ENDLIST). GET $AES128_PATH answers an AES-128 " +
            "playlist with key rotation ($KEY1_PATH / $KEY2_PATH). GET " +
            "$BYTERANGE_PATH answers a byterange playlist. Segments serve " +
            "small range-aware placeholder bodies.",
        expectedEngineBehavior = "The extractor parses each manifest; the " +
            "engine downloads the picked variant's segments (pause/resume " +
            "re-fetches only unfinished segments).",
        usedByPhase = "Phase 5.2/5.3 HLS parsing + playlist download (SC-5.2/SC-5.3)",
    )

    fun dashManifests(): Scenario = Scenario(
        name = "dash-manifests",
        handler = { ctx, req -> handle(ctx, req) },
        serverBehavior = "GET $DASH_TEMPLATE_PATH answers a SegmentTemplate " +
            "MPD (video v720/v480 + audio a128). GET $DASH_TIMELINE_PATH " +
            "answers a SegmentTimeline/CMAF MPD. Init + media segments serve " +
            "small range-aware placeholder bodies.",
        expectedEngineBehavior = "The extractor parses the MPD; the engine " +
            "downloads the picked representation's segments (+ audio).",
        usedByPhase = "Phase 5.2/5.3 DASH parsing + playlist download (SC-5.2/SC-5.3)",
    )

    fun handle(ctx: ServeContext, req: HarnessRequest): ServeResult {
        return when (req.path) {
            MASTER_PATH -> textResult(masterPlaylist(), "application/vnd.apple.mpegurl")
            MEDIA_720P_PATH -> textResult(media720pPlaylist(), "application/vnd.apple.mpegurl")
            MEDIA_1080P_PATH -> textResult(smallMediaPlaylist("hi"), "application/vnd.apple.mpegurl")
            MEDIA_480P_PATH -> textResult(smallMediaPlaylist("lo"), "application/vnd.apple.mpegurl")
            AUDIO_PATH -> textResult(smallMediaPlaylist("au"), "application/vnd.apple.mpegurl")
            LIVE_PATH -> textResult(livePlaylist(), "application/vnd.apple.mpegurl")
            AES128_PATH -> {
                // Each manifest fetch arms one slow enc3 first-request
                // (see claimSlowSlot) — the pause leg's deterministic
                // window.
                aesManifestFetches.incrementAndGet()
                textResult(aes128Playlist(), "application/vnd.apple.mpegurl")
            }
            BYTERANGE_PATH -> textResult(byterangePlaylist(), "application/vnd.apple.mpegurl")
            DASH_TEMPLATE_PATH -> textResult(dashTemplate(), "application/dash+xml")
            DASH_TIMELINE_PATH -> textResult(dashTimeline(), "application/dash+xml")
            KEY1_PATH -> rangedBytes(ctx, req, KEY1_BYTES, "application/octet-stream")
            KEY2_PATH -> rangedBytes(ctx, req, KEY2_BYTES, "application/octet-stream")
            else -> when {
                req.path.startsWith("/manifests/") && req.path.endsWith(".ts") -> {
                    // Phase 5.3 (T113, follow-up fix): the last AES segment
                    // answers slowly once per manifest fetch, so the test can
                    // pause mid-download deterministically (the other
                    // segments are 188 bytes on localhost — the whole
                    // download would otherwise complete before a pause
                    // lands). Later requests answer at full speed.
                    // Harness-fix (2026-11-29): the delay is a non-blocking
                    // ServeResult.delayBeforeResponseMs — the Ktor adapter
                    // suspends with delay() instead of blocking the
                    // event-loop thread. A Thread.sleep here delayed one
                    // key fetch per run by ~3 s (the key request lands on
                    // the sleeping thread) and collapsed the pause window
                    // to milliseconds, which made the pause leg flaky.
                    val slow = req.path.endsWith("/enc3.ts") && claimSlowSlot()
                    rangedBytes(ctx, req, segmentBytes(req.path), "video/mp2t")
                        .copy(delayBeforeResponseMs = if (slow) ENC3_SLOW_MS else 0)
                }
                req.path.startsWith("/manifests/") &&
                    (req.path.endsWith(".m4v") || req.path.endsWith(".m4a") || req.path.endsWith(".mp4")) ->
                    rangedBytes(ctx, req, ByteArray(64), "video/mp4")
                else -> jsonError(
                    status = 404,
                    code = "not_found",
                    message = "no such path '${req.path}'",
                    scenario = "manifests",
                )
            }
        }
    }

    private fun textResult(text: String, contentType: String): ServeResult = ServeResult(
        status = 200,
        headers = linkedMapOf("Content-Type" to contentType),
        body = Body.Raw(text.toByteArray(Charsets.UTF_8)),
        scenario = "manifests",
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
            scenario = "manifests",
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

    /**
     * Phase 5.3 (T113): the AES-128 key files — fixed 16-byte test
     * constants, never secrets. The same bytes the engine fetches as
     * the keys, so the test's expected plaintext is well-defined.
     */
    private val KEY1_BYTES = ByteArray(16) { (it + 1).toByte() }
    private val KEY2_BYTES = ByteArray(16) { (it + 0x11).toByte() }

    /** Manifest fetches of the AES playlist — each one arms one slow enc3 first-request. */
    private val aesManifestFetches = java.util.concurrent.atomic.AtomicInteger(0)

    /** Non-blocking slow-response delay (ms) for the claimed enc3 slot. */
    private const val ENC3_SLOW_MS = 3_000L

    /** Slow enc3 sleeps already granted — never exceeds [aesManifestFetches]. */
    private val slowSleepsGranted = java.util.concurrent.atomic.AtomicInteger(0)

    /**
     * Atomically claims one slow slot if a manifest fetch has armed one.
     * Returns true when the caller should answer slowly; false answers
     * at full speed. The CAS loop keeps two parallel enc3 requests from
     * claiming the same slot.
     */
    private fun claimSlowSlot(): Boolean {
        while (true) {
            val granted = slowSleepsGranted.get()
            if (granted >= aesManifestFetches.get()) return false
            if (slowSleepsGranted.compareAndSet(granted, granted + 1)) return true
        }
    }

    /**
     * Phase 5.3 (T113): the body for one `.ts` segment. Plain segments
     * serve the placeholder; the AES segments (`enc0`–`enc3`) serve the
     * placeholder encrypted at serve time (AES-CBC/PKCS5Padding) with
     * the key/IV mapping the `aes128.m3u8` manifest states: enc0/enc1
     * use key1 + the explicit IV `0x...01`; enc2/enc3 use key2 + the
     * media-sequence-derived IVs (`0x...02` / `0x...03`). The engine
     * decrypts them; the published file must equal the plaintexts
     * concatenated — the real decrypt proof.
     */
    private fun segmentBytes(path: String): ByteArray {
        val name = path.substringAfterLast("/")
        val (key, iv) = when (name) {
            "enc0.ts", "enc1.ts" -> KEY1_BYTES to ivBytes(1)
            "enc2.ts" -> KEY2_BYTES to ivBytes(2)
            "enc3.ts" -> KEY2_BYTES to ivBytes(3)
            else -> return tsPlaceholder()
        }
        val cipher = javax.crypto.Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(
            javax.crypto.Cipher.ENCRYPT_MODE,
            javax.crypto.spec.SecretKeySpec(key, "AES"),
            javax.crypto.spec.IvParameterSpec(iv),
        )
        return cipher.doFinal(tsPlaceholder())
    }

    /** A media-sequence number as a 16-byte big-endian IV. */
    private fun ivBytes(sequence: Long): ByteArray {
        val iv = ByteArray(16)
        for (i in 0 until 8) iv[15 - i] = ((sequence ushr (8 * i)) and 0xFF).toByte()
        return iv
    }

    private fun masterPlaylist(): String = """
        #EXTM3U
        #EXT-X-VERSION:3
        #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="audio",LANGUAGE="en",NAME="English",DEFAULT=YES,AUTOSELECT=YES,URI="audio/en.m3u8"
        #EXT-X-STREAM-INF:BANDWIDTH=5000000,RESOLUTION=1920x1080,CODECS="avc1.640028,mp4a.40.2",AUDIO="audio"
        1080p.m3u8
        #EXT-X-STREAM-INF:BANDWIDTH=2800000,RESOLUTION=1280x720,CODECS="avc1.64001f,mp4a.40.2",AUDIO="audio"
        720p.m3u8
        #EXT-X-STREAM-INF:BANDWIDTH=1400000,RESOLUTION=854x480,CODECS="avc1.64001e,mp4a.40.2",AUDIO="audio"
        480p.m3u8
    """.trimIndent()

    private fun media720pPlaylist(): String = """
        #EXTM3U
        #EXT-X-VERSION:4
        #EXT-X-TARGETDURATION:6
        #EXT-X-MEDIA-SEQUENCE:0
        #EXT-X-MAP:URI="init.mp4",BYTERANGE="720@0"
        #EXTINF:6.0,
        seg0.ts
        #EXTINF:6.0,
        seg1.ts
        #EXT-X-BYTERANGE:75232@0
        #EXTINF:6.0,
        file.ts
        #EXT-X-BYTERANGE:75232@75232
        #EXTINF:6.0,
        file.ts
        #EXTINF:5.5,
        seg4.ts
        #EXT-X-ENDLIST
    """.trimIndent()

    /** Two-segment media playlist (1080p/480p variants + audio rendition). */
    private fun smallMediaPlaylist(prefix: String): String = """
        #EXTM3U
        #EXT-X-VERSION:3
        #EXT-X-TARGETDURATION:6
        #EXT-X-MEDIA-SEQUENCE:0
        #EXTINF:6.0,
        ${prefix}0.ts
        #EXTINF:6.0,
        ${prefix}1.ts
        #EXT-X-ENDLIST
    """.trimIndent()

    private fun livePlaylist(): String = """
        #EXTM3U
        #EXT-X-VERSION:3
        #EXT-X-TARGETDURATION:6
        #EXT-X-MEDIA-SEQUENCE:120
        #EXTINF:6.0,
        live120.ts
        #EXTINF:6.0,
        live121.ts
        #EXTINF:6.0,
        live122.ts
        #EXTINF:6.0,
        live123.ts
    """.trimIndent()

    private fun aes128Playlist(): String = """
        #EXTM3U
        #EXT-X-VERSION:3
        #EXT-X-TARGETDURATION:6
        #EXT-X-MEDIA-SEQUENCE:0
        #EXT-X-KEY:METHOD=AES-128,URI="key1.bin",IV=0x00000000000000000000000000000001
        #EXTINF:6.0,
        enc0.ts
        #EXTINF:6.0,
        enc1.ts
        #EXT-X-KEY:METHOD=AES-128,URI="key2.bin"
        #EXTINF:6.0,
        enc2.ts
        #EXTINF:6.0,
        enc3.ts
        #EXT-X-ENDLIST
    """.trimIndent()

    private fun byterangePlaylist(): String = """
        #EXTM3U
        #EXT-X-VERSION:4
        #EXT-X-TARGETDURATION:10
        #EXT-X-MEDIA-SEQUENCE:0
        #EXT-X-BYTERANGE:188000@0
        #EXTINF:10.0,
        media.ts
        #EXT-X-BYTERANGE:188000@188000
        #EXTINF:10.0,
        media.ts
        #EXT-X-BYTERANGE:94000@376000
        #EXTINF:10.0,
        media.ts
        #EXT-X-ENDLIST
    """.trimIndent()

    private fun dashTemplate(): String = """
        <?xml version="1.0" encoding="UTF-8"?>
        <MPD xmlns="urn:mpeg:dash:schema:mpd:2011" type="static" mediaPresentationDuration="PT30S" minBufferTime="PT1.5S">
          <Period id="0" duration="PT30S">
            <AdaptationSet id="1" mimeType="video/mp4" contentType="video">
              <SegmentTemplate timescale="1000" duration="6000" initialization="init-${'$'}RepresentationID${'$'}.m4v" media="seg-${'$'}RepresentationID${'$'}-${'$'}Number${'$'}.m4v" startNumber="0"/>
              <Representation id="v720" bandwidth="2800000" codecs="avc1.64001f" width="1280" height="720"/>
              <Representation id="v480" bandwidth="1400000" codecs="avc1.64001e" width="854" height="480"/>
            </AdaptationSet>
            <AdaptationSet id="2" mimeType="audio/mp4" contentType="audio">
              <SegmentTemplate timescale="1000" duration="6000" initialization="init-${'$'}RepresentationID${'$'}.m4a" media="seg-${'$'}RepresentationID${'$'}-${'$'}Number${'$'}.m4a" startNumber="0"/>
              <Representation id="a128" bandwidth="128000" codecs="mp4a.40.2" audioSamplingRate="48000"/>
            </AdaptationSet>
          </Period>
        </MPD>
    """.trimIndent()

    private fun dashTimeline(): String = """
        <?xml version="1.0" encoding="UTF-8"?>
        <MPD xmlns="urn:mpeg:dash:schema:mpd:2011" type="static" mediaPresentationDuration="PT24S" minBufferTime="PT1.5S">
          <Period id="0" duration="PT24S">
            <AdaptationSet id="1" mimeType="video/mp4" contentType="video">
              <SegmentTemplate timescale="1000" initialization="init-v720.m4v" media="seg-v720-${'$'}Time${'$'}.m4v">
                <SegmentTimeline>
                  <S t="0" d="6000" r="3"/>
                </SegmentTimeline>
              </SegmentTemplate>
              <Representation id="v720" bandwidth="2800000" codecs="avc1.64001f" width="1280" height="720"/>
            </AdaptationSet>
            <AdaptationSet id="2" mimeType="audio/mp4" contentType="audio">
              <SegmentTemplate timescale="1000" initialization="init-a128.m4a" media="seg-a128-${'$'}Time${'$'}.m4a">
                <SegmentTimeline>
                  <S t="0" d="6000" r="1"/>
                  <S d="6000" r="1"/>
                </SegmentTimeline>
              </SegmentTemplate>
              <Representation id="a128" bandwidth="128000" codecs="mp4a.40.2" audioSamplingRate="48000"/>
            </AdaptationSet>
          </Period>
        </MPD>
    """.trimIndent()
}
