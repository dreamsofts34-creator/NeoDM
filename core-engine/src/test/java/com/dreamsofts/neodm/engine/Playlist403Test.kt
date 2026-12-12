package com.dreamsofts.neodm.engine

import com.dreamsofts.neodm.data.DownloadEntity
import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.data.PlaylistSegmentEntity
import com.dreamsofts.neodm.data.SegmentState
import com.dreamsofts.neodm.runtime.BufferPool
import com.dreamsofts.neodm.runtime.DeviceProfile
import com.dreamsofts.neodm.runtime.DeviceTier
import com.dreamsofts.neodm.runtime.OpenAttemptHandle
import com.dreamsofts.neodm.runtime.TransportConnection
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okio.BufferedSource
import okio.Source
import okio.buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * B4 (CP-403, P0-ENG-1): the playlist 403 evidence/strip rule — the
 * probe rule ([probeFor]) and the RANGE evidence rule, ported into
 * `fetchSegmentOnce`. A 403 with a Referer is retried once without
 * Referer/Cookie; a retry that still 403s is classified by evidence
 * (a transferring sibling, or a body naming `connection_limit` →
 * HOST_LIMIT → retry after backoff; anything else → honest FAILED
 * FORBIDDEN, never a refresh tab).
 */
class Playlist403Test {

    private lateinit var tempDir: File
    private lateinit var dao: InMemoryPlaylistSegmentDao
    private lateinit var host: RefererHost
    private val logLines = ConcurrentLinkedQueue<String>()

    /** The VS page the download came from (the row's referrer). */
    private val pageUrl = "https://play.niazitv.pk/watch/123"

    /** The host side of the playlist seam: headers carry the page Referer until stripped. */
    private class RefererHost(private val pageUrl: String) : PlaylistHost {
        @Volatile var paused: Boolean = false
        @Volatile var cancelled: Boolean = false

        /** Set by noteRefererStripped — later headersFor calls strip. */
        @Volatile var stripped: Boolean = false
        val stripCalls = AtomicInteger(0)

        override fun throttled(source: Source, downloadId: Long): BufferedSource = source.buffer()
        override suspend fun headersFor(row: DownloadEntity): Map<String, String> =
            if (stripped) emptyMap()
            else mapOf("Referer" to pageUrl, "User-Agent" to "NeoDM-test")
        override fun isPaused(downloadId: Long): Boolean = paused
        override fun isCancelled(downloadId: Long): Boolean = cancelled
        override fun isNetworkWait(downloadId: Long): Boolean = false
        override fun networkWaitReason(downloadId: Long): NetworkWaitReason? = null
        override fun noteBytes(downloadId: Long) {}
        override suspend fun emit(downloadId: Long, event: DownloadEvent) {}
        override suspend fun noteHostLimitEvidence(downloadId: Long, host: String, signal: String) {}
        override fun registerOpenAttempt(downloadId: Long, attempt: OpenAttemptHandle?) {}
        override fun noteRefererStripped(downloadId: Long) {
            stripped = true
            stripCalls.incrementAndGet()
        }
    }

    /** A segment source driven by a per-URL script; records every open's headers. */
    private class ScriptedSource(
        private val answer: suspend (url: String, attempt: Int, headers: Map<String, String>) -> TransportConnection,
    ) : PlaylistSegmentSource {
        /** Opens per segment URL, in order (each entry is the headers that open sent). */
        val opensByUrl = ConcurrentHashMap<String, MutableList<Map<String, String>>>()
        private val attemptsByUrl = ConcurrentHashMap<String, AtomicInteger>()

        override suspend fun openSegment(
            row: DownloadEntity,
            url: String,
            range: LongRange?,
            headers: Map<String, String>,
            onAttemptStarted: ((OpenAttemptHandle) -> Unit)?,
        ): TransportConnection {
            val attempt = attemptsByUrl.getOrPut(url) { AtomicInteger(0) }.incrementAndGet()
            opensByUrl.getOrPut(url) { mutableListOf() }.add(headers.toMap())
            return answer(url, attempt, headers)
        }

        override suspend fun fetchKey(
            keyUri: String,
            row: DownloadEntity,
            onAttemptStarted: ((OpenAttemptHandle) -> Unit)?,
        ): ByteArray? = null
    }

    private fun connection(status: Int, body: ByteArray = ByteArray(0)): TransportConnection =
        object : TransportConnection {
            override val status: Int = status
            override fun header(name: String): String? =
                if (name.equals("Content-Length", ignoreCase = true)) body.size.toString() else null
            override val body: InputStream = ByteArrayInputStream(body)
            override fun cancel() {}
            override fun close() {}
        }

