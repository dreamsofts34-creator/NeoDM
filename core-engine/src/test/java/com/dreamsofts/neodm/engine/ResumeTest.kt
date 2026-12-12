package com.dreamsofts.neodm.engine

import com.dreamsofts.neodm.data.DownloadEntity
import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.data.SegmentEntity
import com.dreamsofts.neodm.data.SegmentState
import com.dreamsofts.neodm.data.TransferKind
import com.dreamsofts.neodm.network.OkHttpProbeClient
import com.dreamsofts.neodm.network.ProbeClient
import com.dreamsofts.neodm.runtime.DeviceProfile
import com.dreamsofts.neodm.runtime.DeviceTier
import java.io.File
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Resume unit tests (T042, FR-024–FR-028, FR-030, FR-035–FR-036).
 *
 * Validator-match resume, validator-mismatch restart, 200-to-range
 * restart, 416 handling, no-validator adopt-and-resume (CI-fix-38
 * Fix 3) plus the both-sides-no-validator restart that keeps the
 * "never splice blindly" guard (CI-fix-38 round 2), durability
 * ordering (fsync before commit), checkpoint cadence by tier, and
 * resume no-ops on COMPLETED/CANCELLED rows (B21: a FAILED row
 * manual retry resumes the same row — see FailedRowRetryTest).
 * Runs against the embedded fake
 * harness (or the real harness when `NEODM_HARNESS_BASE_URL` is set);
 * crafted PAUSED rows make each resume path deterministic instead of
 * racing a live pause.
 */
class ResumeTest {

    private lateinit var server: ScenarioServer
    private lateinit var kit: EngineTestKit

    @Before
    fun setUp() {
        server = HarnessEnv.create()
        server.reset()
        kit = EngineTestKit(server)
    }

    @After
    fun tearDown() {
        kit.close()
        server.close()
    }

    private suspend fun awaitStatus(
        id: Long,
        vararg statuses: DownloadStatus,
        timeoutMs: Long = 60_000,
        useKit: EngineTestKit = kit,
    ) {
        withTimeout(timeoutMs) {
            while (true) {
                val row = useKit.repository.get(id)
                if (row != null && row.status in statuses) return@withTimeout
                delay(50)
            }
        }
    }

    private val half: Long get() = server.fileSize() / 2
    private val lastModified = "Wed, 01 Jan 2025 00:00:00 GMT"
    private fun strongEtag(gen: Int) = "\"${server.fileSize()}-$gen\""

    /**
     * Inserts a PAUSED row whose `.part` already holds [partBytes] of
     * generation-[generation] content, as if a download had paused there.
     * Returns the row id; the caller resumes it with [kit.engine.resume].
     */
    private suspend fun insertPausedRow(
        scenario: String,
        partBytes: Long,
        generation: Int = 1,
        etag: String? = strongEtag(generation),
        etagWeak: String? = null,
        lastModified: String? = this.lastModified,
        contentHash: String? = null,
        useKit: EngineTestKit = kit,
    ): Long {
        // CI-20: same startup-reconcile seeding race the CI-54/CI-2 lanes
        // fixed in ResumeHarnessTest, ChaosTest and EngineHarnessTest —
        // the kit engine's startup reconcile runs in the background from
        // setUp; if it lands between the row insert below (partPath="")
        // and the .part write, clampSegments trusts 0 bytes and the
        // resume starts at offset 0 with a plain 200 GET (no 416 ever
        // observed — the CI signature). Awaiting the engine ready here
        // removes the window for every caller of this helper.
        // CI-fix-38 round 2: awaited on the kit that owns the row —
        // a decorator kit has its own engine whose startup reconcile
        // must also have finished before seeding.
        useKit.engine.awaitReady()
        val url = server.url(scenario)
        val now = System.currentTimeMillis()
        val id = useKit.repository.insert(
            DownloadEntity(
                url = url,
                finalUrl = url,
                fileName = "file.bin",
                mimeType = "application/octet-stream",
                totalBytes = server.fileSize(),
                etag = etag,
                etagWeak = etagWeak,
                lastModified = lastModified,
                contentHash = contentHash,
                transferKind = TransferKind.RANGE,
                status = DownloadStatus.PAUSED,
                partPath = "",
                downloadedBytes = partBytes,
                createdAt = now,
                updatedAt = now,
            ),
        )
        val partFile = File(useKit.partDir, "$id.part")
        partFile.writeBytes(
            FakeHarness.deterministicBytes(server.fileSize(), generation)
                .copyOf(partBytes.toInt()),
        )
        useKit.repository.update(
            useKit.repository.get(id)!!.copy(partPath = partFile.absolutePath),
        )
        return id
    }

