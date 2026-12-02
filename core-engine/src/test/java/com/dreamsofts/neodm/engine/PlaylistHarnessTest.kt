package com.dreamsofts.neodm.engine

import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.data.HlsAesKey
import com.dreamsofts.neodm.data.HlsAesKeyStore
import com.dreamsofts.neodm.data.TransferKind
import com.dreamsofts.neodm.extractor.ExtractContext
import com.dreamsofts.neodm.extractor.ExtractResult
import com.dreamsofts.neodm.extractor.ExtractorLinkRefresh
import com.dreamsofts.neodm.extractor.GenericManifestExtractor
import com.dreamsofts.neodm.extractor.ManifestKind
import com.dreamsofts.neodm.extractor.MediaFlow
import com.dreamsofts.neodm.extractor.OkHttpManifestFetcher
import com.dreamsofts.neodm.extractor.ParseResult
import java.util.Base64
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

/**
 * Phase 5.3 playlist harness tests (spec 010 T113, FR-511/512/518–526,
 * contracts §10): the real-harness legs — an HLS AES-128 playlist
 * downloads, decrypts, and publishes the plaintext join; pause
 * mid-download resumes re-fetching only unfinished segments (byte-
 * count proof via the harness request log); a DASH template playlist
 * downloads video + audio. Real-harness-only (the T017 precedent):
 * the embedded fake serves no manifest scenarios.
 *
 * The remux → plays leg is a documented device leg (Phase 8.2), not
 * faked here: the harness serves placeholder segment bodies, and
 * `MediaExtractor`/`MediaMuxer` are Android-only, so no JVM test can
 * prove "remux → plays". What this test proves is the JVM-provable
 * part: download → all segments DONE → the remux INPUT is byte-
 * identical to the served segments in order, init segments first
 * (the published file is that input). See `logs/compile-5-3.md`.
 *
 * Phase 5.5 (T131, SC-5.5): the short-expiry playlist — the manifest
 * is fetched twice (extract + refresh), segments 2–3 expire
 * mid-download (410), the extractor re-resolves, and the engine
 * resumes from the stopped segment. The request counts are the
 * byte-count proof: seg0/seg1 fetched once (no full re-download),
 * seg2/seg3 twice (once expired + once fresh). The kit is wired with
 * the real `ExtractorLinkRefresh` (the production refresher) so the
 * refresh leg exercises the real re-resolution path.
 *
 * Written now; executed once in the Phase 5 verification gate
 * (compile-check only in this chunk).
 */
class PlaylistHarnessTest {

    private var server: ScenarioServer? = null
    private var kit: EngineTestKit? = null

    @Before
    fun setUp() {
        server = HarnessEnv.create()
        // Real-harness-only: the embedded fake serves no manifest
        // scenarios (the T017 precedent — assumeTrue, not a failure).
        assumeTrue(server is RealHarness)
        // Phase 5.5 (T131): the kit is wired with the real extractor
        // refresher, so the short-expiry leg exercises the production
        // re-resolution path. Dormant for the other legs (invoked
        // only on a LINK_EXPIRED outcome, which they never produce).
        kit = EngineTestKit(
            server!!,
            linkRefresher = ExtractorLinkRefresh(
                GenericManifestExtractor(
                    OkHttpManifestFetcher(OkHttpClient()),
                ),
            ),
        )
    }

    @After
    fun tearDown() {
        kit?.close()
        server?.close()
        kit = null
        server = null
    }

    /** The manifest URL for [path] under the harness base. */
    private fun manifestUrl(path: String): String =
        server!!.url("manifests").removeSuffix("/file.bin") + path

    private fun extractor(): GenericManifestExtractor =
        GenericManifestExtractor(OkHttpManifestFetcher(kit!!.downloadClient as OkHttpClient))

    private suspend fun awaitStatus(
        id: Long,
        vararg statuses: DownloadStatus,
        timeoutMs: Long = 60_000,
    ) {
        withTimeout(timeoutMs) {
            while (true) {
                val row = kit!!.repository.get(id)
                if (row != null && row.status in statuses) return@withTimeout
                delay(50)
            }
        }
    }

    /** Same as [awaitStatus], for a kit other than the setUp kit. */
    private suspend fun awaitStatusOn(
        engineKit: EngineTestKit,
        id: Long,
        vararg statuses: DownloadStatus,
        timeoutMs: Long = 60_000,
    ) {
        withTimeout(timeoutMs) {
            while (true) {
                val row = engineKit.repository.get(id)
                if (row != null && row.status in statuses) return@withTimeout
                delay(50)
            }
        }
    }

