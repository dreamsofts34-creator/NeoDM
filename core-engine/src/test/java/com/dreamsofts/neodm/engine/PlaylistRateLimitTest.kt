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
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okio.Source
import okio.buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * B9 (CP-ENG-1, P1-ENG-1 + P1-ENG-2): the playlist path used to
 * re-implement failure handling instead of reusing the RANGE
 * system. `fetchSegmentOnce` on 429/503 called
 * `noteHostLimitEvidence` on EVERY segment and returned Retryable
 * with the `Retry-After` header — but never called
 * `recordRetryAfterHeader` / `awaitHostGate`: a `Retry-After: 120`
 * was honoured only as that one segment's backoff while the other
 * 7 parallel segments kept hammering the host, the
 * `HostWaitRegistry` was never bound, and 8 simultaneous 429s
 * dropped the learned limit by up to 8 for one episode. The join's
 * `fetchInitBytes` was single-shot on top of that: one transient
 * init failure failed the whole download with all segments DONE.
 *
 * Hermetic (the `PlaylistStallTest` pattern): a scripted source, an
 * in-memory DAO, and a fake host over a real `HostWaitRegistry` on
 * a VIRTUAL clock — `delayMs` advances virtual time instead of
 * sleeping, so a 30 s `Retry-After` wait is observed exactly
 * without a 30 s test.
 *
 * The 429 wave uses the build-15 shape: one segment transfers
 * while the rest are limited. That shape is not incidental: the
 * RANGE evidence rule (`classifyWithEvidence`) records host-limit
 * evidence ONLY when a sibling is transferring — eight segments
 * 429ing together with no transferring sibling are all plain
 * retryable (zero evidence) under the very rule this batch reuses,
 * so the literal "all 8 429" reading of the map's guard test
 * cannot produce the "exactly one evidence event" it pins. The
 * mixed wave (1 transferring + 7 limited) is the case the rule
 * fires on, and the coalescing (one event per run+host) is what
 * this test pins.
 */
class PlaylistRateLimitTest {

    private lateinit var tempDir: File
    private lateinit var dao: InMemoryPlaylistSegmentDao
    private lateinit var host: FakePlaylistHost
    private lateinit var registry: HostWaitRegistry
    private val logLines = ConcurrentLinkedQueue<String>()

    /** Virtual clock: every delay advances it; nothing ever sleeps. */
    private var virtualNow = 1_700_000_000_000L

    /** One scripted answer per open; the last answer repeats when the list runs out. */
    private data class ConnSpec(
        val status: Int,
        val retryAfter: String? = null,
        val body: ByteArray = ByteArray(0),
        val throwIo: Boolean = false,
    )

    private class FakePlaylistHost(
        private val registry: HostWaitRegistry,
        private val nowMs: () -> Long,
        private val advanceTime: suspend (Long) -> Unit,
    ) : PlaylistHost {
        @Volatile var paused: Boolean = false
        @Volatile var cancelled: Boolean = false
        val evidence = Collections.synchronizedList(mutableListOf<Pair<String, String>>())
        val retryAfterCalls = Collections.synchronizedList(mutableListOf<Pair<String, String?>>())
        val gateWaits = Collections.synchronizedList(mutableListOf<Long>())

        override fun throttled(source: Source, downloadId: Long): okio.BufferedSource = source.buffer()
        override suspend fun headersFor(row: DownloadEntity): Map<String, String> = emptyMap()
        override fun isPaused(downloadId: Long): Boolean = paused
        override fun isCancelled(downloadId: Long): Boolean = cancelled
        override fun isNetworkWait(downloadId: Long): Boolean = false
        override fun networkWaitReason(downloadId: Long): NetworkWaitReason? = null
        override fun noteBytes(downloadId: Long) {}
        override suspend fun emit(downloadId: Long, event: DownloadEvent) {}
        override suspend fun noteHostLimitEvidence(downloadId: Long, host: String, signal: String) {
            evidence.add(host to signal)
        }

        override suspend fun recordRetryAfterHeader(url: String, header: String?) {
            retryAfterCalls.add(url to header)
            val waitMs = ErrorClassifier.parseRetryAfter(header, nowMs()) ?: return
            val host = HostWaitRegistry.hostOf(url) ?: return
            registry.record(host, waitMs)
        }

        override suspend fun awaitHostGate(url: String) {
            val host = HostWaitRegistry.hostOf(url) ?: return
            val wait = registry.waitMs(host) ?: return
            if (wait > 0) {
                gateWaits.add(wait)
                advanceTime(wait)
            }
        }

        override fun registerOpenAttempt(downloadId: Long, attempt: OpenAttemptHandle?) {}
    }