    /**
     * Inserts a row with a multi-segment table (T040): [downloadedPerSegment]
     * holds each segment's durable offset; the segments tile `[0, total)`
     * contiguously. The `.part` holds [partBytes] of generation-[generation]
     * content — shorter than the durable total when the test wants a
     * truncated `.part`. [status] is PAUSED for a resume test, RUNNING for
     * a crash-leftover reconcile test. Returns the row id.
     */
    private suspend fun insertPausedSegmentsRow(
        scenario: String,
        downloadedPerSegment: List<Long>,
        partBytes: Long,
        generation: Int = 1,
        status: DownloadStatus = DownloadStatus.PAUSED,
    ): Long {
        // CI-20: same seeding-race guard as insertPausedRow — await the
        // engine ready before inserting the crafted row, so the startup
        // reconcile cannot land inside the seeding window and clamp the
        // durable offsets to 0. Safe for the direct-reconcile test too:
        // it calls Recovery.reconcile() explicitly, and the engine's
        // startup reconcile having already finished only removes
        // interference.
        kit.engine.awaitReady()
        val url = server.url(scenario)
        val now = System.currentTimeMillis()
        val total = server.fileSize()
        val id = kit.repository.insert(
            DownloadEntity(
                url = url,
                finalUrl = url,
                fileName = "file.bin",
                mimeType = "application/octet-stream",
                totalBytes = total,
                etag = strongEtag(generation),
                lastModified = lastModified,
                transferKind = TransferKind.RANGE,
                status = status,
                partPath = "",
                downloadedBytes = downloadedPerSegment.sum(),
                createdAt = now,
                updatedAt = now,
            ),
        )
        val partFile = File(kit.partDir, "$id.part")
        partFile.writeBytes(
            FakeHarness.deterministicBytes(total, generation)
                .copyOf(partBytes.toInt()),
        )
        kit.repository.update(
            kit.repository.get(id)!!.copy(partPath = partFile.absolutePath),
        )
        val segmentSize = total / downloadedPerSegment.size
        downloadedPerSegment.forEachIndexed { index, downloaded ->
            val start = index * segmentSize
            val end = if (index == downloadedPerSegment.lastIndex) total - 1 else start + segmentSize - 1
            kit.repository.insertSegment(
                SegmentEntity(
                    downloadId = id,
                    segmentIndex = index,
                    startByte = start,
                    endByte = end,
                    downloadedBytes = downloaded,
                    state = SegmentState.PENDING,
                ),
            )
        }
        return id
    }

    /** Parses `Range: bytes=A-B` / `bytes=A-` into an interval, or null. */
    private fun parseRangeInterval(range: String?): Pair<Long, Long>? {
        if (range == null) return null
        val spec = range.removePrefix("bytes=")
        val dash = spec.indexOf('-')
        if (dash < 0) return null
        val start = spec.substring(0, dash).toLongOrNull() ?: return null
        val end = spec.substring(dash + 1).takeIf { it.isNotEmpty() }?.toLongOrNull()
            ?: (server.fileSize() - 1)
        return start to end
    }

    @Test
    fun `validator-match resume continues from the saved offset with no byte fetched twice`() = runBlocking {
        val id = insertPausedRow("range-ok", half)
        // Slice to this test's own log entries: the shared harness log
        // is append-only across the run (`RealHarness.reset()` is a
        // no-op), and other tests download the same `range-ok` file —
        // an un-sliced read reports their ranges as overlaps (proven by
        // the T045 full gate).
        val logBefore = server.log().size
        kit.engine.resume(id)
        awaitStatus(id, DownloadStatus.COMPLETED)
        val row = kit.repository.get(id)!!
        assertEquals(server.expectedHash(1), row.actualHash)
        assertEquals(server.fileSize(), row.downloadedBytes)

        // No byte range fetched twice: the 1-byte probe (0-0) and the
        // resume range (half..end) must not overlap, and there must be
        // exactly one non-probe ranged request for this file.
        val ranges = server.log().drop(logBefore)
            .filter { it.path.endsWith("/range-ok/file.bin") }
            .mapNotNull { it.range }
        val intervals = ranges.mapNotNull { parseRangeInterval(it) }
        assertTrue("resume must fetch the second half exactly once", intervals.any { it.first == half })
        for (i in intervals.indices) {
            for (j in i + 1 until intervals.size) {
                val (aStart, aEnd) = intervals[i]
                val (bStart, bEnd) = intervals[j]
                // The probe's 1-byte range (0-0) never overlaps a resume
                // range that starts at half; any other overlap is a
                // re-downloaded byte.
                if (aStart == 0L && aEnd == 0L || bStart == 0L && bEnd == 0L) continue
                assertTrue("ranges $aStart-$aEnd and $bStart-$bEnd overlap", aEnd < bStart || bEnd < aStart)
            }
        }
        // The resume sent If-Range with the strong ETag.
        assertTrue(
            server.log().any { it.path.endsWith("/range-ok/file.bin") && it.ifRange == strongEtag(1) },
        )
    }

