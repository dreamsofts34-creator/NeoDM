package com.dreamsofts.neodm.engine

import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.runtime.DeviceProfile
import com.dreamsofts.neodm.runtime.DeviceTier
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

/**
 * Phase 2.13 US-13.2 (T100, FR-1302/FR-1303, SC-13.2): hot-path
 * measurement tests.
 *
 * - A harness download allocates nothing per chunk on the hot path:
 *   the second download of the same file adds zero pool misses — every
 *   read buffer is a reuse of the first download's buffers.
 * - Worker thread count stays within the tier bound under many
 *   concurrent downloads (the fixed pool, never the old cached pool).
 * - Final hash matches in both legs.
 *
 * Runs against the embedded fake harness by default; against the real
 * harness when `NEODM_HARNESS_BASE_URL` is set. Written now; executed
 * in the combined Phase 2 gate (compile-check only in this chunk).
 */
class HotPathTest {

    private val KiB = 1024L
    private val MiB = 1024L * KiB

    private var server: ScenarioServer? = null
    private var kit: EngineTestKit? = null

    @Before
    fun setUp() {
        start()
    }

    @After
    fun tearDown() {
        kit?.close()
        server?.close()
        kit = null
        server = null
    }

    private fun isRealHarness(): Boolean {
        val real = System.getenv("NEODM_HARNESS_BASE_URL")?.takeIf { it.isNotBlank() }
            ?: System.getProperty("neodm.harness.baseUrl")?.takeIf { it.isNotBlank() }
        return real != null
    }

    private fun newServer(size: Long): ScenarioServer =
        if (isRealHarness()) HarnessEnv.create() else FakeHarness(size)

    private fun start(
        size: Long = 4 * MiB,
        deviceProfile: DeviceProfile = DeviceProfile(DeviceTier.MID, 2_000),
    ) {
        kit?.close()
        server?.close()
        val s = newServer(size)
        s.reset()
        server = s
        kit = EngineTestKit(s, deviceProfile = deviceProfile)
    }

    private fun k(): EngineTestKit = kit!!
    private fun srv(): ScenarioServer = server!!

    private suspend fun awaitStatus(
        id: Long,
        vararg statuses: DownloadStatus,
        timeoutMs: Long = 180_000,
    ) {
        withTimeout(timeoutMs) {
            while (true) {
                val row = k().repository.get(id)
                if (row != null && row.status in statuses) return@withTimeout
                delay(50)
            }
        }
    }

