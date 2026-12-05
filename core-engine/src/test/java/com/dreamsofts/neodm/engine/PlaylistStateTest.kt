package com.dreamsofts.neodm.engine

import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.data.TransferKind
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.MediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okio.Buffer
import okio.BufferedSource
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

/**
 * Phase 5.3 playlist state tests (spec 010 T112, FR-511/512/518–526,
 * contracts §10): segment states, pause/resume at segment granularity,
 * the unknown byte total (never a faked total), the live-recording
 * flag, and the preflight. Hermetic — the kit's fake call factory
 * serves canned segment bytes, no harness needed. The harness legs
 * (real server, AES decrypt, remux-input proof) live in
 * [PlaylistHarnessTest] (T113).
 *
 * Written now; executed once in the Phase 5 verification gate
 * (compile-check only in this chunk).
 */
class PlaylistStateTest {

    private var server: ScenarioServer? = null
    private var kit: EngineTestKit? = null

    @Before
    fun setUp() {
        server = FakeHarness()
    }

    @After
    fun tearDown() {
        kit?.close()
        server?.close()
        kit = null
        server = null
    }

    private fun segments(
        bodies: Map<String, ByteArray>,
        blockedUrl: String? = null,
        blockLatch: CountDownLatch? = null,
    ): List<PlaylistSegmentInput> = bodies.keys.sorted().map { url ->
        PlaylistSegmentInput(url = url)
    }

    private fun startKit(factory: PlaylistCallFactory): EngineTestKit {
        val k = EngineTestKit(server!!, downloadClientOverride = factory)
        kit = k
        return k
    }

    private suspend fun awaitStatus(
        k: EngineTestKit,
        id: Long,
        vararg statuses: DownloadStatus,
        timeoutMs: Long = 60_000,
    ) {
        withTimeout(timeoutMs) {
            while (true) {
                val row = k.repository.get(id)
                if (row != null && row.status in statuses) return@withTimeout
                delay(50)
            }
        }
    }

    @Test
    fun `playlist download completes and publishes the joined bytes`() = runBlocking {
        val bodies = mapOf(
            "https://example.com/seg0.ts" to "SEGMENT-ZERO-".toByteArray(),
            "https://example.com/seg1.ts" to "SEGMENT-ONE-".toByteArray(),
            "https://example.com/seg2.ts" to "SEGMENT-TWO".toByteArray(),
        )
        val factory = PlaylistCallFactory(bodies)
        val k = startKit(factory)
        val id = k.engine.enqueue(
            EnqueueRequest(
                url = "https://example.com/master.m3u8",
                fileNameOverride = "playlist.ts",
                transferKind = TransferKind.PLAYLIST,
                segments = segments(bodies),
            ),
        )
        awaitStatus(k, id, DownloadStatus.COMPLETED)
        val row = k.repository.get(id)!!
        // The byte total is honestly unknown for a playlist — never faked.
        assertNull("playlist totalBytes must stay null", row.totalBytes)
        assertEquals(TransferKind.PLAYLIST, row.transferKind)
        val published = java.io.File(java.net.URI(row.publishedUri!!))
        assertTrue("published file must exist", published.exists())
        assertEquals(
            "SEGMENT-ZERO-SEGMENT-ONE-SEGMENT-TWO",
            published.readText(),
        )
        // Segment temps + rows are deleted on COMPLETED.
        assertTrue(
            "segment rows must be deleted after publish",
            k.playlistSegmentDao.getSegments(id).isEmpty(),
        )
        assertTrue(
            "segment temp files must be deleted after publish",
            k.partDir.listFiles()?.none { it.name.startsWith("$id.seg") } == true,
        )
        bodies.keys.forEach { url ->
            assertEquals("each segment fetched exactly once", 1, factory.requestCount(url))
        }
    }