    @Test
    fun `validator-mismatch resume restarts from zero and never splices`() = runBlocking {
        // Row claims generation 2; the server still serves generation 1.
        val id = insertPausedRow("range-ok", half, generation = 2, etag = strongEtag(2))
        kit.engine.resume(id)
        awaitStatus(id, DownloadStatus.COMPLETED)
        val row = kit.repository.get(id)!!
        // Final bytes are generation 1 throughout — never a splice of
        // gen-2 head + gen-1 tail.
        assertEquals(server.expectedHash(1), row.actualHash)
        assertEquals(server.fileSize(), row.downloadedBytes)
        // The restart re-downloaded from zero (a request with no Range).
        assertTrue(
            "restart must fetch from zero",
            server.log().any { it.path.endsWith("/range-ok/file.bin") && it.range == null },
        )
    }

    /**
     * Engine-power (2026-12-05): a 200 to a ranged resume SKIPS the
     * durable prefix instead of restarting from zero — when the
     * re-probe proved identity (the range-200 server sends a strong
     * ETag + Last-Modified). The old leg asserted the restart (FR-026
     * as written); the restart now stands only when identity is
     * UNPROVEN (see the both-null guard leg below). Fails pre-fix
     * (the transfer restarts from zero, sending an un-ranged
     * request), passes post-fix (one ranged transfer, RESUME_BY_SKIP
     * on the diagnostic sink).
     */
    @Test
    fun `200 to a ranged resume skips the durable prefix when identity is proven`() = runBlocking {
        val lines = mutableListOf<String>()
        val skipKit = EngineTestKit(server, logcatRecorder = { _, message -> lines.add(message) })
        try {
            val id = insertPausedRow("range-200", half, useKit = skipKit)
            val logBefore = server.log().size
            skipKit.engine.resume(id)
            awaitStatus(id, DownloadStatus.COMPLETED, useKit = skipKit)
            val row = skipKit.repository.get(id)!!
            assertEquals(server.expectedHash(1), row.actualHash)
            assertEquals(server.fileSize(), row.downloadedBytes)
            // No byte re-fetched: no request without a Range (a restart
            // from zero would send one), and the single transfer range
            // starts at the checkpointed offset.
            val entries = server.log().drop(logBefore)
                .filter { it.path.endsWith("/range-200/file.bin") }
            assertTrue("skip-resume must never fetch from zero", entries.none { it.range == null })
            val intervals = entries.mapNotNull { parseRangeInterval(it.range) }
                .filterNot { it.first == 0L && it.second == 0L } // the re-probe
            assertEquals("exactly one transfer range after the resume", 1, intervals.size)
            assertEquals("the transfer must start at the checkpointed offset", half, intervals[0].first)
            assertTrue("the A4 line must name the skip decision", lines.any { it.contains("RESUME_BY_SKIP") })
        } finally {
            skipKit.close()
        }
    }

    /**
     * Engine-power (2026-12-05): the phone bug — a host that answers
     * every ranged GET with 200 and sends no ETag/Last-Modified,
     * only `X-Goog-Hash` (Google Drive video-download links, proven
     * live 2026-12-05). The row carries the hash from the enqueue
     * probe; the resume re-probe compares it, proves identity, and
     * the transfer skips the durable prefix instead of restarting
     * from zero. Fails pre-fix (no contentHash anywhere → both-null
     * → RESUME_UNSAFE_NO_VALIDATOR → un-ranged restart).
     */
    @Test
    fun `range-ignored resume with matching content hash skips the durable prefix`() = runBlocking {
        val lines = mutableListOf<String>()
        val skipKit = EngineTestKit(server, logcatRecorder = { _, message -> lines.add(message) })
        try {
            val id = insertPausedRow(
                "range-ignored", half,
                etag = null, lastModified = null,
                contentHash = FakeHarness.RANGE_IGNORED_CONTENT_HASH,
                useKit = skipKit,
            )
            val logBefore = server.log().size
            skipKit.engine.resume(id)
            awaitStatus(id, DownloadStatus.COMPLETED, useKit = skipKit)
            val row = skipKit.repository.get(id)!!
            assertEquals(server.expectedHash(1), row.actualHash)
            assertEquals(server.fileSize(), row.downloadedBytes)
            assertEquals(
                "the hash survives the resume",
                FakeHarness.RANGE_IGNORED_CONTENT_HASH, row.contentHash,
            )
            val entries = server.log().drop(logBefore)
                .filter { it.path.endsWith("/range-ignored/file.bin") }
            assertTrue("skip-resume must never fetch from zero", entries.none { it.range == null })
            val intervals = entries.mapNotNull { parseRangeInterval(it.range) }
                .filterNot { it.first == 0L && it.second == 0L } // the re-probe
            assertEquals("exactly one transfer range after the resume", 1, intervals.size)
            assertEquals("the transfer must start at the checkpointed offset", half, intervals[0].first)
            assertTrue("the A4 line must name the skip decision", lines.any { it.contains("RESUME_BY_SKIP") })
            assertTrue("the A5 line must name the skip", lines.any { it.contains("Resume by skip") })
        } finally {
            skipKit.close()
        }
    }

