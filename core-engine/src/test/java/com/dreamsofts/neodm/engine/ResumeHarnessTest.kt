package com.dreamsofts.neodm.engine

import com.dreamsofts.neodm.data.DownloadEntity
import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.data.SegmentEntity
import com.dreamsofts.neodm.data.SegmentState
import com.dreamsofts.neodm.data.TransferKind
import com.dreamsofts.neodm.network.OkHttpProbeClient
import com.dreamsofts.neodm.network.ProbeClient
import com.dreamsofts.neodm.network.ProbeResult
import java.io.File
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

/**
 * Harness-backed resume tests (T043, FR-024–FR-028, FR-030, FR-037,
 * quickstart V4/V5, SC-003/SC-004).
 *
 * Against live harness scenarios: `dropped-connection`,
 * `reset-connection`, `mid-download-change` (ETag flip → restart, never
 * splice), `weak-etag` (weak ETag validates resume identity, never sent
 * as If-Range), `range-200`, `range-ignored` (200-only host with an
 * `X-Goog-Hash` as its sole validator → resume by skipping the durable
 * prefix), `out-of-range-416`. The harness request log (`/__harness/log`) proves
 * no byte range is fetched twice on an unchanged-file resume.
 *
 * Runs against the embedded fake harness by default; against the real
 * harness when `NEODM_HARNESS_BASE_URL` is set.
 */
class ResumeHarnessTest {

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
        timeoutMs: Long = 120_000,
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

    /**
     * No two fetched ranges for [scenario] overlap (the 1-byte probe
     * excepted). Scoped to entries added after [fromIndex]: the real
     * harness's request log is append-only for the whole run
     * (`RealHarness.reset()` is a no-op), so an un-sliced read sees
     * other tests' downloads of the same scenario and reports their
     * ranges as overlaps (proven by the T045 full gate).
     */
    private fun assertNoRangeFetchedTwice(scenario: String, fromIndex: Int = 0) {
        val intervals = server.log().drop(fromIndex)
            .filter { it.path.endsWith("/$scenario/file.bin") }
            .mapNotNull { parseRangeInterval(it.range) }
            .filterNot { it.first == 0L && it.second == 0L }
        for (i in intervals.indices) {
            for (j in i + 1 until intervals.size) {
                val (aStart, aEnd) = intervals[i]
                val (bStart, bEnd) = intervals[j]
                assertTrue(
                    "ranges $aStart-$aEnd and $bStart-$bEnd overlap — a byte was fetched twice",
                    aEnd < bStart || bEnd < aStart,
                )
            }
        }
    }

    /** These tests need the real 64 MiB harness; the 1 MiB fake cannot form 8+ segments. */
    private fun requireRealHarness(): RealHarness {
        assumeTrue("needs the real harness (NEODM_HARNESS_BASE_URL)", server is RealHarness)
        return server as RealHarness
    }

    /**
     * Ranges requested for one test's download, identified by its `?t=`
     * tag (T038–T040a): the real harness routes on the bare path (the
     * query never affects the scenario) but logs `pathWithQuery`, so the
     * tag attributes log entries to exactly one test. That attribution
     * is what makes the assertions sound: the harness appends a log
     * entry only after its response is fully served (or the write
     * fails), so on the throttled `slow` scenario entries materialize
     * ~32 s after the request started — long after a log-size snapshot
     * taken at pause/resume time — and entries from a previous test in
     * the same run can materialize during this test. Slicing the shared
     * log by size is therefore racy; the tag is not. The 1-byte probe
     * (`Range: bytes=0-0`) is excluded.
     */
    private fun rangesFor(tag: String, scenario: String): List<Pair<Long, Long>> =
        server.log()
            .filter { it.path.endsWith("/$scenario/file.bin?t=$tag") }
            .mapNotNull { parseRangeInterval(it.range) }
            .filterNot { it.first == 0L && it.second == 0L }

    /**
     * Waits until this test's log entries have materialized: at least
     * [minCount] ranges for [tag]/[scenario] are present and the count
     * has been stable for 2 s. Needed because the harness logs a request
     * only after serving it — the post-resume ranges of a `slow`
     * download are still streaming when the client already completed
     * (publish hashes the file after the last byte is read, while the
     * server appends the entry only after its write loop ends).
     */
    private suspend fun awaitLogSettled(tag: String, scenario: String, minCount: Int, timeoutMs: Long = 90_000) {
        withTimeout(timeoutMs) {
            var lastCount = -1
            var stableSince = System.currentTimeMillis()
            while (true) {
                val count = rangesFor(tag, scenario).size
                val now = System.currentTimeMillis()
                if (count != lastCount) {
                    lastCount = count
                    stableSince = now
                } else if (count >= minCount && now - stableSince >= 2_000) {
                    return@withTimeout
                }
                delay(500)
            }
        }
    }

    // ---- B-1 (phone verdict #3, 2026-12-04): resume re-probe strands the row in REFRESHING_LINK ----

    /**
     * Seeds a PAUSED parallel row against [scenario] with durable
     * bytes, the crafted-row pattern from AvLegTest / the 416 leg:
     * the 1 MiB fake file is below SegmentPlanner's 2 MiB split floor,
     * so the two-segment table is seeded by hand (the parallel
     * supervisor runs only with >1 segment). [partBytes] is how many
     * deterministic bytes the `.part` file holds: the durable prefix
     * for the strand legs (they never transfer), the full file for
     * the re-drive leg (segment 1's durable span must exist on disk
     * or its worker would leave a hole and the publish hash fail).
     * The row carries the fake harness's gen-1 validators, so a
     * 200 re-probe matches and resumes from the checkpointed offset.
     */
    private suspend fun seedPausedParallelRow(
        useKit: EngineTestKit,
        scenario: String,
        partBytes: Long = server.fileSize() / 2,
    ): Long {
        useKit.engine.awaitReady()
        val total = server.fileSize()
        val url = server.url(scenario)
        val now = System.currentTimeMillis()
        val id = useKit.repository.insert(
            DownloadEntity(
                url = url,
                finalUrl = url,
                fileName = "file.bin",
                mimeType = "application/octet-stream",
                totalBytes = total,
                etag = "\"$total-1\"",
                lastModified = "Wed, 01 Jan 2025 00:00:00 GMT",
                transferKind = TransferKind.RANGE,
                status = DownloadStatus.PAUSED,
                partPath = "",
                downloadedBytes = total / 2,
                createdAt = now,
                updatedAt = now,
            ),
        )
        val partFile = File(useKit.partDir, "$id.part")
        partFile.writeBytes(FakeHarness.deterministicBytes(total, 1).copyOf(partBytes.toInt()))
        useKit.repository.update(useKit.repository.get(id)!!.copy(partPath = partFile.absolutePath))
        val half = total / 2
        useKit.repository.insertSegment(
            SegmentEntity(
                downloadId = id,
                segmentIndex = 0,
                startByte = 0,
                endByte = half - 1,
                downloadedBytes = half / 2,
                state = SegmentState.PENDING,
            ),
        )
        useKit.repository.insertSegment(
            SegmentEntity(
                downloadId = id,
                segmentIndex = 1,
                startByte = half,
                endByte = total - 1,
                downloadedBytes = half / 2,
                state = SegmentState.PENDING,
            ),
        )
        return id
    }