    @Test
    fun `pause mid-download resumes re-fetching only unfinished segments`() = runBlocking {
        val seg0 = "https://example.com/seg0.ts"
        val seg1 = "https://example.com/seg1.ts"
        val seg2 = "https://example.com/seg2.ts"
        val bodies = mapOf(
            seg0 to "ZERO".toByteArray(),
            seg1 to "ONE".toByteArray(),
            seg2 to "TWO".toByteArray(),
        )
        // seg1's first execute() blocks until the test pauses + releases.
        val latch = CountDownLatch(1)
        val factory = PlaylistCallFactory(bodies, blockedUrl = seg1, blockLatch = latch)
        val k = startKit(factory)
        val id = k.engine.enqueue(
            EnqueueRequest(
                url = "https://example.com/master.m3u8",
                fileNameOverride = "playlist.ts",
                transferKind = TransferKind.PLAYLIST,
                segments = segments(bodies),
            ),
        )
        // Wait for the two fast segments to land DONE, then pause while
        // seg1 is still in flight (its execute() is latched).
        withTimeout(30_000) {
            while (k.playlistSegmentDao.countDone(id) < 2) delay(25)
        }
        k.engine.pause(id)
        latch.countDown()
        awaitStatus(k, id, DownloadStatus.PAUSED)
        assertEquals("seg0 fetched once before the pause", 1, factory.requestCount(seg0))
        assertEquals("seg1 fetched once before the pause", 1, factory.requestCount(seg1))
        assertEquals("seg2 fetched once before the pause", 1, factory.requestCount(seg2))
        // The interrupted segment's temp is partial — resume re-fetches
        // it whole; the DONE segments are never re-fetched.
        k.engine.resume(id)
        awaitStatus(k, id, DownloadStatus.COMPLETED)
        assertEquals("seg0 must not be re-fetched", 1, factory.requestCount(seg0))
        assertEquals("seg1 re-fetched once after resume", 2, factory.requestCount(seg1))
        assertEquals("seg2 must not be re-fetched", 1, factory.requestCount(seg2))
        val row = k.repository.get(id)!!
        val published = java.io.File(java.net.URI(row.publishedUri!!))
        assertEquals("ZEROONETWO", published.readText())
    }

    /**
     * CI-fix-38 (Fix 1): the pause-timeout zombie. seg1's execute()
     * is latched, so pause() cannot join the worker (10 s bound) and
     * force-finalizes — but the worker stays alive, invisible in the
     * old code (finalizePause removed its handle, so isPaused()
     * answered false and the zombie finished the download while
     * resume() started a second worker on the same row; the row
     * never COMPLETED). With the fix the handle stays registered
     * (the zombie sees the pause and takes the Paused outcome) and
     * resume() waits the stale handle out before starting fresh.
     * Immediate resume while the zombie is still latched: the row
     * must reach COMPLETED with seg1 fetched exactly twice (zombie
     * + fresh worker), content ZEROONETWO, never FAILED.
     */
    @Test
    fun `pause timeout zombie then immediate resume completes with seg1 fetched twice`() = runBlocking {
        val seg0 = "https://example.com/seg0.ts"
        val seg1 = "https://example.com/seg1.ts"
        val seg2 = "https://example.com/seg2.ts"
        val bodies = mapOf(
            seg0 to "ZERO".toByteArray(),
            seg1 to "ONE".toByteArray(),
            seg2 to "TWO".toByteArray(),
        )
        // seg1's execute() blocks until the test releases it — every
        // fetch of seg1 latches, zombie and fresh worker alike.
        val latch = CountDownLatch(1)
        val factory = PlaylistCallFactory(bodies, blockedUrl = seg1, blockLatch = latch)
        val k = startKit(factory)
        val id = k.engine.enqueue(
            EnqueueRequest(
                url = "https://example.com/master.m3u8",
                fileNameOverride = "playlist.ts",
                transferKind = TransferKind.PLAYLIST,
                segments = segments(bodies),
            ),
        )
        withTimeout(30_000) {
            while (k.playlistSegmentDao.countDone(id) < 2) delay(25)
        }
        // The 10 s join timeout fires; the row force-finalizes PAUSED
        // while the zombie is still latched in seg1's execute().
        k.engine.pause(id)
        awaitStatus(k, id, DownloadStatus.PAUSED)
        assertTrue("the zombie handle must still be registered", k.engine.hasLiveWorker(id))
        // Immediate resume: the stale-handle wait (5 s) must not
        // strand the row — it force-removes the zombie handle and
        // starts the fresh worker.
        k.engine.resume(id)
        // The fresh worker starts its own seg1 fetch while the zombie
        // is still latched — release the latch only once both fetches
        // are in flight, so the count proves the zombie + fresh pair.
        withTimeout(30_000) {
            while (factory.requestCount(seg1) < 2) delay(25)
        }
        latch.countDown()
        awaitStatus(k, id, DownloadStatus.COMPLETED, timeoutMs = 60_000)
        assertEquals("seg1 fetched once by the zombie, once by the fresh worker", 2, factory.requestCount(seg1))
        assertEquals("seg0 must not be re-fetched", 1, factory.requestCount(seg0))
        assertEquals("seg2 must not be re-fetched", 1, factory.requestCount(seg2))
        val row = k.repository.get(id)!!
        assertEquals(DownloadStatus.COMPLETED, row.status)
        val published = java.io.File(java.net.URI(row.publishedUri!!))
        assertEquals("ZEROONETWO", published.readText())
    }