    /** Fetches [url] once with the kit's client (the test's own read — not the engine's). */
    private fun fetchBytes(url: String): ByteArray {
        val client = kit!!.downloadClient as OkHttpClient
        val request = Request.Builder().url(url).build()
        client.newCall(request).execute().use { response ->
            check(response.isSuccessful) { "key fetch failed: ${response.code}" }
            return response.body!!.bytes()
        }
    }

    private fun requestCounts(logSizeBefore: Int): Map<String, Int> =
        server!!.log().drop(logSizeBefore)
            // Gate fix 2026-11-28: the harness log records the path
            // WITH its query string (pathWithQuery), and the signed
            // playlist's segment URLs carry ?gen=&exp= — group by the
            // last path segment stripped of its query, or a signed
            // segment counts as 0 ("seg0.ts?gen=2&exp=..." != "seg0.ts").
            .groupingBy { it.path.substringAfterLast("/").substringBefore("?") }
            .eachCount()

    @Test
    fun `hls aes playlist downloads decrypts and publishes the plaintext join`() = runBlocking {
        val logBefore = server!!.log().size
        val url = manifestUrl("/aes128.m3u8")
        val extracted = extractor().extract(url, ExtractContext())
        val success = extracted as? ExtractResult.Success
            ?: error("expected a successful extraction, got $extracted")
        assertEquals(1, success.manifests.size)
        val manifest = success.manifests.first()
        assertEquals(ManifestKind.HLS, manifest.kind)
        val parsed = when (
            val result = extractor().extractSegments(manifest, ExtractContext())
        ) {
            is ParseResult.Err -> error("extractSegments failed: ${result.reason}")
            is ParseResult.Ok -> result.value
        }
        assertEquals("the AES playlist has 4 segments", 4, parsed.segments.size)
        assertTrue("the AES playlist is finite", !parsed.isLive)
        val id = kit!!.engine.enqueue(
            MediaFlow.buildPlaylistRequest(
                result = success,
                manifest = manifest,
                segments = parsed.segments,
                fileNameOverride = "aes.ts",
            ),
        )
        awaitStatus(id, DownloadStatus.COMPLETED)
        val row = kit!!.repository.get(id)!!
        assertEquals(TransferKind.PLAYLIST, row.transferKind)
        val published = java.io.File(java.net.URI(row.publishedUri!!))
        // The published file is the remux INPUT: the decrypted segment
        // bytes in order (4 × 188-byte TS placeholders, 0x47 sync).
        val expected = ByteArray(4 * 188) { 0x47 }
        assertEquals(expected.size.toLong(), published.length())
        assertTrue(
            "the published bytes must equal the decrypted segments",
            published.readBytes().contentEquals(expected),
        )
        val counts = requestCounts(logBefore)
        listOf("enc0.ts", "enc1.ts", "enc2.ts", "enc3.ts").forEach { name ->
            assertEquals("$name fetched exactly once", 1, counts[name] ?: 0)
        }
        assertEquals("key1 fetched once per segment that uses it", 2, counts["key1.bin"] ?: 0)
        assertEquals("key2 fetched once per segment that uses it", 2, counts["key2.bin"] ?: 0)
    }

    @Test
    fun `pause mid-download resumes re-fetching only unfinished segments`() = runBlocking {
        val logBefore = server!!.log().size
        val url = manifestUrl("/aes128.m3u8")
        val extracted = extractor().extract(url, ExtractContext())
        val success = extracted as? ExtractResult.Success
            ?: error("expected a successful extraction, got $extracted")
        val manifest = success.manifests.first()
        val parsed = when (
            val result = extractor().extractSegments(manifest, ExtractContext())
        ) {
            is ParseResult.Err -> error("extractSegments failed: ${result.reason}")
            is ParseResult.Ok -> result.value
        }
        val id = kit!!.engine.enqueue(
            MediaFlow.buildPlaylistRequest(
                result = success,
                manifest = manifest,
                segments = parsed.segments,
                fileNameOverride = "aes.ts",
            ),
        )
        // enc3 answers slowly on its first request (3 s) — the other
        // three land DONE while it is still in flight.
        withTimeout(30_000) {
            while (kit!!.playlistSegmentDao.countDone(id) < 3) delay(25)
        }
        kit!!.engine.pause(id)
        awaitStatus(id, DownloadStatus.PAUSED)
        kit!!.engine.resume(id)
        awaitStatus(id, DownloadStatus.COMPLETED)
        val counts = requestCounts(logBefore)
        assertEquals("enc0 fetched exactly once", 1, counts["enc0.ts"] ?: 0)
        assertEquals("enc1 fetched exactly once", 1, counts["enc1.ts"] ?: 0)
        assertEquals("enc2 fetched exactly once", 1, counts["enc2.ts"] ?: 0)
        assertEquals("enc3 re-fetched once after resume", 2, counts["enc3.ts"] ?: 0)
        val row = kit!!.repository.get(id)!!
        val published = java.io.File(java.net.URI(row.publishedUri!!))
        assertTrue(
            "the published bytes must equal the decrypted segments",
            published.readBytes().contentEquals(ByteArray(4 * 188) { 0x47 }),
        )
    }

