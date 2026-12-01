package com.dreamsofts.neodm.engine

import com.dreamsofts.neodm.data.DownloadStatus
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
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
 * splice), `weak-etag` (weak ETag never validates resume), `range-200`,
 * `out-of-range-416`. The harness request log (`/__harness/log`) proves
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
    fun `weak-etag download completes - weak etag never validates resume`() = runBlocking {
        val id = kit.engine.enqueue(EnqueueRequest(server.url("weak-etag")))
        awaitStatus(id, DownloadStatus.COMPLETED)
        val row = kit.repository.get(id)!!
        assertEquals(server.expectedHash(1), row.actualHash)
        assertEquals(server.fileSize(), row.downloadedBytes)
        assertTrue("row must carry no strong ETag", row.etag == null)
        assertTrue("weak ETag is diagnostics-only", row.etagWeak?.startsWith("W/") == true)
        assertTrue(
            "no request may carry a W/ value as If-Range",
            server.log().none { it.ifRange?.startsWith("W/") == true },
        )
    }

    @Test
    fun `range-200 download completes by restarting from zero when range is ignored`() = runBlocking {
        val id = kit.engine.enqueue(EnqueueRequest(server.url("range-200")))
        awaitStatus(id, DownloadStatus.COMPLETED)
        val row = kit.repository.get(id)!!
        assertEquals(server.expectedHash(1), row.actualHash)
        assertEquals(server.fileSize(), row.downloadedBytes)
        assertTrue("probe must have found no range support", row.transferKind.name == "STREAM")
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
}
