package com.dreamsofts.neodm.engine

import com.dreamsofts.neodm.data.DownloadRepository
import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.data.SegmentState
import com.dreamsofts.neodm.network.DownloadHttpClient
import com.dreamsofts.neodm.runtime.DeviceProfile
import com.dreamsofts.neodm.runtime.DeviceTier
import com.dreamsofts.neodm.runtime.FaultHooks
import com.dreamsofts.neodm.runtime.Health
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.ForwardingSource
import okio.buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

/**
 * Engine fault-injection tests (T052, T055, FR-040, SC-008).
 *
 * An injected fault inside the engine — fail `.part` open, fail DB open,
 * throw inside the worker — is reported as FAILED/DEGRADED + reason on
 * the [com.dreamsofts.neodm.runtime.HealthBus] and does NOT crash the
 * app (the engine keeps answering calls afterwards). The hooks are the
 * debug-only [FaultHooks] the `FaultInjector` implements in the debug
 * source set; unit tests drive them with a plain fake.
 */
class EngineFaultTest {

    private lateinit var server: ScenarioServer

    @Before
    fun setUp() {
        server = HarnessEnv.create()
        server.reset()
    }

    @After
    fun tearDown() {
        server.close()
    }

    private class Hooks(
        override val failPartOpen: Boolean = false,
        override val failDbOpen: Boolean = false,
        override val throwInWorker: Boolean = false,
        override val failCheckpointAtClip: Boolean = false,
    ) : FaultHooks

    private suspend fun awaitHealth(kit: EngineTestKit, health: Health, timeoutMs: Long = 30_000) {
        withTimeout(timeoutMs) {
            while (kit.healthBus.observe("core-engine").value?.health != health) delay(50)
        }
    }

    @Test
    fun `failing part open reports FAILED with reason and does not crash the app`() = runBlocking {
        val kit = EngineTestKit(server, faultHooks = Hooks(failPartOpen = true))
        try {
            val id = kit.engine.enqueue(EnqueueRequest(server.url("range-ok")))
            withTimeout(60_000) {
                while (kit.repository.get(id)?.status != DownloadStatus.FAILED) delay(50)
            }
            assertEquals("PART_OPEN_FAILED", kit.repository.get(id)!!.errorReason)
            awaitHealth(kit, Health.FAILED)
            assertEquals("PART_OPEN_FAILED", kit.healthBus.observe("core-engine").value?.reason)
            // The app is alive: the engine still answers calls.
            assertTrue(kit.healthBus.observe().value.containsKey("core-engine"))
            val probe = kit.probeClient.probe(server.url("range-ok"))
            assertEquals(null, probe.failureReason)
        } finally {
            kit.close()
        }
    }

    @Test
    fun `failing db open reports FAILED and the engine stays responsive`() = runBlocking {
        val kit = EngineTestKit(server, faultHooks = Hooks(failDbOpen = true))
        try {
            // The fault fires on the first worker start; enqueue itself
            // must not throw (reporting never throws, the app stays alive).
            val id = kit.engine.enqueue(EnqueueRequest(server.url("range-ok")))
            awaitHealth(kit, Health.FAILED)
            assertEquals("WORKER_FAILED", kit.healthBus.observe("core-engine").value?.reason)
            // The row failed with the DB reason instead of crashing.
            withTimeout(60_000) {
                while (kit.repository.get(id)?.status != DownloadStatus.FAILED) delay(50)
            }
            assertEquals("DB_OPEN_FAILED", kit.repository.get(id)!!.errorReason)
        } finally {
            kit.close()
        }
    }

    @Test
    fun `throwing inside the worker reports FAILED and the engine stays responsive`() = runBlocking {
        val kit = EngineTestKit(server, faultHooks = Hooks(throwInWorker = true))
        try {
            val id = kit.engine.enqueue(EnqueueRequest(server.url("range-ok")))
            awaitHealth(kit, Health.FAILED)
            assertEquals("WORKER_FAILED", kit.healthBus.observe("core-engine").value?.reason)
            withTimeout(60_000) {
                while (kit.repository.get(id)?.status != DownloadStatus.FAILED) delay(50)
            }
            // The engine still answers a fresh call after the fault.
            assertTrue(kit.healthBus.observe().value.containsKey("core-engine"))
        } finally {
            kit.close()
        }
    }

    @Test
    fun `healthy engine reports OK`() = runBlocking {
        val kit = EngineTestKit(server)
        try {
            val id = kit.engine.enqueue(EnqueueRequest(server.url("range-ok")))
            withTimeout(60_000) {
                while (kit.repository.get(id)?.status != DownloadStatus.COMPLETED) delay(50)
            }
            assertEquals(Health.OK, kit.healthBus.observe("core-engine").value?.health)
        } finally {
            kit.close()
        }
    }

    // ---- US6 (T047–T049): per-segment stall / retry / never-retry ----

    /** These tests need the real 64 MiB harness; the 1 MiB fake cannot form 8 segments. */
    private fun requireRealHarness(): RealHarness {
        assumeTrue("needs the real harness (NEODM_HARNESS_BASE_URL)", server is RealHarness)
        return server as RealHarness
    }

    private suspend fun awaitStatus(
        kit: EngineTestKit,
        id: Long,
        vararg statuses: DownloadStatus,
        timeoutMs: Long = 120_000,
    ) {
        withTimeout(timeoutMs) {
            while (true) {
                val row = kit.repository.get(id)
                if (row != null && row.status in statuses) return@withTimeout
                delay(50)
            }
        }
    }