    @Test
    fun `dash template playlist downloads video plus audio`() = runBlocking {
        val logBefore = server!!.log().size
        val url = manifestUrl("/manifest.mpd")
        val extracted = extractor().extract(url, ExtractContext())
        val success = extracted as? ExtractResult.Success
            ?: error("expected a successful extraction, got $extracted")
        assertEquals("two video representations", 2, success.streams.size)
        val manifest = success.manifests.first()
        assertEquals(ManifestKind.DASH, manifest.kind)
        val video720 = success.streams.first { it.representationId == "v720" }
        val parsed = when (
            val result = extractor().extractSegments(
                manifest,
                ExtractContext(),
                video720.representationId,
            )
        ) {
            is ParseResult.Err -> error("extractSegments failed: ${result.reason}")
            is ParseResult.Ok -> result.value
        }
        // 5 video + 5 audio segments (30 s / 6 s each).
        assertEquals(10, parsed.segments.size)
        val id = kit!!.engine.enqueue(
            MediaFlow.buildPlaylistRequest(
                result = success,
                manifest = manifest,
                segments = parsed.segments,
                fileNameOverride = "dash.mp4",
            ),
        )
        awaitStatus(id, DownloadStatus.COMPLETED)
        val row = kit!!.repository.get(id)!!
        val published = java.io.File(java.net.URI(row.publishedUri!!))
        // The remux INPUT: the two distinct init segments (64 zero
        // bytes each) first, then the 10 media segments (64 zero bytes
        // each) — 12 × 64 = 768 bytes, all zeros.
        assertEquals(768, published.length())
        assertTrue(
            "the published bytes must be the joined segments",
            published.readBytes().all { it == 0.toByte() },
        )
        val counts = requestCounts(logBefore)
        assertEquals("video init fetched once", 1, counts["init-v720.m4v"] ?: 0)
        assertEquals("audio init fetched once", 1, counts["init-a128.m4a"] ?: 0)
        (0..4).forEach { n ->
            assertEquals("seg-v720-$n fetched once", 1, counts["seg-v720-$n.m4v"] ?: 0)
            assertEquals("seg-a128-$n fetched once", 1, counts["seg-a128-$n.m4a"] ?: 0)
        }
    }

    @Test
    fun `short-expiry playlist expires mid-download re-resolves and resumes`() = runBlocking {
        val logBefore = server!!.log().size
        // The signed playlist lives at /signed-playlist/, not under
        // /manifests/ — it has its own URL builder.
        val url = server!!.url("signed-playlist").removeSuffix("/file.bin") + "/playlist.m3u8"
        val extracted = extractor().extract(url, ExtractContext())
        val success = extracted as? ExtractResult.Success
            ?: error("expected a successful extraction, got $extracted")
        val manifest = success.manifests.first()
        val parsed = when (
            val result = extractor().extractSegments(manifest, ExtractContext())
        ) {
            is ParseResult.Err -> error("extractSegments failed: ${result.reason}")
            is ParseResult.Ok -> result.value
        }
        assertEquals("the signed playlist has 4 segments", 4, parsed.segments.size)
        val id = kit!!.engine.enqueue(
            MediaFlow.buildPlaylistRequest(
                result = success,
                manifest = manifest,
                segments = parsed.segments,
                fileNameOverride = "signed.ts",
            ),
        )
        awaitStatus(id, DownloadStatus.COMPLETED)
        val row = kit!!.repository.get(id)!!
        val published = java.io.File(java.net.URI(row.publishedUri!!))
        assertTrue(
            "the published bytes must equal the four segments",
            published.readBytes().contentEquals(ByteArray(4 * 188) { 0x47 }),
        )
        // The byte-count proof of no full re-download: the completed
        // segments were fetched once; the expired ones twice (once
        // expired + once fresh); the manifest twice (extract + refresh).
        val counts = requestCounts(logBefore)
        assertEquals("seg0 fetched exactly once (no full re-download)", 1, counts["seg0.ts"] ?: 0)
        assertEquals("seg1 fetched exactly once (no full re-download)", 1, counts["seg1.ts"] ?: 0)
        assertEquals("seg2 fetched once expired + once fresh", 2, counts["seg2.ts"] ?: 0)
        assertEquals("seg3 fetched once expired + once fresh", 2, counts["seg3.ts"] ?: 0)
        assertEquals("the manifest is fetched twice (extract + refresh)", 2, counts["playlist.m3u8"] ?: 0)
    }