    /**
     * B-1 regression: the parallel resume re-probe 410s and the
     * refresher never resolves. Before the fix the row stranded in
     * REFRESHING_LINK forever (no worker, no second transfer request,
     * no timeout); now the bounded refresh await fails honestly as
     * FAILED / LINK_EXPIRED, visible as "Failed" with a working
     * Retry. The kit's 2 s refresh timeout stands in for the
     * production 5 min bound — the leg proves the bound fires, not
     * the wall-clock value. (Build-13 phone verdict, 2026-12-11: a
     * 403 is no longer the expiry stand-in — the probe 403 fails
     * honestly at once — so this leg uses the 410 `signed-url-expiry`
     * scenario, the genuine-expiry stand-in.)
     */
    @Test
    fun `parallel resume re-probe 410 with a never-resolving refresher fails honestly instead of stranding`() = runBlocking {
        val neverRefresher = LinkRefresher { delay(Long.MAX_VALUE); null }
        val b1kit = EngineTestKit(server, linkRefresher = neverRefresher, refreshTimeoutMs = 2_000)
        try {
            val id = seedPausedParallelRow(b1kit, "signed-url-expiry")
            val logBefore = server.log().size
            b1kit.engine.resume(id)
            awaitStatus(id, DownloadStatus.FAILED, timeoutMs = 30_000, useKit = b1kit)
            val row = b1kit.repository.get(id)!!
            assertEquals("LINK_EXPIRED", row.errorReason)
            // The only request after the resume is the re-probe itself
            // (the 1-byte probe): no segment worker ever opened a
            // transfer — the strand's "no second transfer request"
            // signature, now ending in an honest failure instead.
            val afterResume = server.log().drop(logBefore)
                .filter { it.path.endsWith("/signed-url-expiry/file.bin") }
            assertTrue("the resume must have issued its re-probe", afterResume.isNotEmpty())
            assertTrue(
                "no transfer request may follow the failed re-probe",
                afterResume.all { it.range == "bytes=0-0" },
            )
        } finally {
            b1kit.close()
        }
    }

    /**
     * B-1, 410 leg: a re-probe 410 with no refresher registered fails
     * honestly at once (the `:5927` branch) — pins that the stuck form
     * needs a present-but-never-resolving refresher. On the real
     * harness an unsigned `signed-url-expiry` URL answers 403
     * (invalid signature) instead of 410 — the same AuthExpired
     * outcome (cf. ErrorHarnessTest's 410 leg) — so the leg is named
     * for both statuses.
     */
    @Test
    fun `parallel resume re-probe 403 or 410 with null refresher fails honestly`() = runBlocking {
        val id = seedPausedParallelRow(kit, "signed-url-expiry")
        kit.engine.resume(id)
        awaitStatus(id, DownloadStatus.FAILED, timeoutMs = 30_000)
        val row = kit.repository.get(id)!!
        assertEquals("LINK_EXPIRED", row.errorReason)
    }

    /**
     * Build-13 phone verdict (2026-12-11), second-resume leg: while the
     * row sits in REFRESHING_LINK with a first refresh still pending,
     * a second manual resume must NOT cancel it and re-drive a fresh
     * refresh — the old re-drive opened a new visible referer tab on
     * every tap (the log's tabs 5, 7, 9). The tap only tells the user
     * the refresh is in progress (the UI toasts); the FIRST refresh
     * still completes the download. The refresher's single call
     * resolves after a 3 s delay (inside the kit's 60 s timeout), so
     * the second resume provably lands while the first await is still
     * pending. The fresh link points at the working `range-ok`
     * scenario for the same deterministic file, so the validators
     * match and the resume continues from the checkpointed offsets.
     * (The seed is the 410 `signed-url-expiry` scenario: a 403 is no
     * longer the expiry stand-in.)
     */
    @Test
    fun `second manual resume during a refresh does not re-drive the refresh`() = runBlocking {
        val refreshCalls = AtomicInteger(0)
        val countingRefresher = LinkRefresher {
            refreshCalls.incrementAndGet()
            delay(3_000) // The first refresh takes a while to resolve.
            RefreshedLink(
                url = server.url("range-ok"),
                fileName = "file.bin",
                totalBytes = server.fileSize(),
                etag = "\"${server.fileSize()}-1\"",
            )
        }
        val b1kit = EngineTestKit(server, linkRefresher = countingRefresher, refreshTimeoutMs = 60_000)
        try {
            val id = seedPausedParallelRow(b1kit, "signed-url-expiry", partBytes = server.fileSize())
            b1kit.engine.resume(id)
            awaitStatus(id, DownloadStatus.REFRESHING_LINK, timeoutMs = 30_000, useKit = b1kit)
            // The refresh await is launched async: wait until the first
            // call has actually started (not just the row parked), so
            // the second resume below provably lands on a live await
            // instead of racing an unscheduled job.
            withTimeout(30_000) {
                while (refreshCalls.get() < 1) delay(50)
            }

            b1kit.engine.resume(id)
            // No re-drive: the refresher is still on its first (and
            // only) call — a short settle so a re-drive would have
            // registered, well before the first call resolves at 3 s.
            delay(500)
            assertEquals("the second resume must not re-drive the refresh", 1, refreshCalls.get())
            awaitStatus(id, DownloadStatus.COMPLETED, timeoutMs = 60_000, useKit = b1kit)
            assertEquals("the first refresh still completes the download", 1, refreshCalls.get())
            val row = b1kit.repository.get(id)!!
            assertEquals(server.expectedHash(1), row.actualHash)
            assertEquals(server.fileSize(), row.downloadedBytes)
        } finally {
            b1kit.close()
        }
    }

    /**
     * B-1 control leg: a re-probe 200 with matching validators resumes
     * from the checkpointed offset with no byte range fetched twice —
     * the happy path the fix must not change. Single-stream (one
     * segment) against `range-ok`, crafted-row form of the existing
     * `:481` leg so it runs on the 1 MiB fake harness too.
     */
    @Test
    fun `resume after pause re-probes once and transfers from the durable offset`() = runBlocking {
        kit.engine.awaitReady()
        val total = server.fileSize()
        val url = server.url("range-ok")
        val now = System.currentTimeMillis()
        val id = kit.repository.insert(
            DownloadEntity(
                url = url,
                finalUrl = url,
                fileName = "file.bin",
                mimeType = "application/octet-stream",
                totalBytes = total,
                etag = "\"$total-1\"",
                lastModified = "Wed, 01 Jan 2025 00:00:00 GMT",
                transferKind = TransferKind.RANGE,
                status = DownloadStatus.PAUSED,
                partPath = "",
                downloadedBytes = total / 2,
                createdAt = now,
                updatedAt = now,
            ),
        )
        val partFile = File(kit.partDir, "$id.part")
        partFile.writeBytes(FakeHarness.deterministicBytes(total, 1).copyOf((total / 2).toInt()))
        kit.repository.update(kit.repository.get(id)!!.copy(partPath = partFile.absolutePath))
        kit.repository.insertSegment(
            SegmentEntity(
                downloadId = id,
                segmentIndex = 0,
                startByte = 0,
                endByte = total - 1,
                downloadedBytes = total / 2,
                state = SegmentState.PENDING,
            ),
        )
        val logBefore = server.log().size
        kit.engine.resume(id)
        awaitStatus(id, DownloadStatus.COMPLETED, timeoutMs = 60_000)
        val row = kit.repository.get(id)!!
        assertEquals(server.expectedHash(1), row.actualHash)
        assertEquals(total, row.downloadedBytes)
        // Exactly one transfer request after the resume, starting at
        // the checkpointed offset — the 1-byte re-probe excepted — so
        // no durable byte was fetched twice.
        val ranges = server.log().drop(logBefore)
            .filter { it.path.endsWith("/range-ok/file.bin") }
            .mapNotNull { parseRangeInterval(it.range) }
            .filterNot { it.first == 0L && it.second == 0L }
        assertEquals("exactly one transfer range after the resume", 1, ranges.size)
        assertEquals("the transfer must start at the checkpointed offset", total / 2, ranges[0].first)
        assertEquals("the transfer must run to the end of the file", total - 1, ranges[0].second)
    }