    /** A segment source serving one scripted answer list per URL, recording open times. */
    private class ScriptedSource(
        private val nowMs: () -> Long,
        private val script: Map<String, List<ConnSpec>>,
        private val gate: (suspend (String) -> Unit)? = null,
        private val onFirstBodyRead: ((String) -> Unit)? = null,
    ) : PlaylistSegmentSource {
        val opens = ConcurrentLinkedQueue<Pair<String, Long>>()
        val openCounts = ConcurrentHashMap<String, AtomicInteger>()

        override suspend fun openSegment(
            row: DownloadEntity,
            url: String,
            range: LongRange?,
            headers: Map<String, String>,
            onAttemptStarted: ((OpenAttemptHandle) -> Unit)?,
        ): TransportConnection {
            gate?.invoke(url)
            opens.add(url to nowMs())
            val n = openCounts.getOrPut(url) { AtomicInteger(0) }.incrementAndGet()
            val specs = script[url] ?: return conn(404, null, ByteArray(0), url)
            val spec = specs[minOf(n - 1, specs.lastIndex)]
            if (spec.throwIo) throw IOException("connection reset")
            return conn(spec.status, spec.retryAfter, spec.body, url)
        }

        private fun conn(status: Int, retryAfter: String?, body: ByteArray, url: String): TransportConnection {
            val raw = ByteArrayInputStream(body)
            val hooked = if (onFirstBodyRead == null) raw else object : FilterInputStream(raw) {
                private var first = true
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    if (first) {
                        first = false
                        onFirstBodyRead.invoke(url)
                    }
                    return super.read(b, off, len)
                }
            }
            return object : TransportConnection {
                override val status: Int = status
                override fun header(name: String): String? = when {
                    name.equals("Retry-After", ignoreCase = true) -> retryAfter
                    name.equals("Content-Length", ignoreCase = true) -> body.size.toString()
                    else -> null
                }
                override val body: InputStream = hooked
                override fun cancel() {}
                override fun close() {}
            }
        }