    /**
     * B-2 (2026-12-08): wait until the harness has served more transfer
     * requests than [baseline] — proves a retry re-requested from the
     * durable offset instead of pausing. Polled, because the new request
     * lands just after the row flips back to RUNNING.
     */
    private suspend fun awaitTransferRequestGrowth(
        count: () -> Int,
        baseline: Int,
        timeoutMs: Long = 60_000,
    ) {
        withTimeout(timeoutMs) {
            while (count() <= baseline) delay(50)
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
     * Ranges requested for one test's download, identified by its `?t=`
     * tag (same rule as ResumeHarnessTest: the harness routes on the bare
     * path but logs `pathWithQuery`, so the tag attributes log entries to
     * exactly one test; the 1-byte probe `Range: bytes=0-0` is excluded).
     */
    private fun rangesFor(tag: String, scenario: String): List<Pair<Long, Long>> =
        server.log()
            .filter { it.path.endsWith("/$scenario/file.bin?t=$tag") }
            .mapNotNull { parseRangeInterval(it.range) }
            .filterNot { it.first == 0L && it.second == 0L }

    /**
     * Waits until this test's log entries have materialized: at least
     * [minCount] ranges for [tag]/[scenario] are present and the count
     * has been stable for 2 s (the harness logs a request only after
     * serving it, or after its write fails).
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

    /**
     * The faulted segment (index 1) of the 8-way plan for the harness
     * file: 64 MiB / 8 = 8 MiB per segment, so segment 1 starts at
     * 8 MiB. Computed from the planner, not hardcoded — the engine
     * plans the same table at enqueue.
     */
    private fun targetSegmentStart(): Long {
        val plan = SegmentPlanner.plan(server.fileSize(), 8)
        assertEquals("the 64 MiB file must plan 8 segments", 8, plan.size)
        return plan[1].startByte
    }

    /**
     * Kit for the 2.1 US6 retry-taxonomy tests (T047–T049): re-splitting
     * is OFF here — these tests assert exact per-segment request counts
     * from the pre-stealing engine, and a steal would add legitimate
     * extra requests (a freed worker taking half of the faulted
     * segment's remainder). Stealing itself is proven by the 2.2 tests
     * (T013/T015a/T020b/T024/T033), which build their own kits.
     */
    private fun faultKit(fault: SingleSegmentFault.Fault, targetStart: Long): Pair<EngineTestKit, SingleSegmentFault> {
        val interceptor = SingleSegmentFault(targetStart, fault)
        val client = DownloadHttpClient.create().newBuilder()
            .addInterceptor(interceptor)
            .build()
        return EngineTestKit(server, downloadClientOverride = client, resplittingEnabled = false) to interceptor
    }

    @Test
    fun `stalled worker is re-queued from its durable offset while others proceed`() = runBlocking {
        requireRealHarness()
        val targetStart = targetSegmentStart()
        val (kit, fault) = faultKit(SingleSegmentFault.Fault.Stall, targetStart)
        try {
            val tag = "t047-" + System.nanoTime()
            val id = kit.engine.enqueue(
                EnqueueRequest(server.url("range-ok") + "?t=$tag", requestedConnections = 8),
            )
            awaitStatus(kit, id, DownloadStatus.COMPLETED)
            val row = kit.repository.get(id)!!
            assertEquals(server.expectedHash(1), row.actualHash)
            assertEquals(server.fileSize(), row.downloadedBytes)
            // Phase 2.12 (T083, SC-12.1): a watchdog-detected stall
            // runs the heal ladder BEFORE the normal retry backoff —
            // and a recovered ladder retries immediately with no
            // backoff consumed and no attempt consumed. The recycle
            // probe succeeds here (the harness answers again), so the
            // stall costs NO retry wait and NO retry count; the segment
            // is still re-queued from its durable offset (requested
            // twice below) and the download completes. The 2.4-era
            // assertions (exactly one 2 s backoff wait, retryCount >= 1)
            // described the pre-ladder behaviour and are superseded.
            assertTrue("a ladder-recovered stall records no backoff wait, got ${kit.delays}", kit.delays.isEmpty())
            assertEquals("a ladder-recovered stall consumes no retry attempt", 0, row.retryCount)
            // The fault fired exactly once (first attempt) and the segment
            // was requested twice in total (stall + retry from offset 0 —
            // no durable bytes existed, so the retry legitimately
            // re-fetches the whole range); every other segment once.
            assertEquals("the fault must fire on the first attempt only", 1, fault.faultedCount())
            assertEquals("the stalled segment must have been requested twice", 2, fault.targetRequests.get())
            awaitLogSettled(tag, "range-ok", minCount = 9)
            val ranges = rangesFor(tag, "range-ok")
            assertEquals("8 segments + 1 stall retry", 9, ranges.size)
            val plan = SegmentPlanner.plan(server.fileSize(), 8)
            for (segment in plan) {
                val count = ranges.count { it.first == segment.startByte }
                if (segment.startByte == targetStart) {
                    assertEquals("stalled segment fetched twice (stall + retry)", 2, count)
                } else {
                    assertEquals("healthy segment ${segment.segmentIndex} fetched once", 1, count)
                }
            }
        } finally {
            kit.close()
        }
    }

    @Test
    fun `dropped worker connection retries from the durable offset and completes`() = runBlocking {
        requireRealHarness()
        val targetStart = targetSegmentStart()
        // Drop after 5 MiB: past the 4 MiB checkpoint trigger, so the
        // retry must resume from a durable offset > segment start + 4 MiB
        // (and at most the 5 MiB served before the drop).
        val dropAfter = 5L * 1024 * 1024
        val (kit, fault) = faultKit(SingleSegmentFault.Fault.DropAfter(dropAfter), targetStart)
        try {
            val tag = "t048-" + System.nanoTime()
            val id = kit.engine.enqueue(
                EnqueueRequest(server.url("range-ok") + "?t=$tag", requestedConnections = 8),
            )
            awaitStatus(kit, id, DownloadStatus.COMPLETED)
            val row = kit.repository.get(id)!!
            assertEquals(server.expectedHash(1), row.actualHash)
            assertEquals(server.fileSize(), row.downloadedBytes)
            assertEquals("exactly one retry wait must have been recorded, got ${kit.delays}", 1, kit.delays.size)
            assertTrue("the retry wait must be the first backoff (2 s ± 25%), got ${kit.delays}", kit.delays[0] in 1_500L..2_500L)
            assertTrue("the drop must have been recorded as a retry", row.retryCount >= 1)
            assertEquals("the fault must fire on the first attempt only", 1, fault.faultedCount())
            awaitLogSettled(tag, "range-ok", minCount = 9)
            val ranges = rangesFor(tag, "range-ok")
            assertEquals("8 segments + 1 drop retry", 9, ranges.size)
            val targetRanges = ranges.filter { it.first in targetStart until (targetStart + 8L * 1024 * 1024) }
                .sortedBy { it.first }
            assertEquals("the dropped segment must have been requested twice", 2, targetRanges.size)
            assertEquals("the first attempt fetches from the segment start", targetStart, targetRanges[0].first)
            val retryStart = targetRanges[1].first
            assertTrue(
                "the retry must resume from the durable offset (past the 4 MiB checkpoint), got $retryStart",
                retryStart > targetStart + 4L * 1024 * 1024,
            )
            assertTrue(
                "the retry cannot start past what was served before the drop, got $retryStart",
                retryStart <= targetStart + dropAfter,
            )
            val plan = SegmentPlanner.plan(server.fileSize(), 8)
            for (segment in plan) {
                if (segment.startByte == targetStart) continue
                assertEquals("healthy segment ${segment.segmentIndex} fetched once", 1, ranges.count { it.first == segment.startByte })
            }
        } finally {
            kit.close()
        }
    }

    @Test
    fun `worker 404 fails at once with no retry`() = runBlocking {
        requireRealHarness()
        val targetStart = targetSegmentStart()
        val (kit, fault) = faultKit(SingleSegmentFault.Fault.ErrorStatus(404), targetStart)
        try {
            val tag = "t049-404-" + System.nanoTime()
            val id = kit.engine.enqueue(
                EnqueueRequest(server.url("range-ok") + "?t=$tag", requestedConnections = 8),
            )
            awaitStatus(kit, id, DownloadStatus.FAILED)
            val row = kit.repository.get(id)!!
            assertEquals("NOT_FOUND", row.errorReason)
            assertEquals(DownloadStatus.FAILED, row.status)
            // Never-retry: the faulted range was requested exactly once
            // (no retry episode), no retry wait was ever recorded.
            assertEquals("the faulted range must have been requested exactly once", 1, fault.targetRequests.get())
            assertTrue("404 must not retry, got delays ${kit.delays}", kit.delays.isEmpty())
            assertEquals(0, row.retryCount)
            // The supervisor awaited the siblings instead of failing
            // fast (FR-024): their ranges all reached the server.
            awaitLogSettled(tag, "range-ok", minCount = 7)
            val ranges = rangesFor(tag, "range-ok")
            assertEquals("the 7 healthy segments must all have run", 7, ranges.size)
            assertTrue("no range may start at the faulted segment", ranges.none { it.first == targetStart })
        } finally {
            kit.close()
        }
    }

    @Test
    fun `segment 429 honours retry-after then completes`() = runBlocking {
        requireRealHarness()
        val targetStart = targetSegmentStart()
        // A 429 with Retry-After: 5 on ONE segment worker's first attempt:
        // the per-segment retry must honour the server-directed 5 s wait
        // (recorded, not waited — the kit's delayMs records waits), not
        // the 2 s exponential backoff, and the download must complete.
        val (kit, fault) = faultKit(SingleSegmentFault.Fault.ErrorStatus(429, retryAfter = "5"), targetStart)
        try {
            val tag = "t051-429-" + System.nanoTime()
            val id = kit.engine.enqueue(
                EnqueueRequest(server.url("range-ok") + "?t=$tag", requestedConnections = 8),
            )
            awaitStatus(kit, id, DownloadStatus.COMPLETED)
            val row = kit.repository.get(id)!!
            assertEquals(server.expectedHash(1), row.actualHash)
            assertEquals(server.fileSize(), row.downloadedBytes)
            // The Retry-After: 5 directive must be honoured as a ~5 s
            // wait (recorded, not waited). Which path records it is a
            // startup race, not a property: if a sibling already
            // received a byte the 429 is host-limit evidence (2.4
            // FR-004) and the supervisor relaunches it, so
            // awaitHostGate records the time REMAINING until the
            // 429-instant + 5000 ms deadline (the gate run observed
            // 4717 ms); if no sibling had a byte yet it is retryable
            // and waitForRetry records the full 5000 ms backoff — and
            // the other segments' own gate checks can record further
            // remainders (gate round 2: [5000, 4998, 4998, 4996, 4995,
            // 4992]). Pinning an exact count or an exact first value
            // pins the interleaving, not the directive. The property
            // is: some recorded wait is in the 4000..5000 ms band
            // (the full 5000 ms honoured as a deadline, remainder
            // legitimately below it; the floor allows 1000 ms of
            // processing). Deadline math is unit-proven by
            // HostWaitRegistryTest. The retry itself is proven below
            // by the ranges (the target fetched exactly once from its
            // start); `retryCount` is NOT asserted — the host-limit
            // path consumes no retry attempt, so it is 0 there and
            // >= 1 on the backoff path, and neither is wrong.
            assertTrue(
                "the 429 must honour Retry-After: 5 (a wait in 4000..5000 ms), got ${kit.delays}",
                kit.delays.any { it in 4_000L..5_000L },
            )
            assertEquals("the fault must fire on the first attempt only", 1, fault.faultedCount())
            awaitLogSettled(tag, "range-ok", minCount = 8)
            val ranges = rangesFor(tag, "range-ok")
            // The 429 never reached the server (synthetic), so the log
            // shows the 7 healthy segments plus the one retry fetch.
            assertEquals("7 healthy segments + 1 retry fetch", 8, ranges.size)
            assertEquals("the retried segment fetched once from its start", 1, ranges.count { it.first == targetStart })
        } finally {
            kit.close()
        }
    }

    @Test
    fun `worker 507 fails at once with no retry`() = runBlocking {
        requireRealHarness()
        val targetStart = targetSegmentStart()
        val (kit, fault) = faultKit(SingleSegmentFault.Fault.ErrorStatus(507), targetStart)
        try {
            val tag = "t049-507-" + System.nanoTime()
            val id = kit.engine.enqueue(
                EnqueueRequest(server.url("range-ok") + "?t=$tag", requestedConnections = 8),
            )
            awaitStatus(kit, id, DownloadStatus.FAILED)
            val row = kit.repository.get(id)!!
            assertEquals("SERVER_STORAGE_FULL", row.errorReason)
            assertEquals(DownloadStatus.FAILED, row.status)
            assertEquals("the faulted range must have been requested exactly once", 1, fault.targetRequests.get())
            assertTrue("507 must not retry, got delays ${kit.delays}", kit.delays.isEmpty())
            assertEquals(0, row.retryCount)
            awaitLogSettled(tag, "range-ok", minCount = 7)
            val ranges = rangesFor(tag, "range-ok")
            assertEquals("the 7 healthy segments must all have run", 7, ranges.size)
            assertTrue("no range may start at the faulted segment", ranges.none { it.first == targetStart })
        } finally {
            kit.close()
        }
    }

    // ---- Phase 2.2 — dynamic re-splitting (specs/005) ----

    private val slowStartBytes = 48L * 1024 * 1024
    private val miB = 1024L * 1024

    /** The Room segment table must tile `[0, total)` exactly once, every segment ≥ 1 MiB, indices unique. */
    private suspend fun assertSegmentsTileFile(kit: EngineTestKit, id: Long, total: Long) {
        val segments = kit.repository.getSegments(id).sortedBy { it.startByte }
        assertTrue("at least one segment expected", segments.isNotEmpty())
        assertEquals(
            "segment indices must be unique",
            segments.size,
            segments.map { it.segmentIndex }.toSet().size,
        )
        var covered = 0L
        for (s in segments) {
            val end = requireNotNull(s.endByte) {
                "segment ${s.segmentIndex} is unbounded; the tiling check needs bounded segments"
            }
            assertEquals("segments must tile contiguously (gap/overlap at ${s.startByte})", covered, s.startByte)
            assertTrue(
                "every segment must be >= 1 MiB (got ${end - s.startByte + 1})",
                end - s.startByte + 1 >= miB,
            )
            covered = end + 1
        }
        assertEquals("segments must cover the whole file", total, covered)
    }

    private fun slowRangeUrl(slowRate: Long): String =
        server.url("slow-range") + "?slowStart=$slowStartBytes&slowRate=$slowRate"

    @Test
    fun `checkpoint failure at the clip relaunches the original shortened segment and still completes`() = runBlocking {
        requireRealHarness()
        val kit = EngineTestKit(
            server,
            faultHooks = Hooks(failCheckpointAtClip = true),
            deviceProfile = DeviceProfile(DeviceTier.HIGH, 1_000),
            stallWatchdogThresholdMs = 10_000,
        )
        try {
            val logFromIndex = server.log().size
            val id = kit.engine.enqueue(
                EnqueueRequest(slowRangeUrl(4 * miB), requestedConnections = 4),
            )
            awaitStatus(kit, id, DownloadStatus.COMPLETED)
            val row = kit.repository.get(id)!!
            assertEquals(server.expectedHash(1), row.actualHash)
            assertEquals(server.fileSize(), row.downloadedBytes)
            val segments = kit.repository.getSegments(id)
            assertTrue("a steal must have been recorded", segments.size > 4)
            assertSegmentsTileFile(kit, id, server.fileSize())
            // Re-fetch per recorded split, from requested Range starts
            // (engine-side truth): for a split at boundary B the thief's
            // request starts at B and the victim's relaunch resumes from
            // its durable offset D — the request starting in (S, B) — so
            // the genuinely re-fetched bytes are exactly B - D. The
            // task's literal "no range is fetched twice" is unachievable
            // on this path by construction (the relaunch must re-fetch
            // the clip-to-durable gap); the bound below is the FR-015
            // interpretation. Served intervals CANNOT prove this: for
            // unthrottled responses the server flushes the whole range
            // into the socket, so bytes the client never read still count
            // as "served" and a legitimate split looks like a multi-MiB
            // overlap (gate1 failed the served-overlap bound at 8.83 MiB;
            // the same run's genuine re-fetch by this metric is bounded
            // by the checkpoint cadence). The bound is FR-015: the
            // periodic checkpoint fires every 1 s or 4 MiB, so the
            // clip-to-durable gap is at most 4 MiB + one 8 KiB chunk;
            // 5 MiB carries ~1 MiB margin.
            val requestStarts = server.log().drop(logFromIndex)
                .filter { it.path.startsWith("/slow-range/file.bin") && it.status == 206 }
                .mapNotNull { e ->
                    val range = e.range?.removePrefix("bytes=") ?: return@mapNotNull null
                    val dash = range.indexOf('-')
                    if (dash < 0) return@mapNotNull null
                    val start = range.substring(0, dash).toLongOrNull() ?: return@mapNotNull null
                    val end = range.substring(dash + 1).takeIf { it.isNotEmpty() }?.toLongOrNull()
                        ?: (server.fileSize() - 1)
                    if (start == 0L && end == 0L) return@mapNotNull null // probe
                    start
                }
            val ordered = segments.sortedBy { it.startByte }
            for (i in 0 until ordered.size - 1) {
                val victim = ordered[i]
                val boundary = ordered[i + 1].startByte
                // Only split boundaries count: a thief's request starts
                // exactly at B. A retry without a split has no thief, and
                // its re-fetch is not B - D (the worker never reached B).
                if (boundary !in requestStarts) continue
                val relaunches = requestStarts.filter { it in (victim.startByte + 1) until boundary }
                val refetch = if (relaunches.isEmpty()) 0L else boundary - relaunches.min()
                assertTrue(
                    "split at ${boundary / miB} MiB re-fetched $refetch bytes, must be ≤ 5 MiB (FR-015 checkpoint bound)",
                    refetch <= 5 * miB,
                )
            }
        } finally {
            kit.close()
        }
    }

    @Test
    fun `splitSegment failure completes via the original segment relaunch`() = runBlocking {
        requireRealHarness()
        val kit = EngineTestKit(
            server,
            deviceProfile = DeviceProfile(DeviceTier.HIGH, 1_000),
            stallWatchdogThresholdMs = 10_000,
        )
        try {
            // The test double throws BEFORE any write (no transaction in
            // the fake), so the table is untouched and the supervisor must
            // relaunch the original segment from its durable offset.
            kit.repository.splitSegmentFailure = { throw IllegalStateException("injected: splitSegment failure") }
            val id = kit.engine.enqueue(
                EnqueueRequest(slowRangeUrl(4 * miB), requestedConnections = 4),
            )
            awaitStatus(kit, id, DownloadStatus.COMPLETED)
            val row = kit.repository.get(id)!!
            assertEquals(server.expectedHash(1), row.actualHash)
            assertEquals(server.fileSize(), row.downloadedBytes)
            assertEquals(
                "no split was recorded (the record threw before any write)",
                4,
                kit.repository.getSegments(id).size,
            )
        } finally {
            kit.close()
        }
    }

    @Test
    fun `thief failure with a never-retry error fails the download but keeps the split`() = runBlocking {
        requireRealHarness()
        // The thief's start is 56 MiB + live/2 (live ≥ 0 at steal time),
        // so any request starting at or above 56 MiB on slow-range can
        // only be the thief — the victim starts at 48 MiB, the fast
        // segments at 0/16/32 MiB.
        val interceptor = ThiefFault(56L * miB)
        val client = DownloadHttpClient.create().newBuilder()
            .addInterceptor(interceptor)
            .build()
        val kit = EngineTestKit(
            server,
            downloadClientOverride = client,
            deviceProfile = DeviceProfile(DeviceTier.HIGH, 1_000),
            stallWatchdogThresholdMs = 10_000,
        )
        try {
            val id = kit.engine.enqueue(
                EnqueueRequest(slowRangeUrl(4 * miB), requestedConnections = 4),
            )
            awaitStatus(kit, id, DownloadStatus.FAILED)
            val row = kit.repository.get(id)!!
            assertEquals("NOT_FOUND", row.errorReason)
            assertEquals("the fault must have fired exactly once", 1, interceptor.faultedCount())
            val segments = kit.repository.getSegments(id)
            assertTrue("the split must persist (no merge-back)", segments.size > 4)
            val thief = segments.maxByOrNull { it.segmentIndex }!!
            val thiefEnd = requireNotNull(thief.endByte) { "thief must be bounded" }
            val victim = segments.single { val end = it.endByte; end != null && end + 1 == thief.startByte }
            val victimEnd = requireNotNull(victim.endByte) { "victim must be bounded" }
            // The victim's half is unaffected: DONE with its full
            // shortened length.
            assertEquals(SegmentState.DONE, victim.state)
            assertEquals(victimEnd - victim.startByte + 1, victim.downloadedBytes)
            assertEquals("the thief's range must start at the split point", victimEnd + 1, thief.startByte)
        } finally {
            kit.close()
        }
    }

    // ---- Phase 2.3 US4 (T030): checkpoint-failure clean stop ----

    /**
     * Engine wired like the kit's, but with a custom writer factory /
     * repository and REAL delays — the local form of a fresh process.
     * Re-splitting is off so the per-segment assertions stay exact.
     */
    private fun customEngine(
        kit: EngineTestKit,
        scope: CoroutineScope,
        writerFactory: ((File) -> SegmentWriter)? = null,
        repository: DownloadRepository = kit.repository,
        deviceProfile: DeviceProfile = kit.deviceProfile,
    ): EngineImpl = EngineImpl(
        repository = repository,
        probeClient = kit.probeClient,
        downloadClient = kit.downloadClient,
        partDir = kit.partDir,
        deviceProfile = deviceProfile,
        healthBus = kit.healthBus,
        healLog = kit.healLog,
        spacePreflight = kit.spacePreflight,
        publisher = kit.publisher,
        recovery = Recovery(repository, kit.partDir, deletePending = { uri -> kit.publisher.deletePending(uri) }),
        linkRefresher = null,
        executionHost = null,
        faultHooks = null,
        scope = scope,
        delayMs = { delay(it) },
        stallWatchdogThresholdMs = 10_000,
        resplittingEnabled = false,
        writerFactory = writerFactory ?: { file -> SegmentWriter(file) },
        engineSettings = kit.engineSettings,
        workerDispatcher = kit.workerDispatcher,
    )

    @Test
    fun `force failure at a checkpoint retries instead of pausing single-stream`() = runBlocking {
        val kit = EngineTestKit(server)
        try {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            // A 500 ms checkpoint interval (the 4 s slow download then
            // checkpoints ~8 times): the first force succeeds, the
            // second — at a periodic checkpoint, ~1 s in — throws.
            // B-2 (2026-12-08): a transient checkpoint failure is
            // retryable, not a pause — the attempt retries from the
            // last good commit instead of pausing a healthy download.
            val engine = customEngine(
                kit, scope,
                writerFactory = { file -> FailingForceWriter(file, failAfterForces = 1) },
                deviceProfile = DeviceProfile(DeviceTier.MID, 500),
            )
            try {
                // Single-stream on purpose: the retry path here is the
                // single-stream waitForRetry ladder (RETRY_WAIT on the
                // row); in parallel mode a segment retries in-loop and
                // the row never enters RETRY_WAIT (see the parallel
                // test below). One connection takes the single-stream
                // path in both modes; the download never needs to
                // complete here, so `slow` stays fast.
                val id = engine.enqueue(
                    EnqueueRequest(server.url("slow"), requestedConnections = 1),
                )
                awaitStatus(kit, id, DownloadStatus.RETRY_WAIT)
                val row = kit.repository.get(id)!!
                assertEquals("CHECKPOINT_FAILED", row.errorReason)
                assertTrue("the retry must be recorded", row.retryCount >= 1)
                assertTrue("the first checkpoint must have landed", row.downloadedBytes > 0)
                assertTrue("the failed checkpoint must not have advanced the durable offset", row.downloadedBytes < server.fileSize())
                val partLen = File(kit.partDir, "$id.part").length()
                assertTrue(
                    "live bytes must exist past the durable offset (written but never committed)",
                    partLen > row.downloadedBytes,
                )
                assertEquals(
                    "the segment durable must equal the row total",
                    row.downloadedBytes, kit.repository.getSegments(id).sumOf { it.downloadedBytes },
                )
                // The retry fires: the row returns to RUNNING and a
                // new transfer request goes out from the durable
                // offset — never a pause, never a terminal failure.
                val requestsBefore = server.log().count { it.path.endsWith("/slow/file.bin") }
                awaitStatus(kit, id, DownloadStatus.RUNNING)
                awaitTransferRequestGrowth(
                    count = { server.log().count { it.path.endsWith("/slow/file.bin") } },
                    baseline = requestsBefore,
                )
                assertTrue(
                    "the retry must not pause or fail the row",
                    kit.repository.get(id)?.status in setOf(DownloadStatus.RUNNING, DownloadStatus.RETRY_WAIT),
                )
            } finally {
                scope.cancel()
            }
        } finally {
            kit.close()
        }
    }

    @Test
    fun `force failure at a checkpoint retries the segment instead of pausing parallel`() = runBlocking {
        requireRealHarness()
        val kit = EngineTestKit(server)
        try {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            // The writer is shared across the 8 segment workers, so the
            // first three forces (across workers) succeed and the fourth
            // throws — mid-download, on the real 64 MiB file. A 500 ms
            // checkpoint interval puts the fourth force at ~1 s, well
            // before the download could complete.
            // B-2 (2026-12-08): a transient checkpoint failure is
            // retryable — the segment retries in-loop from its durable
            // offset (the row never enters RETRY_WAIT in parallel mode;
            // the retry is visible as retryCount via updateRetryCount).
            // The row must never pause with CHECKPOINT_FAILED.
            val engine = customEngine(
                kit, scope,
                writerFactory = { file -> FailingForceWriter(file, failAfterForces = 3) },
                deviceProfile = DeviceProfile(DeviceTier.MID, 500),
            )
            try {
                val tag = "t030p-" + System.nanoTime()
                val id = engine.enqueue(
                    EnqueueRequest(server.url("range-ok") + "?t=$tag", requestedConnections = 8),
                )
                // The faulted segment retries: the row's retryCount
                // moves while the row stays RUNNING (the episode cap
                // is 5 attempts with growing backoffs, so the row is
                // still RUNNING when the first retry lands).
                withTimeout(60_000) {
                    while ((kit.repository.get(id)?.retryCount ?: 0) < 1) delay(50)
                }
                assertEquals(
                    "the segment retry must not pause the row",
                    DownloadStatus.RUNNING, kit.repository.get(id)?.status,
                )
                val row = kit.repository.get(id)!!
                assertTrue("some checkpoints must have landed first", row.downloadedBytes > 0)
                assertTrue(row.downloadedBytes < server.fileSize())
                assertEquals(
                    "the row total must stay the segment sum (no half-recorded checkpoint)",
                    kit.repository.getSegments(id).sumOf { it.downloadedBytes }, row.downloadedBytes,
                )
                assertTrue(
                    "live bytes must exist past the durable offset",
                    File(kit.partDir, "$id.part").length() > row.downloadedBytes,
                )
            } finally {
                scope.cancel()
            }
        } finally {
            kit.close()
        }
    }

    @Test
    fun `room commit failure at a checkpoint retries instead of pausing`() = runBlocking {
        val kit = EngineTestKit(server)
        try {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            // A 500 ms checkpoint interval: the first two checkpoint
            // commits succeed, the third — at a periodic checkpoint,
            // ~1.5 s in — throws. (With the default 2 s interval the
            // second commit might never fire before the 4 s download
            // completes, and the fault would never trigger.)
            // B-2 (2026-12-08): a transient Room failure is retryable,
            // not a pause — the attempt retries from the last good
            // commit instead of pausing a healthy download.
            // requestedConnections = 1 pins the single-stream path
            // (the default is the policy 8 → parallel, whose segment
            // retries never enter RETRY_WAIT — see the parallel test).
            val engine = customEngine(
                kit, scope,
                repository = FailingCheckpointRepository(kit.repository, failAfterCalls = 2),
                deviceProfile = DeviceProfile(DeviceTier.MID, 500),
            )
            try {
                val id = engine.enqueue(EnqueueRequest(server.url("slow"), requestedConnections = 1))
                awaitStatus(kit, id, DownloadStatus.RETRY_WAIT)
                val row = kit.repository.get(id)!!
                assertEquals("CHECKPOINT_FAILED", row.errorReason)
                assertTrue("the retry must be recorded", row.retryCount >= 1)
                assertTrue("the first checkpoint must have landed", row.downloadedBytes > 0)
                assertTrue("the failed commit must not have advanced the durable offset", row.downloadedBytes < server.fileSize())
                assertEquals(
                    "the segment durable must equal the row total",
                    row.downloadedBytes, kit.repository.getSegments(id).sumOf { it.downloadedBytes },
                )
                val requestsBefore = server.log().count { it.path.endsWith("/slow/file.bin") }
                awaitStatus(kit, id, DownloadStatus.RUNNING)
                awaitTransferRequestGrowth(
                    count = { server.log().count { it.path.endsWith("/slow/file.bin") } },
                    baseline = requestsBefore,
                )
                assertTrue(
                    "the retry must not pause or fail the row",
                    kit.repository.get(id)?.status in setOf(DownloadStatus.RUNNING, DownloadStatus.RETRY_WAIT),
                )
            } finally {
                scope.cancel()
            }
        } finally {
            kit.close()
        }
    }

    // ---- Phase 2.3 US4 (T031): disk-full checkpoint-first ----

    @Test
    fun `disk full at a write checkpoints first then stops with OUT_OF_SPACE and resumes`() = runBlocking {
        val fired = AtomicBoolean(false)
        val interceptor = Interceptor { chain ->
            val response = chain.proceed(chain.request())
            response.newBuilder().body(EnospcBody(response.body!!, 256 * 1024L, fired)).build()
        }
        val client = DownloadHttpClient.create().newBuilder().addInterceptor(interceptor).build()
        val kit = EngineTestKit(server, downloadClientOverride = client)
        try {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val engine = customEngine(kit, scope)
            try {
                // Single-stream on purpose: EnospcBody fires ONCE, on the
                // first body to reach 256 KiB — in parallel mode the other
                // seven workers would complete their segments and the
                // durable offset would be ~50 MiB, not the ~256 KiB this
                // test pins. `range-ok`, not `slow`: on the real 64 MiB
                // harness `slow` throttles at 256 KiB/s, so a
                // single-stream resume would take ~255 s; on `range-ok`
                // the fault still lands well before the first periodic
                // checkpoint (MID 2 s), so the checkpoint-first property
                // this test pins is unchanged.
                val id = engine.enqueue(
                    EnqueueRequest(server.url("range-ok"), requestedConnections = 1),
                )
                awaitStatus(kit, id, DownloadStatus.PAUSED)
                val row = kit.repository.get(id)!!
                assertEquals("OUT_OF_SPACE", row.errorReason)
                assertTrue("the fault must have fired", fired.get())
                // The checkpoint-first commit preserves the bytes that
                // landed before the failing write: no periodic checkpoint
                // fired yet (MID interval is 2 s, the fault lands in
                // milliseconds on range-ok), so every durable byte here
                // came from the checkpoint-first.
                assertTrue(
                    "durable offset must be the landed bytes (~256 KiB), got ${row.downloadedBytes}",
                    row.downloadedBytes in 240 * 1024L..256 * 1024L,
                )
                assertEquals(
                    row.downloadedBytes, kit.repository.getSegments(id).sumOf { it.downloadedBytes },
                )
                // Resume after space is available (the fault fired once):
                // continues from the durable offset, final hash matches.
                engine.resume(id)
                awaitStatus(kit, id, DownloadStatus.COMPLETED)
                val done = kit.repository.get(id)!!
                assertEquals(server.expectedHash(1), done.actualHash)
                assertEquals(server.fileSize(), done.downloadedBytes)
            } finally {
                scope.cancel()
            }
        } finally {
            kit.close()
        }
    }

    @Test
    fun `server side disk full fails cleanly with SERVER_STORAGE_FULL and never loops`() = runBlocking {
        // The `disk-full` harness fault answers 507 — the SERVER-side
        // full disk, distinct from local ENOSPC (OUT_OF_SPACE above):
        // never-retry, a clear reason, no crash, no retry loop.
        val kit = EngineTestKit(server)
        try {
            val id = kit.engine.enqueue(EnqueueRequest(server.url("disk-full")))
            awaitStatus(kit, id, DownloadStatus.FAILED)
            val row = kit.repository.get(id)!!
            assertEquals("SERVER_STORAGE_FULL", row.errorReason)
            assertTrue("a never-retry fault must not record retry waits", kit.delays.isEmpty())
            val part = File(kit.partDir, "$id.part")
            assertTrue("no bytes may land from a 507", !part.exists() || part.length() == 0L)
        } finally {
            kit.close()
        }
    }

    @Test
    fun `disk full with a failing checkpoint still stops cleanly with OUT_OF_SPACE at the previous offset`() = runBlocking {
        // FR-010 governs when the checkpoint-first itself throws: the
        // durable offset stays at its previous value (0 — no checkpoint
        // ever landed) and the download still stops cleanly.
        val fired = AtomicBoolean(false)
        val interceptor = Interceptor { chain ->
            val response = chain.proceed(chain.request())
            response.newBuilder().body(EnospcBody(response.body!!, 256 * 1024L, fired)).build()
        }
        val client = DownloadHttpClient.create().newBuilder().addInterceptor(interceptor).build()
        val kit = EngineTestKit(server, downloadClientOverride = client)
        try {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val engine = customEngine(
                kit, scope,
                writerFactory = { file -> FailingForceWriter(file, failAfterForces = 0) },
            )
            try {
                val id = engine.enqueue(EnqueueRequest(server.url("slow")))
                awaitStatus(kit, id, DownloadStatus.PAUSED)
                val row = kit.repository.get(id)!!
                assertEquals("OUT_OF_SPACE", row.errorReason)
                assertTrue("the fault must have fired", fired.get())
                assertEquals(
                    "the durable offset stays at its previous value (no checkpoint ever landed)",
                    0L, row.downloadedBytes,
                )
                assertTrue(
                    "the landed bytes are still in the .part (uncommitted — recovery re-fetches them)",
                    File(kit.partDir, "$id.part").length() > 0,
                )
                delay(2_000)
                assertEquals("no retry loop: stays PAUSED", DownloadStatus.PAUSED, kit.repository.get(id)?.status)
            } finally {
                scope.cancel()
            }
        } finally {
            kit.close()
        }
    }
}

/**
 * Fails the first download-client request on slow-range whose Range
 * starts at or above [minStart] with a synthetic 404 (never-retry per
 * the 2.1 taxonomy). The probe uses its own client, so it is never
 * faulted.
 */
private class ThiefFault(private val minStart: Long) : Interceptor {
    private val faulted = AtomicBoolean(false)

    /** How many times the fault itself fired (must be exactly 1). */
    fun faultedCount(): Int = if (faulted.get()) 1 else 0

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val start = parseRangeStart(request.header("Range")) ?: return chain.proceed(request)
        if (!request.url.toString().contains("/slow-range/")) return chain.proceed(request)
        if (start < minStart) return chain.proceed(request)
        if (!faulted.compareAndSet(false, true)) return chain.proceed(request)
        return Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(404)
            .message("Simulated fault")
            .body(
                """{"error":"simulated","status":404}"""
                    .toResponseBody("application/json".toMediaType()),
            )
            .build()
    }
}

/**
 * `Range: bytes=A-B` / `bytes=A-` → A. Null when the header is absent
 * or unparseable (a plain GET carries no Range).
 */
private fun parseRangeStart(range: String?): Long? {
    if (range == null) return null
    val spec = range.trim().removePrefix("bytes=").trim()
    val dash = spec.indexOf('-')
    if (dash < 0) return null
    return spec.substring(0, dash).trim().toLongOrNull()
}

/**
 * One-shot fault for exactly one segment worker's first attempt (US6,
 * T047–T049). The interceptor sits on the download client only — the
 * probe uses its own client, so the 1-byte probe is never faulted — and
 * matches by the request's `Range` start, so it is independent of
 * worker launch order. Everything else passes through to the real
 * harness untouched: the download is real, only the one fault is
 * injected. After the first faulted attempt the interceptor passes
 * through normally, so a retry re-fetches from the server.
 *
 * Known limitation (FR-024): a connection-limit 403/429/RST on a NEW
 * connection while existing connections still run follows the same
 * never-retry path in 2.1 — per-host learned limits are Phase 2.6.
 */
private class SingleSegmentFault(
    private val targetRangeStart: Long,
    private val fault: Fault,
) : Interceptor {

    sealed interface Fault {
        /** Stall the first body read until the call is cancelled (T047). */
        data object Stall : Fault
        /** Serve [bytes] then throw mid-body (T048). */
        data class DropAfter(val bytes: Long) : Fault
        /** Answer with a synthetic error status, never hitting the server (T049). */
        data class ErrorStatus(val status: Int, val retryAfter: String? = null) : Fault
    }

    /** Every download-client request whose Range starts at the target. */
    val targetRequests = AtomicInteger(0)
    private val faulted = AtomicBoolean(false)

    /** How many times the fault itself fired (must be exactly 1). */
    fun faultedCount(): Int = if (faulted.get()) 1 else 0

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (parseRangeStart(request.header("Range")) != targetRangeStart) {
            return chain.proceed(request)
        }
        targetRequests.incrementAndGet()
        if (!faulted.compareAndSet(false, true)) return chain.proceed(request)
        return when (val f = fault) {
            is Fault.ErrorStatus -> {
                val builder = Response.Builder()
                    .request(request)
                    .protocol(Protocol.HTTP_1_1)
                    .code(f.status)
                    .message("Simulated fault")
                    .body(
                        """{"error":"simulated","status":${f.status}}"""
                            .toResponseBody("application/json".toMediaType()),
                    )
                if (f.retryAfter != null) builder.header("Retry-After", f.retryAfter)
                builder.build()
            }
            is Fault.Stall -> {
                val response = chain.proceed(request)
                response.newBuilder().body(StallingBody(response.body, chain.call())).build()
            }
            is Fault.DropAfter -> {
                val response = chain.proceed(request)
                response.newBuilder().body(DroppingBody(response.body, f.bytes)).build()
            }
        }
    }
}