    // ---- T038: parallel pause → resume (SC-005) ----

    @Test
    fun `parallel pause-resume fetches no durable byte twice`() = runBlocking {
        requireRealHarness()
        // The tag scopes this download's log entries (see rangesFor): the
        // shared harness log is append-only across tests in the run.
        val tag = "t038-" + System.nanoTime()
        val id = kit.engine.enqueue(EnqueueRequest(server.url("slow") + "?t=$tag", requestedConnections = 8))
        withTimeout(60_000) {
            while (kit.repository.get(id)?.status != DownloadStatus.RUNNING) delay(50)
        }
        delay(1_500)
        kit.engine.pause(id)
        val paused = kit.repository.get(id)!!
        assertEquals(DownloadStatus.PAUSED, paused.status)
        assertTrue("pause must have saved a durable offset", paused.downloadedBytes > 0)
        // Snapshot every segment's durable offset at the pause: the
        // pre-pause full-segment ranges overlap the post-resume tails BY
        // CONSTRUCTION, so the old whole-log no-overlap check cannot work
        // for parallel downloads — the assertion is per segment instead.
        val durableAtPause = kit.repository.getSegments(id)
            .associate { it.segmentIndex to it.downloadedBytes }
        assertEquals("all 8 segments must exist", 8, durableAtPause.size)
        assertTrue("at least one segment must have durable bytes", durableAtPause.values.sum() > 0)

        kit.engine.resume(id)
        awaitStatus(id, DownloadStatus.COMPLETED)
        val row = kit.repository.get(id)!!
        assertEquals(server.expectedHash(1), row.actualHash)
        assertEquals(server.fileSize(), row.downloadedBytes)
        // Per segment (8 initial fetches + 8 resume fetches): exactly one
        // range starts at the segment start (the initial fetch) and
        // exactly one starts at segment start + durable (the resume
        // fetch); no range starts strictly between — that would re-fetch
        // a durable byte. A segment with durable 0 legitimately resumes
        // from its start, so it has two ranges there and no distinct
        // resume offset.
        awaitLogSettled(tag, "slow", minCount = 16)
        val ranges = rangesFor(tag, "slow")
        val segments = kit.repository.getSegments(id)
        for (segment in segments) {
            val durable = durableAtPause[segment.segmentIndex] ?: 0L
            val starts = ranges.filter { it.first in segment.startByte..(segment.endByte ?: Long.MAX_VALUE) }
                .map { it.first }
            if (durable > 0) {
                assertEquals("exactly one initial fetch per segment", 1, starts.count { it == segment.startByte })
                assertEquals(
                    "exactly one resume fetch per segment, from its durable offset",
                    1, starts.count { it == segment.startByte + durable },
                )
                assertTrue(
                    "no range may start inside the durable span",
                    starts.none { it > segment.startByte && it < segment.startByte + durable },
                )
            } else {
                assertTrue(
                    "a segment with no durable bytes resumes from its start",
                    starts.count { it == segment.startByte } in 1..2,
                )
            }
        }
    }

    // ---- T039: engine restart against persisted state (SC-006, local form) ----