    /** A body that signals on its first read (the sibling-transfer latch). */
    private class LatchingBody(
        bytes: ByteArray,
        private val onFirstRead: () -> Unit,
    ) : InputStream() {
        private val inner = ByteArrayInputStream(bytes)
        private var first = true

        override fun read(): Int {
            if (first) {
                first = false
                onFirstRead()
            }
            return inner.read()
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (first) {
                first = false
                onFirstRead()
            }
            return inner.read(b, off, len)
        }
    }

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("neodm-playlist-403-test").toFile()
        dao = InMemoryPlaylistSegmentDao()
        host = RefererHost(pageUrl)
        logLines.clear()
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    private fun buildDownloader(source: PlaylistSegmentSource): PlaylistDownloader {
        val profile = DeviceProfile(DeviceTier.MID, 2_000)
        return PlaylistDownloader(
            playlistDao = dao,
            partDir = tempDir,
            deviceProfile = profile,
            spacePreflight = FakeSpacePreflight(),
            bufferPool = BufferPool(profile.bufferSizeBytes, profile.maxConcurrentWorkers + 2),
            source = source,
            host = host,
            // Instant backoff keeps the legs fast while exercising
            // the real retry path (same shape as PlaylistStallTest).
            stallWatchdogThresholdMs = 300,
            logDiagnostic = { tag, message -> logLines.add("$tag $message") },
            delayMs = {},
            random = { 0.0 },
        )
    }

    /** Segments on a RUNNING row (one per URL). */
    private suspend fun seedRow(urls: List<String>, maxRetries: Int = 1): DownloadEntity {
        val row = DownloadEntity(
            id = 1,
            url = "http://127.0.0.1/playlist.m3u8",
            fileName = "test.ts",
            partPath = File(tempDir, "1.part").absolutePath,
            status = DownloadStatus.RUNNING,
            createdAt = 1_700_000_000_000L,
            updatedAt = 1_700_000_000_000L,
            maxRetries = maxRetries,
        )
        dao.insertAll(
            urls.mapIndexed { index, url ->
                PlaylistSegmentEntity(
                    downloadId = 1,
                    segmentIndex = index,
                    url = url,
                    byteRange = null,
                    keyRef = null,
                    tempFile = File(tempDir, "seg$index.tmp").absolutePath,
                    state = SegmentState.PENDING,
                )
            },
        )
        return row
    }

    private fun hasReferer(headers: Map<String, String>): Boolean =
        headers.keys.any { it.equals("Referer", ignoreCase = true) }

    @Test
    fun `a segment 403 with a Referer is strip-retried and the download completes`() = runBlocking {
        val payload = "hello-neodm".toByteArray()
        val source = ScriptedSource { _, attempt, headers ->
            when {
                attempt == 1 -> {
                    assertTrue("the first open must carry the Referer", hasReferer(headers))
                    connection(403)
                }
                else -> {
                    assertTrue("the strip retry must carry no Referer", !hasReferer(headers))
                    connection(200, payload)
                }
            }
        }
        val downloader = buildDownloader(source)
        val row = seedRow(listOf("http://127.0.0.1/seg0.ts"))
        val outcome = withTimeout(30_000) { downloader.run(row) }
        assertTrue("a strip-retried segment must complete, got $outcome", outcome is PlaylistOutcome.AllDone)
        assertEquals(
            "exactly two opens (first 403, then the strip retry)",
            2,
            source.opensByUrl.getValue("http://127.0.0.1/seg0.ts").size,
        )
        assertEquals("the successful strip retry must record the row stripped", 1, host.stripCalls.get())
        assertEquals(
            "the joined .part must hold the segment bytes",
            payload.size.toLong(),
            File(row.partPath).length(),
        )
        assertTrue(
            "the strip retry must be logged with the 403, got $logLines",
            logLines.any { it.contains("Playlist Referer-strip retry") && it.contains("status=403") },
        )
        assertEquals(
            "exactly one 403 in the log (the strip line names it; the open line logs the retried 200)",
            1,
            logLines.count { it.contains("status=403") },
        )
    }

