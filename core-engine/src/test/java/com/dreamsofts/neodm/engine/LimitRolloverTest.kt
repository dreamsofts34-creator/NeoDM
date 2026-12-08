package com.dreamsofts.neodm.engine

import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.runtime.DeviceProfile
import com.dreamsofts.neodm.runtime.DeviceTier
import com.dreamsofts.neodm.runtime.QueueCap
import com.dreamsofts.neodm.runtime.QueueCapStore
import java.util.Collections
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * B-8 regression tests (backend stability audit §8, 2026-12-08):
 * a WAITING_LIMIT row resumes at the cap rollover with the app
 * alive — no tap, no restart. The engine arms a re-check at the
 * cap period end ([QueueCap.periodEndMs]) when the row parks (and
 * whenever a re-check still finds it spent); the job runs the same
 * [resumeLimitParked] engine start and worker starts already run.
 *
 * The kit's `delayMs` RECORDS waits instead of waiting them, so the
 * rollover job fires at once in tests: the scheduled instant is
 * proven from the recorded delay (≈ periodEnd − now), and the
 * resumption is proven by letting the fake cap roll over between
 * the park's own read and the job's re-check ([unspendAfterReads]).
 */
class LimitRolloverTest {

    private var server: ScenarioServer? = null
    private var kit: EngineTestKit? = null
    private var capStore: FakeQueueCapStore? = null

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
        capStore = null
    }

    private fun isRealHarness(): Boolean {
        val real = System.getenv("NEODM_HARNESS_BASE_URL")?.takeIf { it.isNotBlank() }
            ?: System.getProperty("neodm.harness.baseUrl")?.takeIf { it.isNotBlank() }
        return real != null
    }

    private fun newServer(size: Long): ScenarioServer =
        if (isRealHarness()) HarnessEnv.create() else FakeHarness(size)

    private fun start(
        size: Long = 1L * 1024 * 1024,
        spent: Boolean = true,
        unspendAfterReads: Int? = null,
    ) {
        kit?.close()
        server?.close()
        val s = newServer(size)
        s.reset()
        server = s
        val store = FakeQueueCapStore(
            cappedQueueId = 7L,
            spent = spent,
            // The rollover is 60 s out: the recorded re-check delay
            // must land just under it (park ~1 s after construction).
            periodEndMs = System.currentTimeMillis() + 60_000,
            unspendAfterReads = unspendAfterReads,
        )
        capStore = store
        kit = EngineTestKit(
            s,
            networkPolicy = null,
            deviceProfile = DeviceProfile(DeviceTier.MID, 100),
            queueCapStore = store,
        )
    }

    private fun k(): EngineTestKit = kit!!
    private fun srv(): ScenarioServer = server!!
    private fun store(): FakeQueueCapStore = capStore!!

    private suspend fun awaitStatus(
        id: Long,
        vararg statuses: DownloadStatus,
        timeoutMs: Long = 60_000,
    ) {
        withTimeout(timeoutMs) {
            while (true) {
                val row = k().repository.get(id)
                if (row != null && row.status in statuses) return@withTimeout
                delay(10)
            }
        }
    }

    private suspend fun awaitCompleted(id: Long, timeoutMs: Long = 120_000) {
        awaitStatus(id, DownloadStatus.COMPLETED, timeoutMs = timeoutMs)
    }

    /**
     * The rollover re-check job is armed asynchronously from the park
     * (parkForLimit writes WAITING_LIMIT first, then arms the job),
     * so the recorded delay may land a tick after the park is
     * observable — poll for it instead of asserting immediately.
     */
    private suspend fun awaitRecheckArmed(timeoutMs: Long = 10_000) {
        withTimeout(timeoutMs) {
            while (true) {
                if (k().delays.any { it in 50_000..60_000 }) return@withTimeout
                delay(10)
            }
        }
    }

    @Test
    fun `cap rollover with app alive resumes a limit-parked download without any tap`() =
        runBlocking {
            // Fresh kit: the cap rolls over on the job's re-check
            // (2nd isCapSpent read) — the virtual rollover.
            start(unspendAfterReads = 2)
            val id = k().engine.enqueue(
                EnqueueRequest(srv().url("slow"), queueId = 7L),
            )
            val seen = Collections.synchronizedList(
                mutableListOf<Pair<DownloadStatus, String?>>(),
            )
            val collectJob = launch {
                k().engine.observe(id).collect { event ->
                    if (event is DownloadEvent.StateChanged) {
                        seen.add(event.status to event.reason)
                    }
                }
            }
            try {
                // No tap, no second download, no restart: the parked
                // row completes on the rollover job alone.
                awaitCompleted(id)
                assertTrue(
                    "the row must have parked for the spent cap first: $seen",
                    DownloadStatus.WAITING_LIMIT to "CAP_SPENT" in seen,
                )
                assertTrue(
                    "a re-check must be armed at the rollover instant: ${k().delays}",
                    k().delays.any { it in 50_000..60_000 },
                )
            } finally {
                collectJob.cancel()
            }
        }

    @Test
    fun `parked row stays parked while the cap is spent and resumes when the cap lifts`() =
        runBlocking {
            val id = k().engine.enqueue(
                EnqueueRequest(srv().url("slow"), queueId = 7L),
            )
            awaitStatus(id, DownloadStatus.WAITING_LIMIT)
            val row = k().repository.get(id)!!
            assertEquals("CAP_SPENT", row.errorReason)
            awaitRecheckArmed()
            assertTrue(
                "a re-check must be armed at the rollover instant: ${k().delays}",
                k().delays.any { it in 50_000..60_000 },
            )
            // Stability: the job's immediate re-check found the cap
            // still spent and did not resume the row.
            delay(500)
            assertEquals(
                DownloadStatus.WAITING_LIMIT,
                k().repository.get(id)!!.status,
            )
            // The cap lifts; the next engine activity re-checks the
            // parked rows (the pre-existing trigger) and resumes it.
            store().spent = false
            k().engine.enqueue(EnqueueRequest(srv().url("range-ok")))
            awaitCompleted(id)
        }
}

/**
 * Queue-aware cap store for the B-8 tests: only [cappedQueueId] is
 * ever spent. [unspendAfterReads] simulates the rollover in virtual
 * time — once `isCapSpent` has been read that many times, the cap
 * reads as spent-no-more (the new period started).
 */
private class FakeQueueCapStore(
    private val cappedQueueId: Long,
    var spent: Boolean,
    var periodEndMs: Long,
    private val unspendAfterReads: Int? = null,
) : QueueCapStore {
    var reads: Int = 0

    override suspend fun capFor(queueId: Long): QueueCap? {
        if (queueId != cappedQueueId) return null
        return QueueCap(
            queueId = queueId,
            capEnabled = true,
            capBytes = 1L * 1024 * 1024,
            capHours = 1,
            capPeriodStartMs = periodEndMs - 3_600_000L,
            capBytesUsed = if (spent) 1L * 1024 * 1024 else 0L,
        )
    }

    override suspend fun isCapSpent(queueId: Long, nowMs: Long): Boolean {
        reads++
        if (queueId != cappedQueueId) return false
        if (unspendAfterReads != null && reads >= unspendAfterReads) return false
        return spent
    }
}