    @Test
    fun `engine restart against persisted state resumes from durable offsets`() = runBlocking {
        requireRealHarness()
        // Engine 1: its own scope + REAL delays, so cancelling the scope
        // is the local form of killing the app process mid-download — no
        // pause(), no graceful checkpoint-on-exit beyond what the workers
        // already committed. The kit's engine is never used here: its
        // scope is shared and its delays are recorded, not waited.
        val scope1 = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val engine1 = EngineImpl(
            repository = kit.repository,
            probeClient = kit.probeClient,
            downloadClient = kit.downloadClient,
            partDir = kit.partDir,
            deviceProfile = kit.deviceProfile,
            healthBus = kit.healthBus,
            healLog = kit.healLog,
            spacePreflight = kit.spacePreflight,
            publisher = kit.publisher,
            recovery = Recovery(kit.repository, kit.partDir, deletePending = { uri -> kit.publisher.deletePending(uri) }),
            linkRefresher = null,
            executionHost = null,
            faultHooks = null,
            scope = scope1,
            delayMs = { delay(it) },
            stallWatchdogThresholdMs = kit.stallWatchdogThresholdMs,
            engineSettings = kit.engineSettings,
            workerDispatcher = kit.workerDispatcher,
        )
        try {
            // The tag scopes this download's log entries (see rangesFor).
            val tag = "t039-" + System.nanoTime()
            val id = engine1.enqueue(EnqueueRequest(server.url("slow") + "?t=$tag", requestedConnections = 8))
            // Wait until the download is RUNNING with durable bytes checkpointed.
            withTimeout(60_000) {
                while (true) {
                    val row = kit.repository.get(id)
                    if (row?.status == DownloadStatus.RUNNING && row.downloadedBytes > 0) break
                    delay(50)
                }
            }
            val durableBefore = kit.repository.getSegments(id)
                .associate { it.segmentIndex to it.downloadedBytes }
            assertTrue("must have durable bytes before the kill", durableBefore.values.sum() > 0)
            // A JVM unit test cannot kill the app process — and cancelling
            // the engine's scope alone does NOT stop the workers: their
            // OkHttp `call.execute()` is a blocking read on the worker
            // dispatcher, the read loop only checks the engine's own
            // pause/cancel flags (never coroutine cancellation), and the
            // dispatcher's runningCalls() is empty during body streaming
            // (a sync call leaves the dispatcher once its headers
            // arrive) — proven 2026-11-26: a scope cancel left all 8
            // workers serving their full 8 MiB over 32 s, and the
            // dispatcher reported 0 running calls mid-download. So the
            // kill is simulated in two steps: (1) pause() stops the
            // workers promptly (it cancels their calls and checkpoints);
            // (2) the leftover state is rolled back to the pre-pause
            // snapshot — row RUNNING, segments at their snapshotted
            // durable offsets, `.part` left at its longer post-pause
            // length — exactly as a process kill would leave it (bytes
            // written but never checkpointed). The fresh engine must
            // reconcile that leftover and resume from the snapshotted
            // offsets.
            engine1.pause(id)
            val pausedRow = kit.repository.get(id)!!
            assertEquals(DownloadStatus.PAUSED, pausedRow.status)
            for (segment in kit.repository.getSegments(id)) {
                val durable = durableBefore[segment.segmentIndex] ?: 0L
                kit.repository.updateSegment(segment.copy(downloadedBytes = durable))
            }
            kit.repository.update(
                pausedRow.copy(
                    status = DownloadStatus.RUNNING,
                    downloadedBytes = durableBefore.values.sum(),
                ),
            )
            scope1.cancel()
            withTimeout(30_000) { scope1.coroutineContext[Job]!!.join() }
            assertEquals(
                "the leftover must still be RUNNING until a fresh engine reconciles it",
                DownloadStatus.RUNNING, kit.repository.get(id)!!.status,
            )

            // Engine 2: a fresh instance against the SAME repository and
            // the SAME .part file. Its startup reconcile (ready) converts
            // the RUNNING leftover to PAUSED and clamps every segment to
            // its trusted offset; resume then continues from there.
            val scope2 = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val engine2 = EngineImpl(
                repository = kit.repository,
                probeClient = kit.probeClient,
                downloadClient = kit.downloadClient,
                partDir = kit.partDir,
                deviceProfile = kit.deviceProfile,
                healthBus = kit.healthBus,
                healLog = kit.healLog,
                spacePreflight = kit.spacePreflight,
                publisher = kit.publisher,
                recovery = Recovery(kit.repository, kit.partDir, deletePending = { uri -> kit.publisher.deletePending(uri) }),
                linkRefresher = null,
                executionHost = null,
                faultHooks = null,
                scope = scope2,
                delayMs = { delay(it) },
                stallWatchdogThresholdMs = kit.stallWatchdogThresholdMs,
                engineSettings = kit.engineSettings,
                workerDispatcher = kit.workerDispatcher,
            )
            try {
                engine2.resume(id)
                awaitStatus(id, DownloadStatus.COMPLETED)
                val row = kit.repository.get(id)!!
                assertEquals(server.expectedHash(1), row.actualHash)
                assertEquals(server.fileSize(), row.downloadedBytes)
                // Zero DURABLE bytes re-downloaded, per segment: exactly
                // one range starts at the segment start (engine 1's
                // initial fetch — a restart from zero would add a second
                // one); at least one range starts at or after the
                // snapshotted durable offset (engine 2's resume fetch —
                // >=, not ==, because the workers may have checkpointed
                // more bytes between the snapshot and the kill); and no
                // range starts strictly between the segment start and
                // the snapshotted durable offset (that would re-fetch a
                // durable byte). Un-checkpointed tail bytes MAY be
                // re-fetched within the checkpoint-interval bound.
                awaitLogSettled(tag, "slow", minCount = 16)
                val ranges = rangesFor(tag, "slow")
                val segments = kit.repository.getSegments(id)
                for (segment in segments) {
                    val durable = durableBefore[segment.segmentIndex] ?: 0L
                    val starts = ranges.filter { it.first in segment.startByte..(segment.endByte ?: Long.MAX_VALUE) }
                        .map { it.first }
                    // Gate fix 2026-11-28 (round 3): the "exactly one"
                    // assert only holds for segments that HAD durable
                    // bytes at the snapshot — the snapshot requires only
                    // the TOTAL to be > 0, so a slow segment may sit at
                    // durable == 0, and its resume legitimately starts
                    // at the segment start (a second fetch from zero:
                    // there is nothing durable to resume from). The
                    // product is correct there; the assertion was too
                    // strict. For a zero-durable segment the count is
                    // the initial fetch plus at most one resume-from-zero.
                    if (durable > 0) {
                        assertEquals("exactly one initial fetch per segment", 1, starts.count { it == segment.startByte })
                    } else {
                        assertTrue(
                            "a zero-durable segment is fetched at most twice from its start (initial + resume-from-zero)",
                            starts.count { it == segment.startByte } in 1..2,
                        )
                    }
                    if (durable > 0) {
                        assertTrue(
                            "a resume fetch must start at or after the durable offset",
                            starts.any { it >= segment.startByte + durable },
                        )
                        assertTrue(
                            "no range may start inside the durable span",
                            starts.none { it > segment.startByte && it < segment.startByte + durable },
                        )
                    }
                }
            } finally {
                scope2.cancel()
            }
        } finally {
            scope1.cancel()
        }
    }

    // ---- T040a: FR-026 validator-mismatch restart (parallel) ----

    @Test
    fun `parallel validator-mismatch restart re-downloads from zero with a file-changed reason`() = runBlocking {
        requireRealHarness()
        // Gate fix 2026-11-28 (round 3): this test runs on a no-steal
        // kit. The assertion below reads the FINAL segment table and
        // requires every segment start to have been fetched at least
        // twice — but with work-stealing on, a thief creates a mid-file
        // segment during the resumed run (run 2: start 65027328) that
        // is fetched exactly once, so the assertion fails on a segment
        // the restart never owned. Stealing is SC-001's subject, not
        // this test's; with resplitting off the split stays the planned
        // two halves, and the flip + restart behaviour is unchanged.
        val noSteal = EngineTestKit(server, resplittingEnabled = false)
        try {
        // Two connections: each segment is exactly half the file, and the
        // mid-download-change scenario flips its generation only when one
        // response serves >= 50% of the file — so two segments is the
        // parallel count that triggers the flip (8 segments of 1/8 never
        // do; the flip fires on the first segment request, serving gen-1,
        // and the second request already sees gen-2).
        // The tag scopes this download's log entries (see rangesFor).
        val tag = "t040a-" + System.nanoTime()
        val id = noSteal.engine.enqueue(
            EnqueueRequest(server.url("mid-download-change") + "?t=$tag", requestedConnections = 2),
        )
        // Poll for RUNNING with durable bytes, then pause immediately:
        // on the real harness this scenario is unthrottled, so a fixed
        // delay would let the download finish before the pause.
        withTimeout(60_000) {
            while (true) {
                val row = noSteal.repository.get(id)
                if (row?.status == DownloadStatus.RUNNING && row.downloadedBytes > 0) break
                delay(50)
            }
        }
        noSteal.engine.pause(id)
        val paused = noSteal.repository.get(id)!!
        assertEquals(DownloadStatus.PAUSED, paused.status)
        assertTrue("pause must have saved durable offsets", paused.downloadedBytes > 0)
        assertTrue("row must carry the gen-1 ETag", paused.etag != null)

        noSteal.engine.resume(id)
        // The restart carries a clear file-changed reason while it
        // re-downloads (cleared on completion, like every error reason).
        var sawFileChangedReason = false
        withTimeout(120_000) {
            while (true) {
                val row = noSteal.repository.get(id)
                if (row?.errorReason == "FILE_CHANGED") {
                    sawFileChangedReason = true
                    break
                }
                if (row?.status == DownloadStatus.COMPLETED) break
                delay(50)
            }
        }
        awaitStatus(id, DownloadStatus.COMPLETED, useKit = noSteal)
        val row = noSteal.repository.get(id)!!
        assertEquals(server.expectedHash(2), row.actualHash)
        assertEquals(server.fileSize(), row.downloadedBytes)
        assertTrue("the restart must have carried a clear file-changed reason", sawFileChangedReason)
        // The whole download restarted from zero (never splice): every
        // segment was fetched at least twice from its start — once
        // before the flip (gen-1) and once after the restart (gen-2).
        // Which run restarts depends on a harness race (the second
        // segment request may see gen-2 and restart pre-pause via the
        // 200 path, or both may see gen-1 and restart at the resume
        // re-probe); in the pre-pause case the resumed gen-2 download
        // legitimately continues from its own durable offsets, so
        // mid-segment tail ranges are allowed — the "from zero" proof
        // is the repeated fetch from each segment start, and the hash
        // above proves no gen-1 byte survived. A run with no restart
        // at all has exactly one fetch per segment start and fails here.
        awaitLogSettled(tag, "mid-download-change", minCount = 4)
        val segmentStarts = noSteal.repository.getSegments(id).map { it.startByte }.toSet()
        val ranges = rangesFor(tag, "mid-download-change")
        assertTrue("the restart must have re-fetched the file", ranges.isNotEmpty())
        for (start in segmentStarts) {
            assertTrue(
                "segment starting at $start must have been fetched from zero at least twice (initial + restart)",
                ranges.count { it.first == start } >= 2,
            )
        }
        } finally {
            noSteal.close()
        }
    }