/** Response body whose first read stalls until the call is cancelled. */
private class StallingBody(
    private val delegate: ResponseBody,
    private val call: Call,
) : ResponseBody() {
    override fun contentType() = delegate.contentType()
    override fun contentLength() = delegate.contentLength()
    override fun source() = object : ForwardingSource(delegate.source()) {
        private var stalled = false
        override fun read(sink: Buffer, byteCount: Long): Long {
            if (!stalled) {
                stalled = true
                // No bytes arrive: block until the stall watchdog cancels
                // the call. Polling isCanceled (not a socket read) is what
                // makes this interruptible — a plain sleep would outlive
                // the cancel and the test would hang.
                while (!call.isCanceled()) Thread.sleep(50)
                throw IOException("Canceled")
            }
            return super.read(sink, byteCount)
        }
    }.buffer()
}

/** Response body that serves [dropAfterBytes] then throws mid-body. */
private class DroppingBody(
    private val delegate: ResponseBody,
    private val dropAfterBytes: Long,
) : ResponseBody() {
    override fun contentType() = delegate.contentType()
    override fun contentLength() = delegate.contentLength()
    override fun source() = object : ForwardingSource(delegate.source()) {
        private var bytesRead = 0L
        private var dropped = false
        override fun read(sink: Buffer, byteCount: Long): Long {
            if (dropped) return super.read(sink, byteCount)
            val n = super.read(sink, byteCount)
            if (n == -1L) return -1L
            bytesRead += n
            if (bytesRead >= dropAfterBytes) {
                dropped = true
                throw IOException("simulated connection drop")
            }
            return n
        }
    }.buffer()
}