    /**
     * Build 14 phone verdict, Bug 1 (2026-12-11): on the Google
     * video host the owner paused twice during the resume-by-skip
     * and the row sat frozen at 5 MB / 1.2 GB, 0.0 MB/s, while data
     * flowed at 63 KB/s — every pause restarts the skip from byte 0
     * (the server answers 200 from byte 0), and the skip phase
     * emitted no progress at all, so a healthy download looked dead.
     * The skip must report itself: a pause DURING the skip, then a
     * second resume, must still complete — and skip-phase Progress
     * events (real network throughput + skipped/total) must be
     * observable on BOTH resumes, so the row can show "Resuming…"
     * instead of silence. The `range-ignored-slow` scenario throttles
     * the host to 256 KiB/s, so the 512 KiB skip takes ~2 s and a
     * pause mid-skip is deterministic instead of a race.
     */
    @Test
    fun `pause during resume-by-skip reports the skip honestly and still completes on the second resume`() =
        runBlocking {
            val seen = mutableListOf<DownloadEvent.Progress>()
            val id = insertPausedRow(
                "range-ignored-slow", half,
                etag = null, lastModified = null,
                contentHash = FakeHarness.RANGE_IGNORED_CONTENT_HASH,
            )
            val collectJob = kit.scope.launch(start = CoroutineStart.UNDISPATCHED) {
                kit.engine.observe(id).collect { event ->
                    if (event is DownloadEvent.Progress) seen.add(event)
                }
            }
            try {
                // Resume #1: wait until the skip is visible, then
                // pause mid-skip (as the owner did on the phone).
                kit.engine.resume(id)
                withTimeout(60_000) {
                    while (seen.none { it.skipTotalBytes == half && it.skippedBytes > 0 }) delay(50)
                }
                val skipEventsResume1 = seen.filter { it.skipTotalBytes == half }
                assertTrue(
                    "the skip must report live progress, not silence",
                    skipEventsResume1.isNotEmpty(),
                )
                assertTrue(
                    "skip speed must be real network throughput, not 0",
                    skipEventsResume1.any { it.bytesPerSecond > 0 },
                )
                assertTrue(
                    "the bar must stay at the durable bytes during the skip (never inflated)",
                    skipEventsResume1.all { it.downloadedBytes == half },
                )
                // Pause mid-skip: nothing new may have landed — the
                // durable offset is still the checkpointed prefix.
                kit.engine.pause(id)
                awaitStatus(id, DownloadStatus.PAUSED)
                assertEquals(half, kit.repository.get(id)!!.downloadedBytes)

                // Resume #2: the skip restarts from byte 0 (the
                // server starts at byte 0) but reports itself again,
                // and the download then completes with a valid hash.
                seen.clear()
                kit.engine.resume(id)
                withTimeout(60_000) {
                    while (seen.none { it.skipTotalBytes == half && it.skippedBytes > 0 }) delay(50)
                }
                assertTrue(
                    "the second resume must report its skip too",
                    seen.any {
                        it.skipTotalBytes == half && it.skippedBytes > 0 && it.bytesPerSecond > 0
                    },
                )
                awaitStatus(id, DownloadStatus.COMPLETED)
                val row = kit.repository.get(id)!!
                assertEquals(server.fileSize(), row.downloadedBytes)
                assertEquals(server.expectedHash(1), row.actualHash)
            } finally {
                collectJob.cancel()
            }
        }