    @Test
    fun `pause-resume on an unchanged file fetches no byte range twice`() = runBlocking {
        requireRealHarness()
        // Tagged + per-segment, like `parallel pause-resume fetches no
        // durable byte twice`: the old whole-log no-overlap check cannot
        // work for parallel downloads — the pre-pause full-segment
        // ranges overlap the post-resume tails BY CONSTRUCTION, and the
        // shared harness log is append-only across tests (proven by the
        // T045 full gate).
        val tag = "t039b-" + System.nanoTime()
        val id = kit.engine.enqueue(EnqueueRequest(server.url("slow") + "?t=$tag", requestedConnections = 8))
        withTimeout(60_000) {
            while (kit.repository.get(id)?.status != DownloadStatus.RUNNING) delay(50)
        }
        delay(1_500)
        kit.engine.pause(id)
        val paused = kit.repository.get(id)!!
        assertEquals(DownloadStatus.PAUSED, paused.status)
        assertTrue("pause must have saved a durable offset", paused.downloadedBytes > 0)
        val durableAtPause = kit.repository.getSegments(id)
            .associate { it.segmentIndex to it.downloadedBytes }
        assertEquals("all 8 segments must exist", 8, durableAtPause.size)
        assertTrue("at least one segment must have durable bytes", durableAtPause.values.sum() > 0)

        kit.engine.resume(id)
        awaitStatus(id, DownloadStatus.COMPLETED)
        val row = kit.repository.get(id)!!
        assertEquals(server.expectedHash(1), row.actualHash)
        assertEquals(server.fileSize(), row.downloadedBytes)
        awaitLogSettled(tag, "slow", minCount = 16)
        val ranges = rangesFor(tag, "slow")
        val segments = kit.repository.getSegments(id)
        for (segment in segments) {
            val durable = durableAtPause[segment.segmentIndex] ?: 0L
            val starts = ranges.filter { it.first in segment.startByte..(segment.endByte ?: Long.MAX_VALUE) }
                .map { it.first }
            if (durable > 0) {
                assertEquals("exactly one initial fetch per segment", 1, starts.count { it == segment.startByte })
                assertEquals(
                    "exactly one resume fetch per segment, from its durable offset",
                    1, starts.count { it == segment.startByte + durable },
                )
                assertTrue(
                    "no range may start inside the durable span",
                    starts.none { it > segment.startByte && it < segment.startByte + durable },
                )
            } else {
                assertTrue(
                    "a segment with no durable bytes resumes from its start",
                    starts.count { it == segment.startByte } in 1..2,
                )
            }
        }
    }

    @Test
    fun `dropped-connection recovers and completes with matching hash`() = runBlocking {
        // Single-stream (requestedConnections = 1): the drop fault fires
        // only on requests WITHOUT a Range header, and parallel workers
        // always range — a parallel download would never see the fault.
        // fromIndex scopes the overlap check to this test's own entries:
        // the shared harness log is append-only across the run.
        val fromIndex = server.log().size
        val id = kit.engine.enqueue(
            EnqueueRequest(server.url("dropped-connection"), requestedConnections = 1),
        )
        awaitStatus(id, DownloadStatus.COMPLETED)
        val row = kit.repository.get(id)!!
        assertEquals(server.expectedHash(1), row.actualHash)
        assertEquals(server.fileSize(), row.downloadedBytes)
        assertNoRangeFetchedTwice("dropped-connection", fromIndex)
    }

    @Test
    fun `reset-connection recovers and completes with matching hash`() = runBlocking {
        // Single-stream, like dropped-connection: the reset fault fires
        // only on un-ranged requests.
        val fromIndex = server.log().size
        val id = kit.engine.enqueue(
            EnqueueRequest(server.url("reset-connection"), requestedConnections = 1),
        )
        awaitStatus(id, DownloadStatus.COMPLETED)
        val row = kit.repository.get(id)!!
        assertEquals(server.expectedHash(1), row.actualHash)
        assertEquals(server.fileSize(), row.downloadedBytes)
        assertNoRangeFetchedTwice("reset-connection", fromIndex)
    }

    @Test
    fun `mid-download-change restarts from zero and matches the new file`() = runBlocking {
        // The flip happens when the first full download starts (the
        // server is generation 2 from then on) — so the change is only
        // visible on resume: pause mid-download, resume re-probes, sees
        // the flipped ETag, refuses to splice, restarts from zero, and
        // the final hash is generation 2 throughout.
        // Single-stream (requestedConnections = 1): the scenario flips
        // its generation only when one response serves >= 50% of the
        // file (the fault offset) — with 8 parallel segments of 1/8
        // each, no response ever reaches it and the flip never fires
        // (proven by the T045 full gate: the download finished with
        // the gen-1 hash). A single response serves the whole file, so
        // the flip fires mid-download, as the test intends — and the
        // restart from zero is a plain GET, which is what the
        // unranged-request count below proves.
        val id = kit.engine.enqueue(
            EnqueueRequest(server.url("mid-download-change"), requestedConnections = 1),
        )
        withTimeout(60_000) {
            while (kit.repository.get(id)?.status != DownloadStatus.RUNNING) delay(50)
        }
        // Wait for a MID-download durable window instead of a fixed
        // delay: on localhost the 64 MiB download finishes in ~600 ms,
        // so a fixed 1.5 s delay pauses a COMPLETED row (proven by the
        // T045 full gate). The durable (Room) offset tracks live bytes
        // within one checkpoint interval, so the window is wide.
        // CI-36: the window was hardcoded for the 64 MiB real harness
        // (8–48 MiB); on the 1 MiB fake it could never be reached and
        // the test always threw "download finished before the pause
        // window". Scale it to the file size (1/8–3/4): 8–48 MiB on the
        // real harness, 128–768 KiB on the fake. The flip fires at 50%,
        // inside the window on both.
        val total = server.fileSize()
        withTimeout(60_000) {
            while (true) {
                val row = kit.repository.get(id)
                if (row?.status == DownloadStatus.RUNNING &&
                    row.downloadedBytes in total / 8 until total * 3 / 4
                ) break
                if (row?.status == DownloadStatus.COMPLETED) {
                    throw AssertionError("download finished before the pause window")
                }
                delay(50)
            }
        }
        kit.engine.pause(id)
        assertEquals(DownloadStatus.PAUSED, kit.repository.get(id)!!.status)

        kit.engine.resume(id)
        awaitStatus(id, DownloadStatus.COMPLETED, timeoutMs = 120_000)
        val row = kit.repository.get(id)!!
        assertEquals(server.expectedHash(2), row.actualHash)
        assertEquals(server.fileSize(), row.downloadedBytes)
        // The restart re-downloaded the whole file from zero (a second
        // full, unranged fetch after the pause).
        assertTrue(
            "the changed file must have been re-downloaded from zero",
            server.log().count { it.path.endsWith("/mid-download-change/file.bin") && it.range == null } >= 2,
        )
    }