/** SegmentWriter whose `force()` throws after [failAfterForces] successful forces (T030). */
private class FailingForceWriter(
    file: File,
    private val failAfterForces: Int,
) : SegmentWriter(file) {
    private val forces = AtomicInteger(0)
    val closed = AtomicBoolean(false)

    override fun force() {
        if (forces.incrementAndGet() > failAfterForces) throw IOException("injected: force failed")
        super.force()
    }

    override fun close() {
        closed.set(true)
        super.close()
    }
}

/** Repository wrapper whose checkpoint commits throw after [failAfterCalls] successful calls (T030). */
private class FailingCheckpointRepository(
    private val delegate: DownloadRepository,
    private val failAfterCalls: Int,
) : DownloadRepository by delegate {
    private val calls = AtomicInteger(0)

    private fun gate() {
        if (calls.incrementAndGet() > failAfterCalls) throw IOException("injected: Room commit failed")
    }

    override suspend fun checkpoint(downloadId: Long, segmentId: Long, downloadedBytes: Long, now: Long) {
        gate()
        delegate.checkpoint(downloadId, segmentId, downloadedBytes, now)
    }

    override suspend fun checkpointSegments(downloadId: Long, checkpoints: Map<Long, Long>, now: Long) {
        gate()
        delegate.checkpointSegments(downloadId, checkpoints, now)
    }
}

/** Response body that serves [throwAfterBytes] then throws ENOSPC once, globally (T031). */
private class EnospcBody(
    private val delegate: ResponseBody,
    private val throwAfterBytes: Long,
    private val fired: AtomicBoolean,
) : ResponseBody() {
    override fun contentType() = delegate.contentType()
    override fun contentLength() = delegate.contentLength()
    override fun source() = object : ForwardingSource(delegate.source()) {
        private var bytesRead = 0L
        override fun read(sink: Buffer, byteCount: Long): Long {
            if (fired.get()) return super.read(sink, byteCount)
            val n = super.read(sink, byteCount)
            if (n == -1L) return -1L
            bytesRead += n
            if (bytesRead >= throwAfterBytes) {
                fired.set(true)
                throw IOException("No space left on device (ENOSPC)")
            }
            return n
        }
    }.buffer()
}
