package com.dreamsofts.neodm.engine

import com.dreamsofts.neodm.data.DownloadEntity
import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.data.SourceType
import com.dreamsofts.neodm.data.TransferKind
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Phase 5.5 re-resolution engine tests (spec 010 T130, FR-534–FR-538,
 * contracts §4.1–§4.2): the engine-side rule for a PLAYLIST row whose
 * segment URLs expired mid-download.
 *
 * - **Match** (the refreshed segments have the same URL paths):
 *   the engine updates the expired segments' URLs and resumes from
 *   the stopped segment — the already-downloaded segments are NOT
 *   re-fetched (their request count stays 1) and the published file
 *   is the four segments in order.
 * - **Mismatch** (a refreshed segment's path changed): that segment
 *   restarts (PENDING + temp deleted), the row's `errorReason` is
 *   `REFRESHED_FILE_CHANGED`, the untouched segments keep their
 *   bytes, and the published file carries the new segment's content.
 * - **Shape change** (a different segment count): the whole
 *   download restarts with the fresh segment table.
 * - **No fresh link** (the refresher returns null, or a link without
 *   segments): the row FAILs with LINK_EXPIRED and the refresher is
 *   called exactly once per expiry — at-most-once, no retry loop.
 *
 * The factory 410s the expired URLs (the signed-URL boundary); the
 * injected fake `LinkRefresher` answers with the fresh segment list
 * (no real extractor — the refresher itself is proven by
 * `ExtractorLinkRefreshTest` in `:feature-extractor` tests).
 *
 * Written now; executed once in the Phase 5 verification gate
 * (compile-check only in this chunk).
 */
class PlaylistRefreshTest {

    private var server: ScenarioServer? = null

    @Before
    fun setUp() {
        server = FakeHarness()
    }

    @After
    fun tearDown() {
        server?.close()
        server = null
    }

    private data class RefreshFixture(
        val kit: EngineTestKit,
        val downloadId: Long,
        val factory: PlaylistCallFactory,
    )

    private suspend fun awaitStatus(
        kit: EngineTestKit,
        id: Long,
        vararg statuses: DownloadStatus,
        timeoutMs: Long = 60_000,
    ) {
        withTimeout(timeoutMs) {
            while (true) {
                val row = kit.repository.get(id)
                if (row != null && row.status in statuses) return@withTimeout
                delay(50)
            }
        }
    }

    private suspend fun awaitRow(
        kit: EngineTestKit,
        id: Long,
        timeoutMs: Long = 60_000,
        predicate: (DownloadEntity) -> Boolean,
    ): DownloadEntity {
        return withTimeout(timeoutMs) {
            var found: DownloadEntity? = null
            while (found == null) {
                val row = kit.repository.get(id)
                if (row != null && predicate(row)) found = row else delay(50)
            }
            found
        }
    }

    private fun row(kit: EngineTestKit, id: Long): DownloadEntity {
        return runBlocking { kit.repository.get(id) }!!
    }

    private fun freshSegments(vararg urls: String): List<PlaylistSegmentInput> =
        urls.map { PlaylistSegmentInput(url = it) }

    private fun oldSegments(): List<PlaylistSegmentInput> = (0 until 4).map {
        PlaylistSegmentInput(
            url = "https://cdn.example.com/seg$it.ts?sig=old",
        )
    }

    /** Starts a 4-segment PLAYLIST run whose last two segments 410. */
    private suspend fun startExpiringPlaylist(refresher: LinkRefresher): RefreshFixture {
        val bodies = mutableMapOf<String, ByteArray>()
        oldSegments().forEachIndexed { index, input ->
            bodies[input.url] = ByteArray(188) { (index + 1).toByte() }
        }
        val factory = PlaylistCallFactory(
            bodies = bodies,
            expiredUrls = setOf(
                "https://cdn.example.com/seg2.ts?sig=old",
                "https://cdn.example.com/seg3.ts?sig=old",
            ),
        )
        val kit = EngineTestKit(
            server = server!!,
            downloadClientOverride = factory,
            linkRefresher = refresher,
        )
        val id = kit.engine.enqueue(
            EnqueueRequest(
                url = "https://cdn.example.com/playlist.m3u8",
                fileNameOverride = "playlist.ts",
                transferKind = TransferKind.PLAYLIST,
                segments = oldSegments(),
                sourceType = SourceType.EXTRACTOR,
            ),
        )
        return RefreshFixture(kit, id, factory)
    }

    @Test
    fun `matching refreshed segments resume from the stopped segment`() = runBlocking {
        val refresherCalls = AtomicInteger(0)
        val refresher = LinkRefresher { download ->
            refresherCalls.incrementAndGet()
            RefreshedLink(
                url = download.url,
                fileName = null,
                totalBytes = null,
                etag = null,
                segments = freshSegments(
                    "https://cdn.example.com/seg0.ts?sig=fresh",
                    "https://cdn.example.com/seg1.ts?sig=fresh",
                    "https://cdn.example.com/seg2.ts?sig=fresh",
                    "https://cdn.example.com/seg3.ts?sig=fresh",
                ),
            )
        }
        // Both the old and the fresh URLs must serve (the fresh
        // segments are the same files, re-signed).
        val bodies = mutableMapOf<String, ByteArray>()
        for (index in 0 until 4) {
            bodies["https://cdn.example.com/seg$index.ts?sig=old"] =
                ByteArray(188) { (index + 1).toByte() }
            bodies["https://cdn.example.com/seg$index.ts?sig=fresh"] =
                ByteArray(188) { (index + 1).toByte() }
        }
        val factory = PlaylistCallFactory(
            bodies = bodies,
            expiredUrls = setOf(
                "https://cdn.example.com/seg2.ts?sig=old",
                "https://cdn.example.com/seg3.ts?sig=old",
            ),
        )
        val kit = EngineTestKit(
            server = server!!,
            downloadClientOverride = factory,
            linkRefresher = refresher,
        )
        val id = kit.engine.enqueue(
            EnqueueRequest(
                url = "https://cdn.example.com/playlist.m3u8",
                fileNameOverride = "playlist.ts",
                transferKind = TransferKind.PLAYLIST,
                segments = oldSegments(),
                sourceType = SourceType.EXTRACTOR,
            ),
        )
        awaitStatus(kit, id, DownloadStatus.COMPLETED)
        val published = java.io.File(java.net.URI(row(kit, id).publishedUri!!))
        assertTrue("a completed file is expected", published.exists())
        val expected = ByteArray(188 * 4) { index -> ((index / 188) + 1).toByte() }
        assertArrayEquals(expected, published.readBytes())
        // No full re-download: the completed segments were fetched
        // exactly once; the expired ones once old (410) + once fresh.
        for (index in 0 until 2) {
            assertEquals(
                "seg$index (completed) must not be re-fetched",
                1,
                factory.requestCount("https://cdn.example.com/seg$index.ts?sig=old"),
            )
        }
        for (index in 2 until 4) {
            assertEquals(
                "seg$index (expired) is fetched once fresh",
                1,
                factory.requestCount("https://cdn.example.com/seg$index.ts?sig=fresh"),
            )
        }
        assertEquals("the refresher is called once per expiry", 1, refresherCalls.get())
        kit.close()
    }

    @Test
    fun `mismatched refreshed segment restarts that segment with reason`() = runBlocking {
        val bodies = mutableMapOf<String, ByteArray>()
        for (index in 0 until 4) {
            bodies["https://cdn.example.com/seg$index.ts?sig=old"] =
                ByteArray(188) { (index + 1).toByte() }
        }
        bodies["https://cdn.example.com/seg0.ts?sig=fresh"] = ByteArray(188) { 1 }
        bodies["https://cdn.example.com/seg1.ts?sig=fresh"] = ByteArray(188) { 2 }
        // Segment 2 is a different file in the refreshed manifest
        // (a new rendition) — its content differs from the old seg2.
        bodies["https://cdn.example.com/seg2b.ts?sig=fresh"] = ByteArray(188) { 9 }
        bodies["https://cdn.example.com/seg3.ts?sig=fresh"] = ByteArray(188) { 4 }
        val factory = PlaylistCallFactory(
            bodies = bodies,
            holdMs = 500,
            expiredUrls = setOf(
                "https://cdn.example.com/seg2.ts?sig=old",
                "https://cdn.example.com/seg3.ts?sig=old",
            ),
        )
        val refresher = LinkRefresher { download ->
            RefreshedLink(
                url = download.url,
                fileName = null,
                totalBytes = null,
                etag = null,
                segments = freshSegments(
                    "https://cdn.example.com/seg0.ts?sig=fresh",
                    "https://cdn.example.com/seg1.ts?sig=fresh",
                    "https://cdn.example.com/seg2b.ts?sig=fresh",
                    "https://cdn.example.com/seg3.ts?sig=fresh",
                ),
            )
        }
        val kit = EngineTestKit(
            server = server!!,
            downloadClientOverride = factory,
            linkRefresher = refresher,
        )
        val id = kit.engine.enqueue(
            EnqueueRequest(
                url = "https://cdn.example.com/playlist.m3u8",
                fileNameOverride = "playlist.ts",
                transferKind = TransferKind.PLAYLIST,
                segments = oldSegments(),
                sourceType = SourceType.EXTRACTOR,
            ),
        )
        // The resumed run is slow (500 ms per segment), so the row
        // can be read while RUNNING, right after the refresh.
        val resumed = awaitRow(kit, id) {
            it.status == DownloadStatus.RUNNING && it.errorReason == "REFRESHED_FILE_CHANGED"
        }
        assertEquals(
            "the mismatched segment is reported to the user",
            "REFRESHED_FILE_CHANGED",
            resumed.errorReason,
        )
        awaitStatus(kit, id, DownloadStatus.COMPLETED)
        val published = java.io.File(java.net.URI(row(kit, id).publishedUri!!))
        assertTrue("a completed file is expected", published.exists())
        val expected = ByteArray(188 * 4) { index ->
            when (index / 188) {
                0 -> 1
                1 -> 2
                2 -> 9
                else -> 4
            }.toByte()
        }
        assertArrayEquals(expected, published.readBytes())
        // The untouched segments were not re-fetched; the changed
        // segment was fetched once from its new URL.
        assertEquals(1, factory.requestCount("https://cdn.example.com/seg0.ts?sig=old"))
        assertEquals(1, factory.requestCount("https://cdn.example.com/seg2b.ts?sig=fresh"))
        kit.close()
    }

    @Test
    fun `a different segment count restarts the whole download`() = runBlocking {
        val bodies = mutableMapOf<String, ByteArray>()
        for (index in 0 until 4) {
            bodies["https://cdn.example.com/seg$index.ts?sig=old"] =
                ByteArray(188) { (index + 1).toByte() }
        }
        for (index in 0 until 5) {
            bodies["https://cdn.example.com/new$index.ts?sig=fresh"] =
                ByteArray(188) { (index + 10).toByte() }
        }
        val factory = PlaylistCallFactory(
            bodies = bodies,
            holdMs = 500,
            expiredUrls = setOf(
                "https://cdn.example.com/seg2.ts?sig=old",
                "https://cdn.example.com/seg3.ts?sig=old",
            ),
        )
        val refresher = LinkRefresher { download ->
            RefreshedLink(
                url = download.url,
                fileName = null,
                totalBytes = null,
                etag = null,
                segments = freshSegments(
                    "https://cdn.example.com/new0.ts?sig=fresh",
                    "https://cdn.example.com/new1.ts?sig=fresh",
                    "https://cdn.example.com/new2.ts?sig=fresh",
                    "https://cdn.example.com/new3.ts?sig=fresh",
                    "https://cdn.example.com/new4.ts?sig=fresh",
                ),
            )
        }
        val kit = EngineTestKit(
            server = server!!,
            downloadClientOverride = factory,
            linkRefresher = refresher,
        )
        val id = kit.engine.enqueue(
            EnqueueRequest(
                url = "https://cdn.example.com/playlist.m3u8",
                fileNameOverride = "playlist.ts",
                transferKind = TransferKind.PLAYLIST,
                segments = oldSegments(),
                sourceType = SourceType.EXTRACTOR,
            ),
        )
        val resumed = awaitRow(kit, id) {
            it.status == DownloadStatus.RUNNING && it.errorReason == "REFRESHED_FILE_CHANGED"
        }
        assertEquals("REFRESHED_FILE_CHANGED", resumed.errorReason)
        awaitStatus(kit, id, DownloadStatus.COMPLETED)
        val published = java.io.File(java.net.URI(row(kit, id).publishedUri!!))
        assertTrue("a completed file is expected", published.exists())
        val expected = ByteArray(188 * 5) { index -> ((index / 188) + 10).toByte() }
        assertArrayEquals(expected, published.readBytes())
        // The whole download restarted: every fresh segment fetched
        // once, and the old completed segments were NOT kept.
        for (index in 0 until 5) {
            assertEquals(1, factory.requestCount("https://cdn.example.com/new$index.ts?sig=fresh"))
        }
        kit.close()
    }

    @Test
    fun `a null fresh link fails with LINK_EXPIRED and calls the refresher once`() = runBlocking {
        val refresherCalls = AtomicInteger(0)
        val refresher = LinkRefresher { _ ->
            refresherCalls.incrementAndGet()
            null
        }
        val fixture = startExpiringPlaylist(refresher)
        awaitStatus(fixture.kit, fixture.downloadId, DownloadStatus.FAILED)
        val failed = row(fixture.kit, fixture.downloadId)
        assertEquals("LINK_EXPIRED", failed.errorReason)
        assertEquals("one refresh attempt per expiry, never a loop", 1, refresherCalls.get())
        fixture.kit.close()
    }

    @Test
    fun `a fresh link without segments fails with LINK_EXPIRED`() = runBlocking {
        val refresherCalls = AtomicInteger(0)
        val refresher = LinkRefresher { download ->
            refresherCalls.incrementAndGet()
            RefreshedLink(
                url = download.url,
                fileName = null,
                totalBytes = null,
                etag = null,
                segments = null,
            )
        }
        val fixture = startExpiringPlaylist(refresher)
        awaitStatus(fixture.kit, fixture.downloadId, DownloadStatus.FAILED)
        val failed = row(fixture.kit, fixture.downloadId)
        assertEquals("LINK_EXPIRED", failed.errorReason)
        assertEquals(1, refresherCalls.get())
        fixture.kit.close()
    }
}