    /**
     * CI-fix-38 (Fix 1) variant: the latch is released and the old
     * worker allowed to finish (it takes the Paused outcome) BEFORE
     * the resume — the row must still complete with seg1 re-fetched
     * exactly once by the fresh worker and the joined bytes intact.
     */
    @Test
    fun `pause timeout zombie finishes first then resume completes`() = runBlocking {
        val seg0 = "https://example.com/seg0.ts"
        val seg1 = "https://example.com/seg1.ts"
        val seg2 = "https://example.com/seg2.ts"
        val bodies = mapOf(
            seg0 to "ZERO".toByteArray(),
            seg1 to "ONE".toByteArray(),
            seg2 to "TWO".toByteArray(),
        )
        val latch = CountDownLatch(1)
        val factory = PlaylistCallFactory(bodies, blockedUrl = seg1, blockLatch = latch)
        val k = startKit(factory)
        val id = k.engine.enqueue(
            EnqueueRequest(
                url = "https://example.com/master.m3u8",
                fileNameOverride = "playlist.ts",
                transferKind = TransferKind.PLAYLIST,
                segments = segments(bodies),
            ),
        )
        withTimeout(30_000) {
            while (k.playlistSegmentDao.countDone(id) < 2) delay(25)
        }
        k.engine.pause(id)
        awaitStatus(k, id, DownloadStatus.PAUSED)
        // Let the zombie finish first: releasing the latch lets its
        // fetch return, its pause check fires, and the worker unwinds
        // (its handle clears in runWorker's finally).
        latch.countDown()
        withTimeout(30_000) {
            while (k.engine.hasLiveWorker(id)) delay(25)
        }
        assertEquals("seg1 fetched once before the resume", 1, factory.requestCount(seg1))
        k.engine.resume(id)
        awaitStatus(k, id, DownloadStatus.COMPLETED, timeoutMs = 60_000)
        assertEquals("seg1 re-fetched once after resume", 2, factory.requestCount(seg1))
        assertEquals("seg0 must not be re-fetched", 1, factory.requestCount(seg0))
        assertEquals("seg2 must not be re-fetched", 1, factory.requestCount(seg2))
        val row = k.repository.get(id)!!
        assertEquals(DownloadStatus.COMPLETED, row.status)
        val published = java.io.File(java.net.URI(row.publishedUri!!))
        assertEquals("ZEROONETWO", published.readText())
    }

    @Test
    fun `progress never carries a faked byte total`() = runBlocking {
        val bodies = mapOf(
            "https://example.com/seg0.ts" to ByteArray(4096) { 0x41 },
            "https://example.com/seg1.ts" to ByteArray(4096) { 0x42 },
            "https://example.com/seg2.ts" to ByteArray(4096) { 0x43 },
        )
        // The factory holds each response 500 ms: the collector (started
        // right after enqueue) is subscribed long before the first
        // progress sample, so no sample is missed (observe() has no
        // replay — a collector that starts after the download ends sees
        // nothing).
        val factory = PlaylistCallFactory(bodies, holdMs = 500)
        val k = startKit(factory)
        val progressEvents = mutableListOf<DownloadEvent.Progress>()
        val id = k.engine.enqueue(
            EnqueueRequest(
                url = "https://example.com/master.m3u8",
                fileNameOverride = "playlist.ts",
                transferKind = TransferKind.PLAYLIST,
                segments = segments(bodies),
            ),
        )
        val liveCollector = launch (start = CoroutineStart.UNDISPATCHED) {
            k.engine.observe(id).collect { event ->
                if (event is DownloadEvent.Progress) progressEvents.add(event)
            }
        }
        awaitStatus(k, id, DownloadStatus.COMPLETED)
        liveCollector.cancel()
        assertTrue("at least one progress sample is expected", progressEvents.isNotEmpty())
        progressEvents.forEach { progress ->
            assertNull("totalBytes must stay null", progress.totalBytes)
            assertEquals("segmentCount is the playlist size", 3, progress.segmentCount)
            assertTrue("downloadedBytes grows", progress.downloadedBytes >= 0)
        }
    }