    @Test
    fun `weak-etag download completes - weak etag is recorded as an identity validator`() = runBlocking {
        val id = kit.engine.enqueue(EnqueueRequest(server.url("weak-etag")))
        awaitStatus(id, DownloadStatus.COMPLETED)
        val row = kit.repository.get(id)!!
        assertEquals(server.expectedHash(1), row.actualHash)
        assertEquals(server.fileSize(), row.downloadedBytes)
        assertTrue("row must carry no strong ETag", row.etag == null)
        // Engine-power (2026-12-05): the weak ETag is an identity
        // validator (RFC 9110 §8.8.3), not diagnostics-only — a
        // weak-only resume compares it. It is never SENT as If-Range.
        assertTrue("weak ETag is recorded", row.etagWeak?.startsWith("W/") == true)
        assertTrue(
            "no request may carry a W/ value as If-Range",
            server.log().none { it.ifRange?.startsWith("W/") == true },
        )
    }

    @Test
    fun `range-200 download completes in stream mode when range is ignored`() = runBlocking {
        val id = kit.engine.enqueue(EnqueueRequest(server.url("range-200")))
        awaitStatus(id, DownloadStatus.COMPLETED)
        val row = kit.repository.get(id)!!
        assertEquals(server.expectedHash(1), row.actualHash)
        assertEquals(server.fileSize(), row.downloadedBytes)
        assertTrue("probe must have found no range support", row.transferKind.name == "STREAM")
        // Engine-power (2026-12-05): the row carries the strong
        // validators the resume-by-skip path compares on a later
        // pause/resume (ResumeTest pins the skip itself).
        assertTrue("row must carry the strong ETag", row.etag != null)
        assertTrue("row must carry Last-Modified", row.lastModified != null)
    }

    @Test
    fun `out-of-range offset is handled with a clean restart, no retry loop`() = runBlocking {
        // CI-54: await startup first. The engine's `ready` async runs
        // the startup reconcile in the background; if it lands after
        // the insert below but before the part file is written, it sees
        // partPath="" and no .part on disk, so clampSegments trusts 0
        // bytes and clamps the row's downloadedBytes to 0. The resume
        // then starts at offset 0 with a plain 200 GET instead of the
        // ranged bytes=size- request, so no 416 is ever observed (the
        // download still completes with the right hash — only the 416
        // assertion fails, exactly the CI run 46738095825 signature).
        // Awaiting ready here makes the reconcile finish on the empty
        // database before the row exists.
        kit.engine.awaitReady()
        // Craft a PAUSED row whose durable offset is exactly the file size,
        // so the resume asks for bytes=size- and the server answers 416.
        val url = server.url("out-of-range-416")
        val now = System.currentTimeMillis()
        val id = kit.repository.insert(
            com.dreamsofts.neodm.data.DownloadEntity(
                url = url,
                finalUrl = url,
                fileName = "file.bin",
                mimeType = "application/octet-stream",
                totalBytes = server.fileSize(),
                etag = "\"${server.fileSize()}-1\"",
                lastModified = "Wed, 01 Jan 2025 00:00:00 GMT",
                transferKind = com.dreamsofts.neodm.data.TransferKind.RANGE,
                status = DownloadStatus.PAUSED,
                partPath = "",
                downloadedBytes = server.fileSize(),
                createdAt = now,
                updatedAt = now,
            ),
        )
        val partFile = File(kit.partDir, "$id.part")
        partFile.writeBytes(FakeHarness.deterministicBytes(server.fileSize(), 1))
        kit.repository.update(kit.repository.get(id)!!.copy(partPath = partFile.absolutePath))

        kit.engine.resume(id)
        awaitStatus(id, DownloadStatus.COMPLETED)
        val row = kit.repository.get(id)!!
        assertEquals(server.expectedHash(1), row.actualHash)
        assertEquals(server.fileSize(), row.downloadedBytes)
        assertTrue(
            "the 416 must have been observed exactly as a restart trigger",
            server.log().any { it.path.endsWith("/out-of-range-416/file.bin") && it.status == 416 },
        )
        assertTrue("no retry storm: the download finished promptly", kit.delays.size < 5)
    }

    // ---- CI-fix-38 (Fix 3): STREAM resume with no validators ----

    /**
     * The single-stream mirror of the parallel SC-12.2 fix: a STREAM
     * row with no stored ETag/Last-Modified must adopt the resume
     * re-probe's fresh validators and resume from the durable offset
     * — not restart from zero (RESUME_UNSAFE_NO_VALIDATOR), which is
     * what the phone saw on EVERY file (Bug B). The 1 MiB fake file
     * is below the split floor, so the resume stays single-stream
     * and this leg pins the STREAM path itself, not the upgrade.
     */
    @Test
    fun `stream resume with no validators adopts the fresh ones and re-fetches zero bytes`() = runBlocking {
        kit.engine.awaitReady()
        val total = server.fileSize()
        val offset = total / 2
        val url = server.url("range-ok")
        val now = System.currentTimeMillis()
        val id = kit.repository.insert(
            DownloadEntity(
                url = url,
                finalUrl = url,
                fileName = "file.bin",
                mimeType = "application/octet-stream",
                totalBytes = total,
                etag = null,
                lastModified = null,
                transferKind = TransferKind.STREAM,
                status = DownloadStatus.PAUSED,
                partPath = "",
                downloadedBytes = offset,
                createdAt = now,
                updatedAt = now,
            ),
        )
        val partFile = File(kit.partDir, "$id.part")
        partFile.writeBytes(FakeHarness.deterministicBytes(total, 1).copyOf(offset.toInt()))
        kit.repository.update(kit.repository.get(id)!!.copy(partPath = partFile.absolutePath))
        kit.repository.insertSegment(
            SegmentEntity(
                downloadId = id,
                segmentIndex = 0,
                startByte = 0,
                endByte = total - 1,
                downloadedBytes = offset,
                state = SegmentState.PENDING,
            ),
        )
        val logBefore = server.log().size
        kit.engine.resume(id)
        awaitStatus(id, DownloadStatus.COMPLETED, timeoutMs = 60_000)
        val row = kit.repository.get(id)!!
        assertEquals(server.expectedHash(1), row.actualHash)
        assertEquals(total, row.downloadedBytes)
        assertTrue("the resume must adopt the server's fresh etag", row.etag != null)
        assertTrue("the resume must adopt the server's fresh last-modified", row.lastModified != null)
        // Exactly one transfer range after the resume, starting at the
        // checkpointed offset — the 1-byte re-probe excepted — so no
        // durable byte was fetched twice.
        val ranges = server.log().drop(logBefore)
            .filter { it.path.endsWith("/range-ok/file.bin") }
            .mapNotNull { parseRangeInterval(it.range) }
            .filterNot { it.first == 0L && it.second == 0L }
        assertEquals("exactly one transfer range after the resume", 1, ranges.size)
        assertEquals("the transfer must start at the checkpointed offset", offset, ranges[0].first)
        assertEquals("the transfer must run to the end of the file", total - 1, ranges[0].second)
    }