    /** Peak live `neodm-worker-*` threads, sampled while [block] runs. */
    private suspend fun samplePeakWorkers(
        sampleMs: Long,
        block: suspend () -> Unit,
    ): Int {
        val peak = AtomicInteger(0)
        val sampler = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default).launch {
            while (true) {
                val count = Thread.getAllStackTraces().keys.count { it.name.startsWith("neodm-worker") }
                peak.updateAndGet { maxOf(it, count) }
                delay(sampleMs)
            }
        }
        try {
            block()
        } finally {
            sampler.cancel()
        }
        return peak.get()
    }

    // ---- US-13.2: pooled buffers are reused, nothing allocated per chunk ----

    @Test
    fun `second download of the same file adds zero pool misses`() = runBlocking {
        start(4 * MiB)
        // CI-21: `presence-flip` (ranged, generation 1, 2 MiB/s per
        // connection — the same file and hash as `range-ok`) instead of
        // `range-ok`. The pool is demand-grown from the first download's
        // PEAK concurrent borrows: a 4 MiB file plans 4 × 1 MiB segments,
        // each worker holding one buffer for its whole segment. On
        // `range-ok` a segment streams in ~9 ms on a fast runner, so
        // whether all 4 workers overlap is a scheduling race — the first
        // download can peak at 3 (3 buffers pooled) while the second
        // peaks at 4, legitimately adding one miss (CI run 46802510665:
        // miss 3 -> 4). Throttled to 2 MiB/s each segment lasts ~500 ms,
        // so all 4 workers overlap in BOTH legs deterministically and the
        // zero-miss assertion below measures pool reuse, not launch
        // stagger. The assertion itself is unchanged.
        val url = srv().url("presence-flip")
        val id1 = k().engine.enqueue(
            EnqueueRequest(url, expectedHash = srv().expectedHash(1)),
        )
        awaitStatus(id1, DownloadStatus.COMPLETED)
        assertEquals(srv().expectedHash(1), k().repository.get(id1)!!.actualHash)
        val missAfterFirst = k().pool.missCount
        val reuseAfterFirst = k().pool.reuseCount
        assertTrue("first download must have borrowed buffers (miss $missAfterFirst)", missAfterFirst > 0)

        val id2 = k().engine.enqueue(
            EnqueueRequest(url, expectedHash = srv().expectedHash(1)),
        )
        awaitStatus(id2, DownloadStatus.COMPLETED)
        assertEquals(srv().expectedHash(1), k().repository.get(id2)!!.actualHash)
        // The hot path allocates nothing per chunk: the second download
        // reuses the first download's buffers — zero new misses.
        assertEquals(
            "second download must add zero pool misses (miss $missAfterFirst -> ${k().pool.missCount})",
            missAfterFirst,
            k().pool.missCount,
        )
        assertTrue(
            "second download must reuse buffers (reuse $reuseAfterFirst -> ${k().pool.reuseCount})",
            k().pool.reuseCount > reuseAfterFirst,
        )
        assertEquals("no buffer may stay checked out after completion", 0, k().pool.checkedOut)
    }

    @Test
    fun `second download of the same file adds zero pool misses on the real harness`() = runBlocking {
        assumeTrue("real-harness leg", isRealHarness())
        start(64 * MiB)
        assumeTrue("rate tests need the 64 MiB harness file", srv().fileSize() >= 64 * MiB)
        val url = srv().url("range-ok")
        val id1 = k().engine.enqueue(
            EnqueueRequest(url, expectedHash = srv().expectedHash(1)),
        )
        awaitStatus(id1, DownloadStatus.COMPLETED)
        assertEquals(srv().expectedHash(1), k().repository.get(id1)!!.actualHash)
        val missAfterFirst = k().pool.missCount
        val reuseAfterFirst = k().pool.reuseCount
        val id2 = k().engine.enqueue(
            EnqueueRequest(url, expectedHash = srv().expectedHash(1)),
        )
        awaitStatus(id2, DownloadStatus.COMPLETED)
        assertEquals(srv().expectedHash(1), k().repository.get(id2)!!.actualHash)
        assertEquals(missAfterFirst, k().pool.missCount)
        assertTrue(k().pool.reuseCount > reuseAfterFirst)
        assertEquals(0, k().pool.checkedOut)
    }

    // ---- US-13.2: worker threads stay within the tier bound ----

    @Test
    fun `four parallel downloads stay within the MID worker bound`() = runBlocking {
        start(32 * MiB)
        val bound = k().deviceProfile.maxConcurrentWorkers
        assertEquals(96, bound)
        val peak = samplePeakWorkers(sampleMs = 10) {
            val ids = (1..4).map {
                k().engine.enqueue(
                    EnqueueRequest(srv().url("range-ok"), expectedHash = srv().expectedHash(1)),
                )
            }
            for (id in ids) awaitStatus(id, DownloadStatus.COMPLETED)
            for (id in ids) {
                assertEquals(srv().expectedHash(1), k().repository.get(id)!!.actualHash)
            }
        }
        assertTrue("workers must have run concurrently (peak $peak)", peak >= 8)
        assertTrue("peak live workers ($peak) must stay within the tier bound ($bound)", peak <= bound)
    }

    @Test
    fun `four parallel downloads stay within the MID worker bound on the real harness`() = runBlocking {
        assumeTrue("real-harness leg", isRealHarness())
        start(64 * MiB)
        assumeTrue("needs the 64 MiB harness file", srv().fileSize() >= 64 * MiB)
        val bound = k().deviceProfile.maxConcurrentWorkers
        val peak = samplePeakWorkers(sampleMs = 100) {
            val ids = (1..4).map {
                k().engine.enqueue(
                    EnqueueRequest(srv().url("range-ok"), expectedHash = srv().expectedHash(1)),
                )
            }
            for (id in ids) awaitStatus(id, DownloadStatus.COMPLETED)
            for (id in ids) {
                assertEquals(srv().expectedHash(1), k().repository.get(id)!!.actualHash)
            }
        }
        assertTrue("workers must have run concurrently (peak $peak)", peak >= 8)
        assertTrue("peak live workers ($peak) must stay within the tier bound ($bound)", peak <= bound)
    }
}