    /**
     * Engine-power (2026-12-05): the same host, but the stored hash
     * no longer matches the server's — the file changed. The resume
     * MUST restart from zero (FILE_CHANGED) and adopt the server's
     * fresh hash, so the next resume compares against the new file.
     * The restart passes the re-probe to `restartDownload`, so the
     * adopted hash lands on the row (a restart that kept the stale
     * hash would restart from zero on EVERY later resume too).
     */
    @Test
    fun `range-ignored resume restarts when the content hash changes`() = runBlocking {
        val id = insertPausedRow(
            "range-ignored", half,
            etag = null, lastModified = null,
            contentHash = "crc32c=AAAAAAAAAAAAAAAAAAAAAA==",
        )
        val logBefore = server.log().size
        kit.engine.resume(id)
        awaitStatus(id, DownloadStatus.COMPLETED)
        val row = kit.repository.get(id)!!
        assertEquals(server.expectedHash(1), row.actualHash)
        assertEquals(server.fileSize(), row.downloadedBytes)
        // The hash mismatch proved a changed file — the restart
        // re-downloaded from zero and adopted the server's hash.
        assertTrue(
            "a changed file must restart from zero",
            server.log().drop(logBefore).any {
                it.path.endsWith("/range-ignored/file.bin") && it.range == null
            },
        )
        assertEquals(
            "the restart must adopt the server's fresh hash",
            FakeHarness.RANGE_IGNORED_CONTENT_HASH, row.contentHash,
        )
    }

    @Test
    fun `416 on resume restarts cleanly instead of looping or crashing`() = runBlocking {
        // Offset == size: the server answers 416 to bytes=size-.
        val id = insertPausedRow("out-of-range-416", server.fileSize())
        kit.engine.resume(id)
        awaitStatus(id, DownloadStatus.COMPLETED)
        val row = kit.repository.get(id)!!
        assertEquals(server.expectedHash(1), row.actualHash)
        assertEquals(server.fileSize(), row.downloadedBytes)
        assertTrue(
            "the 416 must have been observed",
            server.log().any { it.path.endsWith("/out-of-range-416/file.bin") && it.status == 416 },
        )
    }

    /**
     * CI-fix-38 (Fix 3, round 2 update): a row with NO stored
     * validators resumes from the durable offset when the resume
     * re-probe PROVIDES fresh validators — the engine adopts them
     * (mirroring the parallel path's 2026-11-27 SC-12.2 fix) instead
     * of restarting from zero. The old assertion (a restart, i.e. a
     * request with no Range) described the pre-Fix-3 behaviour that
     * restarted EVERY validator-less file on the phone (Bug B); it
     * is superseded by this leg. The 1 MiB fake file is below the
     * 2 MiB split floor, so no parallel upgrade fires and this leg
     * pins the single-stream re-probe itself.
     */
    @Test
    fun `no-validator resume adopts the re-probe validators and continues from the saved offset`() = runBlocking {
        val id = insertPausedRow("range-ok", half, etag = null, lastModified = null)
        // Slice to this test's own log entries: the shared harness log
        // is append-only across the run, and other tests download the
        // same `range-ok` file.
        val logBefore = server.log().size
        kit.engine.resume(id)
        awaitStatus(id, DownloadStatus.COMPLETED)
        val row = kit.repository.get(id)!!
        assertEquals(server.expectedHash(1), row.actualHash)
        assertEquals(server.fileSize(), row.downloadedBytes)
        assertTrue("the resume must adopt the server's fresh etag", row.etag != null)
        assertTrue("the resume must adopt the server's fresh last-modified", row.lastModified != null)
        // No byte re-fetched: exactly one non-probe transfer range,
        // starting at the checkpointed offset — and no request without
        // a Range at all, which is what a restart from zero would send.
        // (The raw entries, not a mapNotNull'd list: dropping the
        // nulls first would make the no-restart check vacuous.)
        val entries = server.log().drop(logBefore)
            .filter { it.path.endsWith("/range-ok/file.bin") }
        assertTrue(
            "resume must fetch from the saved offset, never from zero",
            entries.none { it.range == null },
        )
        val intervals = entries.mapNotNull { parseRangeInterval(it.range) }
            .filterNot { it.first == 0L && it.second == 0L } // the re-probe
        assertEquals("exactly one transfer range after the resume", 1, intervals.size)
        assertEquals("the transfer must start at the checkpointed offset", half, intervals[0].first)
    }