    @Test
    fun `live recording flag is set at enqueue and never changes mid-download`() = runBlocking {
        val bodies = mapOf(
            "https://example.com/live0.ts" to "LIVE0".toByteArray(),
            "https://example.com/live1.ts" to "LIVE1".toByteArray(),
        )
        val k = startKit(PlaylistCallFactory(bodies))
        val id = k.engine.enqueue(
            EnqueueRequest(
                url = "https://example.com/live.m3u8",
                fileNameOverride = "live.ts",
                transferKind = TransferKind.PLAYLIST,
                segments = segments(bodies),
                liveRecording = true,
            ),
        )
        assertTrue(
            "liveRecording must be set at enqueue",
            k.repository.get(id)?.liveRecording == true,
        )
        awaitStatus(k, id, DownloadStatus.COMPLETED)
        assertTrue(
            "liveRecording must still be set after completion",
            k.repository.get(id)?.liveRecording == true,
        )
        // A finite playlist never carries the flag.
        val finiteId = k.engine.enqueue(
            EnqueueRequest(
                url = "https://example.com/master.m3u8",
                fileNameOverride = "finite.ts",
                transferKind = TransferKind.PLAYLIST,
                segments = segments(bodies),
            ),
        )
        assertTrue(
            "a finite playlist must not carry the flag",
            k.repository.get(finiteId)?.liveRecording == false,
        )
    }

    @Test
    fun `preflight shortfall fails the row before any segment is fetched`() = runBlocking {
        val bodies = mapOf(
            "https://example.com/seg0.ts" to "ZERO".toByteArray(),
        )
        val factory = PlaylistCallFactory(bodies)
        val k = startKit(factory)
        // Below the 512 MiB floor: nothing is fetched.
        k.spacePreflight.availableBytes = 1
        val id = k.engine.enqueue(
            EnqueueRequest(
                url = "https://example.com/master.m3u8",
                fileNameOverride = "playlist.ts",
                transferKind = TransferKind.PLAYLIST,
                segments = segments(bodies),
            ),
        )
        awaitStatus(k, id, DownloadStatus.FAILED)
        assertEquals("OUT_OF_SPACE", k.repository.get(id)?.errorReason)
        assertEquals("no segment may be fetched", 0, factory.requestCount("https://example.com/seg0.ts"))
    }

    @Test
    fun `estimate-based preflight uses three times the estimate`() = runBlocking {
        val bodies = mapOf(
            "https://example.com/seg0.ts" to "ZERO".toByteArray(),
        )
        val factory = PlaylistCallFactory(bodies)
        val k = startKit(factory)
        // Estimate 1 GiB → required 3 GiB; 1 GiB free is not enough.
        k.spacePreflight.availableBytes = 1L * 1024 * 1024 * 1024
        val id = k.engine.enqueue(
            EnqueueRequest(
                url = "https://example.com/master.m3u8",
                fileNameOverride = "playlist.ts",
                transferKind = TransferKind.PLAYLIST,
                segments = segments(bodies),
                estimatedTotalBytes = 1L * 1024 * 1024 * 1024,
            ),
        )
        awaitStatus(k, id, DownloadStatus.FAILED)
        assertEquals("OUT_OF_SPACE", k.repository.get(id)?.errorReason)
        assertEquals(0, factory.requestCount("https://example.com/seg0.ts"))
        // 4 GiB free clears the same estimate — reset the fake BEFORE
        // the second enqueue (the preflight reads at enqueue time).
        k.spacePreflight.availableBytes = 4L * 1024 * 1024 * 1024
        val okId = k.engine.enqueue(
            EnqueueRequest(
                url = "https://example.com/master.m3u8",
                fileNameOverride = "playlist2.ts",
                transferKind = TransferKind.PLAYLIST,
                segments = segments(bodies),
                estimatedTotalBytes = 1L * 1024 * 1024 * 1024,
            ),
        )
        awaitStatus(k, okId, DownloadStatus.COMPLETED)
    }

    @Test
    fun `remux falls back to the original container on JVM and reports the reason`() = runBlocking {
        val bodies = mapOf(
            "https://example.com/seg0.ts" to "ZERO".toByteArray(),
        )
        // The 500 ms hold gives the event collector time to subscribe
        // before the remux runs (observe() has no replay).
        val factory = PlaylistCallFactory(bodies, holdMs = 500)
        val k = startKit(factory)
        val events = mutableListOf<DownloadEvent>()
        val id = k.engine.enqueue(
            EnqueueRequest(
                url = "https://example.com/master.m3u8",
                fileNameOverride = "playlist.ts",
                transferKind = TransferKind.PLAYLIST,
                segments = segments(bodies),
            ),
        )
        val collector = launch (start = CoroutineStart.UNDISPATCHED) {
            k.engine.observe(id).collect { events.add(it) }
        }
        awaitStatus(k, id, DownloadStatus.COMPLETED)
        collector.cancel()
        assertTrue(
            "a Remuxing event is expected",
            events.any { it is DownloadEvent.Remuxing },
        )
        val finished = events.filterIsInstance<DownloadEvent.RemuxFinished>().singleOrNull()
        assertTrue("a RemuxFinished event is expected", finished != null)
        // The framework is a stub on the JVM, so setDataSource throws
        // and the step keeps the original container with the reason.
        assertTrue("the remux must keep the original on JVM", finished?.remuxed == false)
        assertTrue(
            "the reason must name the container",
            finished?.reason?.startsWith("UNSUPPORTED_CONTAINER") == true,
        )
        // The published file is the original join (the remux input).
        val row = k.repository.get(id)!!
        assertEquals(
            "ZERO",
            java.io.File(java.net.URI(row.publishedUri!!)).readText(),
        )
    }