    // ---- Spec 025 Batch F (UX-28): the stored HLS key wins ----

    /**
     * The stored key wins over the network fetch: the manifest's
     * segments are re-pointed at a key URI the harness does NOT
     * serve (404), and the real key bytes are stored under that
     * URI. The download can only complete from the store — and the
     * harness log proves the engine never even asked the network
     * for the key.
     *
     * Real-harness-only like the other legs (the fake serves no
     * manifest scenarios); skipped on this VM, proven on CI.
     */
    @Test
    fun `hls playlist with an unfetchable key URI completes from the stored key`() = runBlocking {
        val logBefore = server!!.log().size
        val url = manifestUrl("/aes128.m3u8")
        val extracted = extractor().extract(url, ExtractContext())
        val success = extracted as? ExtractResult.Success
            ?: error("expected a successful extraction, got $extracted")
        val manifest = success.manifests.first()
        val parsed = when (
            val result = extractor().extractSegments(manifest, ExtractContext())
        ) {
            is ParseResult.Err -> error("extractSegments failed: ${result.reason}")
            is ParseResult.Ok -> result.value
        }
        // The real key bytes (read once by this test, not by the
        // engine), stored under an unfetchable URI.
        val realKeyUri = parsed.segments.first { it.keyUri != null }.keyUri!!
        val keyBytes = fetchBytes(realKeyUri)
        assertEquals("the harness key is 16 bytes (AES-128)", 16, keyBytes.size)
        val storedUri = manifestUrl("/no-such-key.bin")
        val store = FakeHlsAesKeyStore(
            mapOf(
                storedUri to HlsAesKey(
                    keyUri = storedUri,
                    keyBase64 = Base64.getEncoder().encodeToString(keyBytes),
                    ivBase64 = null,
                    updatedAt = 1L,
                ),
            ),
        )
        val storeKit = EngineTestKit(
            server!!,
            linkRefresher = ExtractorLinkRefresh(
                GenericManifestExtractor(OkHttpManifestFetcher(OkHttpClient())),
            ),
            hlsAesKeyStore = store,
        )
        try {
            val segments = parsed.segments.map { it.copy(keyUri = storedUri) }
            val id = storeKit.engine.enqueue(
                MediaFlow.buildPlaylistRequest(
                    result = success,
                    manifest = manifest,
                    segments = segments,
                    fileNameOverride = "aes-stored.ts",
                ),
            )
            awaitStatusOn(storeKit, id, DownloadStatus.COMPLETED)
            val row = storeKit.repository.get(id)!!
            assertEquals(TransferKind.PLAYLIST, row.transferKind)
            val published = java.io.File(java.net.URI(row.publishedUri!!))
            assertTrue(
                "the published bytes must equal the decrypted segments",
                published.readBytes().contentEquals(ByteArray(4 * 188) { 0x47 }),
            )
            val counts = requestCounts(logBefore)
            assertEquals(
                "the engine never fetched the unfetchable key URI (the store answered)",
                0,
                counts["no-such-key.bin"] ?: 0,
            )
        } finally {
            storeKit.close()
        }
    }

    /** A fake [HlsAesKeyStore] backed by a fixed map (read-only). */
    private class FakeHlsAesKeyStore(private val keys: Map<String, HlsAesKey>) : HlsAesKeyStore {
        override suspend fun keyFor(keyUri: String): HlsAesKey? = keys[keyUri]
        override suspend fun allKeys(): List<HlsAesKey> = keys.values.toList()
        override suspend fun putKey(key: HlsAesKey): Boolean = false
        override suspend fun removeKey(keyUri: String) {}
        override suspend fun clear() {}
    }
}