    @Test
    fun `a segment 403 while a sibling transfers is host-limit retried and the download completes`() = runBlocking {
        val seg0Delivered = AtomicBoolean(false)
        val seg0Payload = "seg0-bytes".toByteArray()
        val seg1Payload = "seg1-bytes".toByteArray()
        val source = ScriptedSource { url, attempt, headers ->
            when {
                url.endsWith("seg0.ts") -> object : TransportConnection {
                    override val status: Int = 200
                    override fun header(name: String): String? =
                        if (name.equals("Content-Length", ignoreCase = true)) seg0Payload.size.toString() else null
                    override val body: InputStream =
                        LatchingBody(seg0Payload) { seg0Delivered.set(true) }
                    override fun cancel() {}
                    override fun close() {}
                }
                attempt == 1 -> {
                    // Deterministic sibling evidence: the 403 must not
                    // classify until seg0 has delivered bytes. Polling
                    // (never a blocking wait — the run shares the
                    // test's event loop) with a cap, so a broken
                    // orchestration fails the test instead of hanging it.
                    var waitedMs = 0
                    while (!seg0Delivered.get() && waitedMs < 10_000) {
                        delay(10)
                        waitedMs += 10
                    }
                    assertTrue("the first open must carry the Referer", hasReferer(headers))
                    connection(403)
                }
                attempt == 2 -> {
                    assertTrue("the strip retry must carry no Referer", !hasReferer(headers))
                    connection(403)
                }
                else -> {
                    assertTrue("the strip retry failed, so the row is not recorded — the retry re-sends the Referer", hasReferer(headers))
                    connection(200, seg1Payload)
                }
            }
        }
        val downloader = buildDownloader(source)
        val row = seedRow(listOf("http://127.0.0.1/seg0.ts", "http://127.0.0.1/seg1.ts"))
        val outcome = withTimeout(30_000) { downloader.run(row) }
        assertTrue("a host-limit 403 must retry and complete, got $outcome", outcome is PlaylistOutcome.AllDone)
        assertEquals(
            "seg1 must open three times (403, strip 403, retry 200), got ${source.opensByUrl["http://127.0.0.1/seg1.ts"]}",
            3,
            source.opensByUrl.getValue("http://127.0.0.1/seg1.ts").size,
        )
        assertEquals("a failed strip retry must not record the row stripped", 0, host.stripCalls.get())
        assertTrue(
            "the host-limit retry must be logged, got $logLines",
            logLines.any { it.contains("Playlist segment retry") && it.contains("FORBIDDEN_403") },
        )
        assertEquals(
            "the joined .part must hold both segments' bytes",
            (seg0Payload.size + seg1Payload.size).toLong(),
            File(row.partPath).length(),
        )
    }

    @Test
    fun `a segment 403 that stands after the strip retry fails honestly as FORBIDDEN`() = runBlocking {
        val source = ScriptedSource { _, attempt, headers ->
            when (attempt) {
                1 -> {
                    assertTrue("the first open must carry the Referer", hasReferer(headers))
                    connection(403)
                }
                else -> {
                    assertTrue("the strip retry must carry no Referer", !hasReferer(headers))
                    connection(403)
                }
            }
        }
        val downloader = buildDownloader(source)
        val row = seedRow(listOf("http://127.0.0.1/seg0.ts"))
        val outcome = withTimeout(30_000) { downloader.run(row) }
        assertTrue("an unconditional 403 must fail, got $outcome", outcome is PlaylistOutcome.Failed)
        assertEquals("FORBIDDEN", (outcome as PlaylistOutcome.Failed).reason)
        assertEquals(
            "exactly two opens (first 403, then the strip retry)",
            2,
            source.opensByUrl.getValue("http://127.0.0.1/seg0.ts").size,
        )
        assertEquals("a failed strip retry must not record the row stripped", 0, host.stripCalls.get())
    }

    @Test
    fun `a segment 403 naming connection_limit is host-limit retried even with no sibling transferring`() = runBlocking {
        val payload = "hello-neodm".toByteArray()
        val limitBody = """{"error":"connection_limit","message":"too many concurrent connections"}""".toByteArray()
        val source = ScriptedSource { _, attempt, headers ->
            when (attempt) {
                1 -> connection(403, limitBody)
                2 -> connection(403, limitBody)
                else -> {
                    assertTrue("the strip retry failed, so the row is not recorded — the retry re-sends the Referer", hasReferer(headers))
                    connection(200, payload)
                }
            }
        }
        val downloader = buildDownloader(source)
        val row = seedRow(listOf("http://127.0.0.1/seg0.ts"))
        val outcome = withTimeout(30_000) { downloader.run(row) }
        assertTrue("a body-signalled host limit must retry and complete, got $outcome", outcome is PlaylistOutcome.AllDone)
        assertEquals(
            "three opens (403, strip 403, retry 200), got ${source.opensByUrl["http://127.0.0.1/seg0.ts"]}",
            3,
            source.opensByUrl.getValue("http://127.0.0.1/seg0.ts").size,
        )
        assertTrue(
            "the host-limit retry must be logged, got $logLines",
            logLines.any { it.contains("Playlist segment retry") && it.contains("FORBIDDEN_403") },
        )
    }
}