    @Test
    fun `empty segment list is rejected at enqueue`() = runBlocking {
        val k = startKit(PlaylistCallFactory(emptyMap()))
        try {
            k.engine.enqueue(
                EnqueueRequest(
                    url = "https://example.com/master.m3u8",
                    transferKind = TransferKind.PLAYLIST,
                    segments = emptyList(),
                ),
            )
            fail("an empty PLAYLIST segment list must be rejected")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("non-empty segment list"))
        }
    }

    @Test
    fun `a key URI without its IV is rejected at enqueue`() = runBlocking {
        val k = startKit(PlaylistCallFactory(emptyMap()))
        try {
            k.engine.enqueue(
                EnqueueRequest(
                    url = "https://example.com/master.m3u8",
                    transferKind = TransferKind.PLAYLIST,
                    segments = listOf(
                        PlaylistSegmentInput(
                            url = "https://example.com/enc0.ts",
                            keyUri = "https://example.com/key.bin",
                            keyIvHex = null,
                        ),
                    ),
                ),
            )
            fail("a key URI without an IV must be rejected")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("requires its IV"))
        }
    }
}

/**
 * Serves canned segment bytes by URL: the hermetic segment server for
 * the playlist state tests. Honours `Range` (206 + Content-Range) for
 * byterange segments and counts requests per URL, so the resume leg
 * can prove "only unfinished segments are re-fetched". When
 * [blockedUrl] is set, that URL's first `execute()` waits on
 * [blockLatch] — the pause leg: the test pauses while the segment is
 * in flight, then releases it. URLs in [expiredUrls] answer 410
 * (the re-resolution leg: the segment's signed URL expired).
 */
internal class PlaylistCallFactory(
    private val bodies: Map<String, ByteArray>,
    private val blockedUrl: String? = null,
    private val blockLatch: CountDownLatch? = null,
    private val holdMs: Long = 0,
    private val expiredUrls: Set<String> = emptySet(),
) : Call.Factory {
    private val requests = ConcurrentHashMap<String, AtomicInteger>()

    override fun newCall(request: Request): Call {
        val url = request.url.toString()
        return FakeCall(request) {
            requests.computeIfAbsent(url) { AtomicInteger(0) }.incrementAndGet()
            if (url == blockedUrl) blockLatch?.await(30, TimeUnit.SECONDS)
            if (holdMs > 0) Thread.sleep(holdMs)
            if (url in expiredUrls) {
                val body = object : ResponseBody() {
                    override fun contentType(): MediaType? = null
                    override fun contentLength(): Long = 0
                    override fun source(): BufferedSource = Buffer()
                }
                return@FakeCall Response.Builder()
                    .request(request)
                    .protocol(Protocol.HTTP_1_1)
                    .code(410)
                    .message("Gone")
                    .header("Content-Length", "0")
                    .body(body)
                    .build()
            }
            val bytes = bodies[url] ?: throw IOException("unexpected URL $url")
            val rangeHeader = request.header("Range")
            val (status, bodyBytes) = if (rangeHeader == null) {
                200 to bytes
            } else {
                val spec = rangeHeader.removePrefix("bytes=").trim()
                val dash = spec.indexOf('-')
                val start = spec.substring(0, dash).toLong()
                val endText = spec.substring(dash + 1).trim()
                val end = endText.toLongOrNull() ?: (bytes.size - 1).toLong()
                206 to bytes.sliceArray(
                    start.toInt()..minOf(end, bytes.size - 1L).toInt(),
                )
            }
            val body = object : ResponseBody() {
                override fun contentType(): MediaType? = null
                override fun contentLength(): Long = bodyBytes.size.toLong()
                override fun source(): BufferedSource = Buffer().write(bodyBytes)
            }
            Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(status)
                .message(if (status == 206) "Partial Content" else "OK")
                .header("Content-Length", bodyBytes.size.toString())
                .body(body)
                .build()
        }
    }

    fun requestCount(url: String): Int = requests[url]?.get() ?: 0
}