    /**
     * CI-fix-38 (Fix 3, regression pin): a 200 answer to a ranged
     * resume is the CORRECT restart — RANGE_IGNORED restarts from
     * zero. The seeded STREAM row carries matching validators, so
     * the re-probe resumes; the `no-range` server then ignores the
     * range (200) and the download restarts from zero and completes.
     * The "Range ignored" diagnostic line is the observable record.
     */
    /**
     * Engine-power (2026-12-05): the single-stream mirror of the
     * parallel segment-slice behaviour — a STREAM resume against a
     * range-ignoring server SKIPS the durable prefix instead of
     * restarting from zero, when the re-probe proved identity (the
     * no-range server sends a matching strong ETag + Last-Modified).
     * The old leg asserted the range-ignored restart (FR-026 as
     * written); the restart now stands only when identity is
     * UNPROVEN. Fails pre-fix (the transfer restarts from zero and
     * logs RESTART_FROM_ZERO), passes post-fix (RESUME_BY_SKIP).
     */
    @Test
    fun `stream resume against a range-ignoring server skips the durable prefix and completes`() = runBlocking {
        val diagnostics = Collections.synchronizedList(mutableListOf<String>())
        val diagKit = EngineTestKit(server, logcatRecorder = { tag, msg -> diagnostics.add("$tag $msg") })
        try {
            diagKit.engine.awaitReady()
            val total = server.fileSize()
            val offset = total / 2
            val url = server.url("no-range")
            val now = System.currentTimeMillis()
            val id = diagKit.repository.insert(
                DownloadEntity(
                    url = url,
                    finalUrl = url,
                    fileName = "file.bin",
                    mimeType = "application/octet-stream",
                    totalBytes = total,
                    etag = "\"$total-1\"",
                    lastModified = "Wed, 01 Jan 2025 00:00:00 GMT",
                    transferKind = TransferKind.STREAM,
                    status = DownloadStatus.PAUSED,
                    partPath = "",
                    downloadedBytes = offset,
                    createdAt = now,
                    updatedAt = now,
                ),
            )
            val partFile = File(diagKit.partDir, "$id.part")
            partFile.writeBytes(FakeHarness.deterministicBytes(total, 1).copyOf(offset.toInt()))
            diagKit.repository.update(diagKit.repository.get(id)!!.copy(partPath = partFile.absolutePath))
            diagKit.repository.insertSegment(
                SegmentEntity(
                    downloadId = id,
                    segmentIndex = 0,
                    startByte = 0,
                    endByte = total - 1,
                    downloadedBytes = offset,
                    state = SegmentState.PENDING,
                ),
            )
            val logBefore = server.log().size
            diagKit.engine.resume(id)
            awaitStatus(id, DownloadStatus.COMPLETED, timeoutMs = 60_000, useKit = diagKit)
            val row = diagKit.repository.get(id)!!
            assertEquals(server.expectedHash(1), row.actualHash)
            assertEquals(total, row.downloadedBytes)
            assertTrue(
                "the 200-to-ranged resume must log the skip decision, got $diagnostics",
                diagnostics.any { it.contains("RESUME_BY_SKIP") },
            )
            assertTrue(
                "the transfer must log the skip, got $diagnostics",
                diagnostics.any { it.contains("Resume by skip") },
            )
            assertTrue(
                "no restart from zero may be logged for a proven resume, got $diagnostics",
                diagnostics.none { it.contains("action=RESTART_FROM_ZERO") },
            )
            // No byte re-fetched: the re-probe and the transfer are
            // both ranged — a restart from zero would send an
            // un-ranged request.
            assertTrue(
                "skip-resume must never fetch from zero",
                server.log().drop(logBefore).filter { it.path.endsWith("/no-range/file.bin") }
                    .none { it.range == null },
            )
        } finally {
            diagKit.close()
        }
    }

    // ---- CI-fix-38 (Fix 4): multithreading ----

    /**
     * A probe that answers 206 to the ranged GET on a splittable
     * file must plan a RANGE download with at least 2 segments and
     * fan out with at least 2 distinct segment Range requests.
     */
    @Test
    fun `probe 206 on a splittable file plans range segments and fans out`() = runBlocking {
        val big = FakeHarness(8L * 1024 * 1024)
        val bigKit = EngineTestKit(big)
        try {
            val id = bigKit.engine.enqueue(EnqueueRequest(big.url("range-ok")))
            awaitStatus(id, DownloadStatus.COMPLETED, timeoutMs = 60_000, useKit = bigKit)
            val row = bigKit.repository.get(id)!!
            assertEquals(TransferKind.RANGE, row.transferKind)
            val segments = bigKit.repository.getSegments(id)
            assertTrue("a splittable file must plan at least 2 segments", segments.size >= 2)
            assertEquals(big.expectedHash(1), row.actualHash)
            assertEquals(big.fileSize(), row.downloadedBytes)
            val starts = big.log()
                .filter { it.path.endsWith("/range-ok/file.bin") }
                .mapNotNull { parseRangeInterval(it.range) }
                .filterNot { it.first == 0L && it.second == 0L }
                .map { it.first }.toSet()
            assertTrue("at least 2 distinct segment ranges must have been requested", starts.size >= 2)
        } finally {
            bigKit.close()
            big.close()
        }
    }