    /**
     * CI-fix-38 round 2 — the "never splice blindly" guard, kept
     * explicitly: when the row has NO validators AND the resume
     * re-probe ALSO returns none, there is nothing to adopt and
     * nothing to compare against, so the resume MUST restart from
     * zero (RESUME_UNSAFE_NO_VALIDATOR) instead of splicing the tail
     * onto unvalidated bytes. The fake harness always sends
     * ETag/Last-Modified, so no scenario can produce this case —
     * the leg strips the validators with a decorating probe client
     * (same seam as ResumeHarnessTest's decoy probe), leaving the
     * server, the row and the transfer untouched. Engine-power
     * (2026-12-05): the strip covers all four validators — weak
     * ETag and content hash included — and the leg asserts none of
     * them is ever adopted.
     */
    @Test
    fun `no-validator resume restarts from zero when the re-probe also returns no validators`() = runBlocking {
        val realProbe = OkHttpProbeClient(OkHttpClient.Builder().followRedirects(false).build())
        val strippingProbe = object : ProbeClient {
            override suspend fun probe(url: String, headers: Map<String, String>) =
                realProbe.probe(url, headers).copy(
                    etag = null,
                    etagWeak = null,
                    lastModified = null,
                    contentHash = null,
                )
        }
        val stripKit = EngineTestKit(server, probeClientOverride = strippingProbe)
        try {
            val id = insertPausedRow(
                "range-ok", half, etag = null, lastModified = null, useKit = stripKit,
            )
            val logBefore = server.log().size
            stripKit.engine.resume(id)
            awaitStatus(id, DownloadStatus.COMPLETED, useKit = stripKit)
            val row = stripKit.repository.get(id)!!
            assertEquals(server.expectedHash(1), row.actualHash)
            assertEquals(server.fileSize(), row.downloadedBytes)
            // The restart re-downloaded from zero (a request with no
            // Range) — and no validator was ever adopted, because the
            // re-probe supplied none.
            assertTrue(
                "unsafe resume must restart from zero",
                server.log().drop(logBefore).any {
                    it.path.endsWith("/range-ok/file.bin") && it.range == null
                },
            )
            assertTrue("no validator may be adopted from a validator-less re-probe", row.etag == null)
            assertTrue("no last-modified may be adopted from a validator-less re-probe", row.lastModified == null)
            assertTrue("no content hash may be adopted from a validator-less re-probe", row.contentHash == null)
        } finally {
            stripKit.close()
        }
    }

    /**
     * Engine-power (2026-12-05): a weak ETag IS an identity
     * validator (RFC 9110 §8.8.3 weak comparison — equal opaque tags
     * mean the same file), not diagnostics-only. The decorating probe
     * strips Last-Modified so the weak ETag is the ONLY validator on
     * both sides: pre-fix the resume restarted (the no-validator arm
     * saw no strong ETag and no Last-Modified); post-fix it resumes
     * from the offset by range. The weak value is never sent as
     * `If-Range` — the transport sends the strong ETag else
     * Last-Modified only, so no request carries a `W/` If-Range.
     */
    @Test
    fun `weak etag validates resume identity when it is the only validator`() = runBlocking {
        val realProbe = OkHttpProbeClient(OkHttpClient.Builder().followRedirects(false).build())
        val weakOnlyProbe = object : ProbeClient {
            override suspend fun probe(url: String, headers: Map<String, String>) =
                realProbe.probe(url, headers).copy(lastModified = null)
        }
        val weakKit = EngineTestKit(server, probeClientOverride = weakOnlyProbe)
        try {
            val probe = weakKit.probeClient.probe(server.url("weak-etag"))
            assertNull("weak ETag must not be stored as a strong validator", probe.etag)
            assertTrue("weak ETag is recorded", probe.etagWeak?.startsWith("W/") == true)
            val id = insertPausedRow(
                "weak-etag", half, etag = null, etagWeak = probe.etagWeak, lastModified = null,
                useKit = weakKit,
            )
            val logBefore = server.log().size
            weakKit.engine.resume(id)
            awaitStatus(id, DownloadStatus.COMPLETED, useKit = weakKit)
            val row = weakKit.repository.get(id)!!
            assertEquals(server.expectedHash(1), row.actualHash)
            assertEquals(server.fileSize(), row.downloadedBytes)
            // Resumed from the offset, never from zero.
            assertTrue(
                "weak-etag resume must never fetch from zero",
                server.log().drop(logBefore).none {
                    it.path.endsWith("/weak-etag/file.bin") && it.range == null
                },
            )
            // No request ever carried a W/ value as If-Range.
            assertTrue(
                server.log().none { it.ifRange?.startsWith("W/") == true },
            )
        } finally {
            weakKit.close()
        }
    }