        override suspend fun fetchKey(
            keyUri: String,
            row: DownloadEntity,
            onAttemptStarted: ((OpenAttemptHandle) -> Unit)?,
        ): ByteArray? = null
    }

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("neodm-playlist-rate-limit-test").toFile()
        dao = InMemoryPlaylistSegmentDao()
        registry = HostWaitRegistry(nowMs = { virtualNow })
        host = FakePlaylistHost(registry, { virtualNow }, { virtualNow += it })
        logLines.clear()
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    private fun buildDownloader(source: PlaylistSegmentSource): PlaylistDownloader {
        // HIGH tier: 8 parallel segments, so all 8 open together —
        // with fewer permits the wave could not be simultaneous (and
        // a gate-waiting segment holding a permit could starve the
        // transferring one). The stall threshold is far above the
        // 30 s virtual wait, so the watchdog never fires mid-wave
        // (its own legs live in PlaylistStallTest).
        val profile = DeviceProfile(DeviceTier.HIGH, 2_000)
        return PlaylistDownloader(
            playlistDao = dao,
            partDir = tempDir,
            deviceProfile = profile,
            spacePreflight = FakeSpacePreflight(),
            bufferPool = BufferPool(profile.bufferSizeBytes, profile.maxConcurrentWorkers + 2),
            source = source,
            host = host,
            stallWatchdogThresholdMs = 300_000,
            logDiagnostic = { tag, message -> logLines.add("$tag $message") },
            nowMs = { virtualNow },
            delayMs = { virtualNow += it },
            random = { 0.0 },
        )
    }

    private fun row(maxRetries: Int = 5): DownloadEntity = DownloadEntity(
        id = 1,
        url = "http://127.0.0.1/master.m3u8",
        fileName = "test.ts",
        partPath = File(tempDir, "1.part").absolutePath,
        status = DownloadStatus.RUNNING,
        createdAt = 1_700_000_000_000L,
        updatedAt = 1_700_000_000_000L,
        maxRetries = maxRetries,
    )

    private fun segment(index: Int, url: String, initUrl: String? = null) = PlaylistSegmentEntity(
        downloadId = 1,
        segmentIndex = index,
        url = url,
        byteRange = null,
        keyRef = null,
        initSegmentRef = initUrl?.let { PlaylistSegmentCodec.encodeInit(it, null) },
        tempFile = File(tempDir, "seg$index.tmp").absolutePath,
        state = SegmentState.PENDING,
    )

    @Test
    fun `429 wave with Retry-After records one evidence event, holds re-opens at the gate, completes`() = runBlocking {
        val t0 = virtualNow
        // seg0 transfers at once; segs 1-3 are 429 + Retry-After: 30
        // (they bind the host gate); segs 4-7 are headerless 429s
        // (their own backoff is only ~1.5 s — the GATE must hold
        // their re-opens until t0+30 s, or the test fails).
        val script = mutableMapOf<String, List<ConnSpec>>()
        script["http://127.0.0.1/seg0.ts"] = listOf(ConnSpec(200, body = "S0".toByteArray()))
        for (i in 1..3) {
            script["http://127.0.0.1/seg$i.ts"] = listOf(
                ConnSpec(429, retryAfter = "30"),
                ConnSpec(200, body = "S$i".toByteArray()),
            )
        }
        for (i in 4..7) {
            script["http://127.0.0.1/seg$i.ts"] = listOf(
                ConnSpec(429),
                ConnSpec(200, body = "S$i".toByteArray()),
            )
        }
        // Deterministic sibling signal: a limited segment's first
        // open waits until seg0 is DONE — its bytes are noted before
        // the DONE commit, so every 429 classifies HOST_LIMIT. (A
        // 429 classified before any sibling byte would be plain
        // retryable under the RANGE rule itself — see the class doc.)
        val gate: suspend (String) -> Unit = { url ->
            if (url != "http://127.0.0.1/seg0.ts") {
                withTimeout(30_000) {
                    while (dao.getSegments(1).firstOrNull { it.segmentIndex == 0 }?.state != SegmentState.DONE) {
                        delay(10)
                    }
                }
            }
        }
        val source = ScriptedSource({ virtualNow }, script, gate)
        val downloader = buildDownloader(source)
        dao.insertAll((0..7).map { segment(it, "http://127.0.0.1/seg$it.ts") })
        val row = row()

        val outcome = withTimeout(30_000) { downloader.run(row) }

        assertTrue("the run must complete after the wait, got $outcome", outcome is PlaylistOutcome.AllDone)
        assertEquals("S0S1S2S3S4S5S6S7", File(row.partPath).readText())
        // Exactly ONE evidence event for the whole wave (FR-603: one
        // event costs one connection) — seven HOST_LIMIT 429s
        // coalesced by the run-scoped set, not seven.
        assertEquals("one evidence event for the 7-segment wave, got ${host.evidence}", 1, host.evidence.size)
        assertEquals("127.0.0.1", host.evidence[0].first)
        assertEquals("HTTP_429", host.evidence[0].second)
        // The Retry-After bind happened (the gate exists at all).
        assertTrue(
            "Retry-After: 30 must have been recorded, got ${host.retryAfterCalls}",
            host.retryAfterCalls.any { it.second == "30" },
        )
        // No segment re-opens before the wait elapses: every open is
        // either the first wave (t0) or at/after t0+30 s. The
        // headerless segments' own backoff is ~1.5 s — a re-open at
        // t0+1.5 s would prove the gate was ignored.
        val earlyReopens = source.opens.filter { (_, at) -> at != t0 && at < t0 + 30_000 }
        assertTrue("no re-open may precede the 30 s gate, got ${source.opens}", earlyReopens.isEmpty())
        // And the second wave did happen (the gate released it).
        // Gate-fix 2026-12-11 (B9 gate): the old assertion counted
        // opens timestamped at/after t0+30 s and expected 7 — but
        // under the shared virtual clock a segment's FIRST open
        // lands at a staggered virtual time: openOnce awaits the
        // host gate before opening, and the gate wait advances the
        // shared virtualNow (seg1's 429 binds the gate to t0+30 s,
        // so seg2's first open is timestamped t0+30 s, its 429
        // re-binds to t0+60 s, and so on — the gate working, not a
        // leak). Count RE-OPENS instead: every limited segment
        // opened exactly twice (first 429 + one 200), and every
        // re-open is at/after the gate.
        val limitedUrls = (1..7).map { "http://127.0.0.1/seg$it.ts" }
        val reopens = limitedUrls.flatMap { url ->
            source.opens.filter { (u, _) -> u == url }.map { it.second }.drop(1)
        }
        assertEquals("all 7 limited segments must re-open exactly once", 7, reopens.size)
        assertTrue("every re-open must be at/after t0+30 s, got $reopens", reopens.all { it >= t0 + 30_000 })
    }

    @Test
    fun `init fetch 429 then reset then serves joins and completes`() = runBlocking {
        val script = mapOf(
            "http://127.0.0.1/vinit.mp4" to listOf(
                ConnSpec(429, retryAfter = "1"),
                ConnSpec(200, body = "V-INIT".toByteArray(), throwIo = true),
                ConnSpec(200, body = "V-INIT".toByteArray()),
            ),
            "http://127.0.0.1/v0.m4s" to listOf(ConnSpec(200, body = "V0".toByteArray())),
            "http://127.0.0.1/v1.m4s" to listOf(ConnSpec(200, body = "V1".toByteArray())),
        )
        val source = ScriptedSource({ virtualNow }, script)
        val downloader = buildDownloader(source)
        dao.insertAll(
            listOf(
                segment(0, "http://127.0.0.1/v0.m4s", "http://127.0.0.1/vinit.mp4"),
                segment(1, "http://127.0.0.1/v1.m4s", "http://127.0.0.1/vinit.mp4"),
            ),
        )
        val row = row()

        val outcome = withTimeout(30_000) { downloader.run(row) }

        assertTrue("the run must complete after the init retries, got $outcome", outcome is PlaylistOutcome.AllDone)
        assertEquals("V-INITV0V1", File(row.partPath).readText())
        assertEquals("the init must have been fetched 3 times", 3, source.openCounts["http://127.0.0.1/vinit.mp4"]?.get())
        assertTrue(
            "the init retries must be logged, got $logLines",
            logLines.count { it.contains("Playlist init retry") } == 2,
        )
    }

    @Test
    fun `init fetch failing permanently fails with host and status line and keeps segments on disk`() = runBlocking {
        val script = mapOf(
            "http://127.0.0.1/vinit.mp4" to listOf(ConnSpec(429, retryAfter = "1")),
            "http://127.0.0.1/v0.m4s" to listOf(ConnSpec(200, body = "V0".toByteArray())),
            "http://127.0.0.1/v1.m4s" to listOf(ConnSpec(200, body = "V1".toByteArray())),
        )
        val source = ScriptedSource({ virtualNow }, script)
        val downloader = buildDownloader(source)
        dao.insertAll(
            listOf(
                segment(0, "http://127.0.0.1/v0.m4s", "http://127.0.0.1/vinit.mp4"),
                segment(1, "http://127.0.0.1/v1.m4s", "http://127.0.0.1/vinit.mp4"),
            ),
        )
        val row = row(maxRetries = 1)

        val outcome = withTimeout(30_000) { downloader.run(row) }

        assertTrue("the run must fail, got $outcome", outcome is PlaylistOutcome.Failed)
        assertEquals("INIT_FETCH_FAILED", (outcome as PlaylistOutcome.Failed).reason)
        // Bounded, not a loop: maxRetries=1 means 2 init attempts.
        assertEquals(2, source.openCounts["http://127.0.0.1/vinit.mp4"]?.get())
        // One diagnostic line naming host + status.
        val failedLine = logLines.firstOrNull { it.contains("Playlist init exhausted") }
        assertTrue("an exhausted-init line must exist, got $logLines", failedLine != null)
        assertTrue("the line must name the host, got $failedLine", failedLine!!.contains("host=127.0.0.1"))
        assertTrue("the line must name the status, got $failedLine", failedLine.contains("status=429"))
        // The DONE segments stay on disk for a resume — the join
        // failure must not delete them.
        val stored = dao.getSegments(1)
        assertTrue("both segments must stay DONE", stored.all { it.state == SegmentState.DONE })
        assertEquals("V0", File(tempDir, "seg0.tmp").readText())
        assertEquals("V1", File(tempDir, "seg1.tmp").readText())
    }

    @Test
    fun `init fetch paused before open pauses instead of failing`() = runBlocking {
        val script = mapOf(
            "http://127.0.0.1/vinit.mp4" to listOf(ConnSpec(200, body = "V-INIT".toByteArray())),
            "http://127.0.0.1/v0.m4s" to listOf(ConnSpec(200, body = "V0".toByteArray())),
            "http://127.0.0.1/v1.m4s" to listOf(ConnSpec(200, body = "V1".toByteArray())),
        )
        // The pause lands during the segment phase (on the second
        // segment's open) — the join's pre-open check must see it
        // and pause, never fail the init. The counter is atomic: the
        // gate runs on concurrent segment coroutines.
        val segmentOpens = AtomicInteger(0)
        val gate: suspend (String) -> Unit = { url ->
            if (url.startsWith("http://127.0.0.1/v")) {
                if (segmentOpens.incrementAndGet() == 2) host.paused = true
            }
        }
        val source = ScriptedSource({ virtualNow }, script, gate)
        val downloader = buildDownloader(source)
        dao.insertAll(
            listOf(
                segment(0, "http://127.0.0.1/v0.m4s", "http://127.0.0.1/vinit.mp4"),
                segment(1, "http://127.0.0.1/v1.m4s", "http://127.0.0.1/vinit.mp4"),
            ),
        )
        val row = row()

        val outcome = withTimeout(30_000) { downloader.run(row) }

        assertTrue("the run must pause, got $outcome", outcome is PlaylistOutcome.Paused)
        assertEquals("the init must never have been fetched once paused", 0, source.openCounts["http://127.0.0.1/vinit.mp4"]?.get() ?: 0)
    }

    @Test
    fun `init fetch paused mid-read pauses instead of failing`() = runBlocking {
        // 200 KiB spans several 64 KiB read chunks, so the read
        // loop iterates again after the first read flips the pause
        // — a 6-byte body would be consumed in one read and the
        // loop would exit before its pause check re-ran.
        val script = mapOf(
            "http://127.0.0.1/vinit.mp4" to listOf(ConnSpec(200, body = ByteArray(200_000) { 'V'.code.toByte() })),
            "http://127.0.0.1/v0.m4s" to listOf(ConnSpec(200, body = "V0".toByteArray())),
            "http://127.0.0.1/v1.m4s" to listOf(ConnSpec(200, body = "V1".toByteArray())),
        )
        // The pause lands on the init body's first read — the read
        // loop's check must end the fetch as Paused, never as a
        // failed init (and never as a truncated join).
        val source = ScriptedSource(
            { virtualNow },
            script,
            onFirstBodyRead = { url ->
                if (url == "http://127.0.0.1/vinit.mp4") host.paused = true
            },
        )
        val downloader = buildDownloader(source)
        dao.insertAll(
            listOf(
                segment(0, "http://127.0.0.1/v0.m4s", "http://127.0.0.1/vinit.mp4"),
                segment(1, "http://127.0.0.1/v1.m4s", "http://127.0.0.1/vinit.mp4"),
            ),
        )
        val row = row()

        val outcome = withTimeout(30_000) { downloader.run(row) }

        assertTrue("the run must pause, got $outcome", outcome is PlaylistOutcome.Paused)
        assertTrue("no init-failure line may appear for a pause, got $logLines", logLines.none { it.contains("Playlist init failed") || it.contains("Playlist init exhausted") })
    }
}