    /**
     * The probe robustness half of Fix 4: the first probe answers
     * like a 200-to-ranged-GET server (no range support), so the
     * download plans STREAM — and a later ranged transfer (the
     * resume re-probe, which answers 206) still upgrades the row to
     * RANGE and re-plans segments instead of streaming the rest.
     * The decoy probe fakes only the FIRST probe call; every later
     * probe delegates to the real probe against the same server.
     */
    @Test
    fun `stream row upgrades to range when the resume re-probe proves ranges`() = runBlocking {
        val big = FakeHarness(8L * 1024 * 1024)
        val realProbe = OkHttpProbeClient(OkHttpClient.Builder().followRedirects(false).build())
        val probeCalls = AtomicInteger(0)
        val decoyProbe = object : ProbeClient {
            override suspend fun probe(url: String, headers: Map<String, String>): ProbeResult {
                if (probeCalls.incrementAndGet() == 1) {
                    return ProbeResult(
                        finalUrl = url,
                        redirectTrail = emptyList(),
                        totalBytes = big.fileSize(),
                        rangeSupported = false,
                        etag = "\"${big.fileSize()}-1\"",
                        etagWeak = null,
                        lastModified = "Wed, 01 Jan 2025 00:00:00 GMT",
                        fileName = "file.bin",
                        mimeType = "application/octet-stream",
                        isTrap = false,
                        failureReason = null,
                        httpStatus = 200,
                    )
                }
                return realProbe.probe(url, headers)
            }
        }
        val bigKit = EngineTestKit(big, probeClientOverride = decoyProbe)
        try {
            // "slow" throttles the initial STREAM transfer so the
            // pause lands mid-download with a durable offset.
            val id = bigKit.engine.enqueue(EnqueueRequest(big.url("slow")))
            withTimeout(60_000) {
                while (bigKit.repository.get(id)?.status != DownloadStatus.RUNNING) delay(50)
            }
            withTimeout(60_000) {
                while (true) {
                    val part = bigKit.repository.get(id)?.partPath.orEmpty()
                    if (part.isNotEmpty() && File(part).length() > 0) break
                    delay(50)
                }
            }
            bigKit.engine.pause(id)
            awaitStatus(id, DownloadStatus.PAUSED, timeoutMs = 60_000, useKit = bigKit)
            val paused = bigKit.repository.get(id)!!
            assertTrue("pause must have saved a durable offset", paused.downloadedBytes > 0)
            assertEquals("the 200 probe must have planned STREAM", TransferKind.STREAM, paused.transferKind)
            assertEquals("STREAM plans one whole-file segment", 1, bigKit.repository.getSegments(id).size)
            bigKit.engine.resume(id)
            awaitStatus(id, DownloadStatus.COMPLETED, timeoutMs = 120_000, useKit = bigKit)
            val row = bigKit.repository.get(id)!!
            assertEquals(big.expectedHash(1), row.actualHash)
            assertEquals(big.fileSize(), row.downloadedBytes)
            assertEquals("the 206 re-probe must have upgraded the row to RANGE", TransferKind.RANGE, row.transferKind)
            val segments = bigKit.repository.getSegments(id)
            assertTrue("the upgrade must have re-planned at least 2 segments", segments.size >= 2)
            val starts = big.log()
                .filter { it.path.endsWith("/slow/file.bin") }
                .mapNotNull { parseRangeInterval(it.range) }
                .filterNot { it.first == 0L && it.second == 0L }
                .map { it.first }.toSet()
            assertTrue("the upgraded run must have fanned out over ranges", starts.size >= 2)
        } finally {
            bigKit.close()
            big.close()
        }
    }

    // ---- CI-fix-38 (Fix 7): refreshed-link resume vs restart ----

    /**
     * A refreshed link whose validators CHANGED restarts from zero
     * with REFRESHED_FILE_CHANGED: LinkRefreshed carries resumedFrom
     * 0 and a transfer range re-fetches from byte 0.
     */
    @Test
    fun `refreshed link with changed validators restarts from zero`() = runBlocking {
        val refresher = LinkRefresher {
            RefreshedLink(
                url = server.url("range-ok"),
                fileName = "changed.bin",
                totalBytes = server.fileSize(),
                etag = "\"${server.fileSize()}-1\"",
            )
        }
        val rkit = EngineTestKit(server, linkRefresher = refresher)
        try {
            val id = seedPausedParallelRow(rkit, "signed-url-expiry")
            val logBefore = server.log().size
            val events = Collections.synchronizedList(mutableListOf<DownloadEvent>())
            val collectJob = launch(start = CoroutineStart.UNDISPATCHED) {
                rkit.engine.observe(id).collect { events.add(it) }
            }
            try {
                rkit.engine.resume(id)
                awaitStatus(id, DownloadStatus.COMPLETED, timeoutMs = 60_000, useKit = rkit)
                val refreshed = events.filterIsInstance<DownloadEvent.LinkRefreshed>().singleOrNull()
                assertNotNull("a LinkRefreshed event is expected", refreshed)
                assertEquals("a changed file restarts from zero", 0L, refreshed?.resumedFromOffsetBytes)
                val ranges = server.log().drop(logBefore)
                    .filter { it.path.endsWith("/range-ok/file.bin") }
                    .mapNotNull { parseRangeInterval(it.range) }
                    .filterNot { it.first == 0L && it.second == 0L }
                assertTrue("the restart must re-fetch from zero", ranges.any { it.first == 0L })
                val row = rkit.repository.get(id)!!
                assertEquals(server.expectedHash(1), row.actualHash)
                assertEquals(server.fileSize(), row.downloadedBytes)
            } finally {
                collectJob.cancel()
            }
        } finally {
            rkit.close()
        }
    }

    /**
     * A refreshed link whose validators are UNCHANGED resumes from
     * the durable offset: LinkRefreshed carries resumedFrom == the
     * checkpointed offset and no range starts at byte 0 (the 1-byte
     * re-probe excepted) — zero bytes re-downloaded.
     */
    @Test
    fun `refreshed link with unchanged validators resumes from the durable offset`() = runBlocking {
        val refresher = LinkRefresher {
            RefreshedLink(
                url = server.url("range-ok"),
                fileName = "file.bin",
                totalBytes = server.fileSize(),
                etag = "\"${server.fileSize()}-1\"",
            )
        }
        val rkit = EngineTestKit(server, linkRefresher = refresher)
        try {
            val id = seedPausedParallelRow(rkit, "signed-url-expiry")
            val logBefore = server.log().size
            val events = Collections.synchronizedList(mutableListOf<DownloadEvent>())
            val collectJob = launch(start = CoroutineStart.UNDISPATCHED) {
                rkit.engine.observe(id).collect { events.add(it) }
            }
            try {
                rkit.engine.resume(id)
                awaitStatus(id, DownloadStatus.COMPLETED, timeoutMs = 60_000, useKit = rkit)
                val refreshed = events.filterIsInstance<DownloadEvent.LinkRefreshed>().singleOrNull()
                assertNotNull("a LinkRefreshed event is expected", refreshed)
                assertEquals(
                    "an unchanged file resumes from the durable offset",
                    server.fileSize() / 2, refreshed?.resumedFromOffsetBytes,
                )
                val ranges = server.log().drop(logBefore)
                    .filter { it.path.endsWith("/range-ok/file.bin") }
                    .mapNotNull { parseRangeInterval(it.range) }
                    .filterNot { it.first == 0L && it.second == 0L }
                assertTrue("no range may start at byte 0 on an unchanged resume", ranges.none { it.first == 0L })
                val row = rkit.repository.get(id)!!
                assertEquals(server.expectedHash(1), row.actualHash)
                assertEquals(server.fileSize(), row.downloadedBytes)
            } finally {
                collectJob.cancel()
            }
        } finally {
            rkit.close()
        }
    }
}