    @Test
    fun `durability ordering - fsync happens before the room checkpoint commit`() = runBlocking {
        // One shared event list: the recording writer appends "force",
        // the repository appends "commit:<id>:<bytes>" — the order in
        // this list IS the durability order (FR-035).
        val events = mutableListOf<String>()
        val repository = InMemoryRepository(events)
        val engine = EngineImpl(
            repository = repository,
            probeClient = kit.probeClient,
            downloadClient = kit.downloadClient,
            partDir = kit.partDir,
            deviceProfile = kit.deviceProfile,
            healthBus = kit.healthBus,
            healLog = kit.healLog,
            spacePreflight = kit.spacePreflight,
            publisher = kit.publisher,
            recovery = Recovery(repository, kit.partDir, deletePending = { uri -> kit.publisher.deletePending(uri) }),
            linkRefresher = null,
            executionHost = null,
            faultHooks = null,
            scope = kit.scope,
            delayMs = { kit.delays.add(it) },
            writerFactory = { file -> RecordingSegmentWriter(file, events) },
        )
        val id = engine.enqueue(EnqueueRequest(server.url("range-ok")))
        withTimeout(60_000) {
            while (repository.get(id)?.status != DownloadStatus.COMPLETED) delay(50)
        }
        val firstForce = events.indexOf("force")
        val firstCommit = events.indexOfFirst { it.startsWith("commit:") }
        assertTrue("at least one fsync must happen", firstForce >= 0)
        assertTrue("at least one checkpoint commit must happen", firstCommit >= 0)
        assertTrue("fsync must precede the first commit, got $events", firstForce < firstCommit)
    }

    @Test
    fun `checkpoint cadence follows the device tier`() {
        assertEquals(3_000L, DeviceProfile(DeviceTier.LOW, 3_000).checkpointIntervalMs)
        assertEquals(2_000L, DeviceProfile(DeviceTier.MID, 2_000).checkpointIntervalMs)
        assertEquals(1_000L, DeviceProfile(DeviceTier.HIGH, 1_000).checkpointIntervalMs)
        assertEquals(
            3_000L,
            DeviceProfile.fromSignals(true, 512, 8L * 1024 * 1024 * 1024, 8).checkpointIntervalMs,
        )
        assertEquals(
            2_000L,
            DeviceProfile.fromSignals(false, 256, 4L * 1024 * 1024 * 1024, 6).checkpointIntervalMs,
        )
        assertEquals(
            1_000L,
            DeviceProfile.fromSignals(false, 512, 8L * 1024 * 1024 * 1024, 8).checkpointIntervalMs,
        )
    }

    @Test
    fun `resume on COMPLETED and CANCELLED rows is a no-op`() = runBlocking {
        // B21 deliberate behavior change: this leg used to pin
        // resume() as a no-op on FAILED too. A manual retry now
        // resumes the same FAILED row (FailedRowRetryTest proves the
        // playlist and direct shapes); COMPLETED and CANCELLED stay
        // no-op.
        val doneId = kit.engine.enqueue(EnqueueRequest(server.url("range-ok")))
        awaitStatus(doneId, DownloadStatus.COMPLETED)
        kit.engine.resume(doneId)
        assertEquals(DownloadStatus.COMPLETED, kit.repository.get(doneId)!!.status)

        val cancelId = kit.engine.enqueue(EnqueueRequest(server.url("slow")))
        kit.engine.cancel(cancelId)
        assertEquals(DownloadStatus.CANCELLED, kit.repository.get(cancelId)!!.status)
        kit.engine.resume(cancelId)
        assertEquals(DownloadStatus.CANCELLED, kit.repository.get(cancelId)!!.status)
    }

    @Test
    fun `pause returns only after the offset is fsynced and checkpointed`() = runBlocking {
        val id = kit.engine.enqueue(EnqueueRequest(server.url("slow")))
        // Slow serves 1 MiB at 256 KiB/s (~4 s): wait until it is RUNNING,
        // then pause mid-flight and check the durable offset survived.
        withTimeout(60_000) {
            while (kit.repository.get(id)?.status != DownloadStatus.RUNNING) delay(50)
        }
        delay(1_500)
        kit.engine.pause(id)
        val row = kit.repository.get(id)!!
        assertEquals(DownloadStatus.PAUSED, row.status)
        assertTrue("paused offset must be durable and non-zero", row.downloadedBytes > 0)
        assertTrue("paused offset must not exceed the file", row.downloadedBytes < server.fileSize())
        val partFile = File(row.partPath)
        assertTrue("part file must hold at least the checkpointed bytes", partFile.length() >= row.downloadedBytes)
        // And the download still finishes from that offset.
        kit.engine.resume(id)
        awaitStatus(id, DownloadStatus.COMPLETED)
        assertEquals(server.expectedHash(1), kit.repository.get(id)!!.actualHash)
    }

    // ---- T040: per-segment trust rule (contract engine-2.1-delta.md §6) ----

    @Test
    fun `per-segment trust rule clamps each segment to its verified offset`() {
        val recovery = Recovery(
            kit.repository, kit.partDir,
            deletePending = { uri -> kit.publisher.deletePending(uri) },
        )
        val segment = SegmentEntity(
            downloadId = 1, segmentIndex = 0,
            startByte = 100, endByte = 199, downloadedBytes = 60,
        )
        // Fully on disk: trusted = durable.
        assertEquals(60, recovery.trustedBytes(segment, 1_000))
        // .part shorter than the durable offset: trusted = on-disk bytes.
        assertEquals(30, recovery.trustedBytes(segment, 130))
        // .part ends exactly at the segment start: nothing trusted.
        assertEquals(0, recovery.trustedBytes(segment, 100))
        // Durable offset beyond the segment length: clamped to the length.
        assertEquals(100, recovery.trustedBytes(segment.copy(downloadedBytes = 150), 1_000))
        // Missing .part: nothing trusted for any segment.
        assertEquals(0, recovery.trustedBytes(segment, null))
        // Unknown segment length (open-ended): trusted = min(durable, on-disk).
        val open = segment.copy(endByte = null, downloadedBytes = 80)
        assertEquals(80, recovery.trustedBytes(open, 1_000))
        assertEquals(30, recovery.trustedBytes(open, 130))
    }

    @Test
    fun `reconcile clamps every segment to its trusted offset and sums the total`() = runBlocking {
        // Crash leftover: RUNNING row, two segments with durable offsets
        // total/4 and 3*total/8, but the .part was truncated to 5*total/8
        // — so segment 1's durable offset exceeds its on-disk bytes
        // (total/8). Fractions of the file size, so the test holds on the
        // 1 MiB fake and the 64 MiB real harness alike.
        val total = server.fileSize()
        val id = insertPausedSegmentsRow(
            scenario = "range-ok",
            downloadedPerSegment = listOf(total / 4, 3 * total / 8),
            partBytes = 5 * total / 8,
            status = DownloadStatus.RUNNING,
        )
        val recovery = Recovery(
            kit.repository, kit.partDir,
            deletePending = { uri -> kit.publisher.deletePending(uri) },
        )
        val report = recovery.reconcile()
        assertTrue("nothing to re-publish", report.republishIds.isEmpty())
        val row = kit.repository.get(id)!!
        assertEquals(DownloadStatus.PAUSED, row.status)
        // Total is the sum of the trusted per-segment offsets: 1/4 + 1/8.
        assertEquals(3 * total / 8, row.downloadedBytes)
        val segments = kit.repository.getSegments(id).sortedBy { it.segmentIndex }
        assertEquals("segment 0 keeps its fully-trusted offset", total / 4, segments[0].downloadedBytes)
        assertEquals("segment 1 is clamped to its on-disk bytes", total / 8, segments[1].downloadedBytes)
    }

    @Test
    fun `truncated part restarts a segment from its verified offset`() = runBlocking {
        // Same truncated layout as the reconcile test, but as a PAUSED
        // row resumed by the engine: segment 0 resumes from its durable
        // total/4, segment 1 from its verified 5*total/8 (total/8 on disk
        // past its total/2 start) — neither restarts from zero.
        val total = server.fileSize()
        val id = insertPausedSegmentsRow(
            scenario = "range-ok",
            downloadedPerSegment = listOf(total / 4, 3 * total / 8),
            partBytes = 5 * total / 8,
        )
        val logBefore = server.log().size
        kit.engine.resume(id)
        awaitStatus(id, DownloadStatus.COMPLETED)
        val row = kit.repository.get(id)!!
        assertEquals(server.expectedHash(1), row.actualHash)
        assertEquals(server.fileSize(), row.downloadedBytes)
        val ranges = server.log().drop(logBefore)
            .filter { it.path.endsWith("/range-ok/file.bin") }
            .mapNotNull { parseRangeInterval(it.range) }
            .filterNot { it.first == 0L && it.second == 0L } // the re-probe
        assertTrue("segment 0 must resume from its verified offset total/4", ranges.any { it.first == total / 4 })
        assertTrue("segment 1 must resume from its verified offset 5*total/8", ranges.any { it.first == 5 * total / 8 })
        assertTrue(
            "no segment may restart from zero or from its un-trusted offset",
            ranges.none { it.first == 0L || it.first == half },
        )
    }
}
