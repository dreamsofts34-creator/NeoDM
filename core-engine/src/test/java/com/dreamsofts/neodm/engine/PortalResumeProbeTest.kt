package com.dreamsofts.neodm.engine

import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.runtime.DeviceProfile
import com.dreamsofts.neodm.runtime.DeviceTier
import java.io.File
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

/**
 * Beta fix plan — ENGINE lane (2026-11-30). Portal-transfer resume
 * stall probe (top defect, spec 010 proof §10, next diagnostic step).
 *
 * The stall is a resume that never starts after a captive-portal park:
 * the stalled run showed zero requests after the park for 180 s, while
 * the passing run resumed in 2.4 s. The mechanism is UNPROVEN — this
 * probe does NOT guess a fix. It forces the gate-fix shape in a FULL
 * suite (this test runs as part of `:core-engine:testDebugUnitTest`,
 * not a filtered run) and captures the resume dispatch state
 * (`resumeJobs` / `workers` / `databaseHealthy`) at the moment the
 * portal clears, so that if the stall reproduces, the capture shows
 * WHY (no resume job scheduled? a stale worker handle? an unhealthy
 * database?) instead of another silent timeout.
 *
 * The gate-fix shape (from the 2026-11-28 gate fix in `parkForNetwork`):
 * the entry gate parks the row BEFORE any transfer (the snapshot says
 * portal, so the one-shot transfer portal is NOT consumed); the clear
 * schedules a resume; the resume's transfer hits the one-shot portal
 * and re-parks AFTER the clear; the re-park self-schedules a second
 * resume (the gate fix) and the download completes. The existing
 * transfer test (`NetworkPolicyHarnessTest`, "portal html on the
 * transfer request parks...") exercises this shape and passed in the
 * gate — this probe adds the in-worker capture and repeats it 3 times
 * in the full suite, where the stall was observed.
 *
 * A timeout failure prints the full captured trace (row state, resume
 * jobs, worker handles, database health, harness request log) — that
 * trace IS the diagnostic payload; do not delete it.
 */
class PortalResumeProbeTest {

    private var server: ScenarioServer? = null
    private var kit: EngineTestKit? = null
    private var policy: FakeNetworkPolicy? = null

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
        policy = null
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
        initial: ConnectivitySnapshot = ConnectivitySnapshot(
            isConnected = true,
            isWifi = true,
            isMetered = false,
            isCaptivePortal = false,
        ),
    ) {
        kit?.close()
        server?.close()
        val s = newServer(size)
        s.reset()
        server = s
        val fake = FakeNetworkPolicy(initial)
        policy = fake
        kit = EngineTestKit(
            s,
            networkPolicy = fake,
            deviceProfile = DeviceProfile(DeviceTier.MID, 100),
        )
    }

    private fun k(): EngineTestKit = kit!!
    private fun srv(): ScenarioServer = server!!
    private fun pol(): FakeNetworkPolicy = policy!!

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

    private suspend fun awaitCompleted(id: Long, timeoutMs: Long = 180_000) {
        awaitStatus(id, DownloadStatus.COMPLETED, timeoutMs = timeoutMs)
        val row = k().repository.get(id)!!
        assertEquals(srv().expectedHash(), row.actualHash)
    }

    /** Reflective read of a private ConcurrentHashMap field on EngineImpl. */
    private fun mapField(engine: EngineImpl, name: String): Map<*, *> {
        val f = EngineImpl::class.java.getDeclaredField(name).apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        return f.get(engine) as Map<*, *>
    }

    /**
     * One-line dispatch snapshot: row state + the three resume-dispatch
     * facts the stall diagnosis needs (resume jobs, live workers,
     * database health) + live segment handles.
     */
    private suspend fun dispatchSnapshot(id: Long, label: String): String {
        val engine = k().engine
        val row = k().repository.get(id)
        val resumeJobs = mapField(engine, "resumeJobs")
        val workers = mapField(engine, "workers")
        val segmentHandles = mapField(engine, "segmentHandles")
        return "$label status=${row?.status} reason=${row?.errorReason} " +
            "bytes=${row?.downloadedBytes} resumeJobs=${resumeJobs.keys} " +
            "workers=${workers.keys} segmentHandles=${segmentHandles.size} " +
            "dbHealthy=${engine.databaseHealthy}"
    }

    @Test
    fun `gate-fix shape re-park resumes to completion with clear-time dispatch capture`() = runBlocking {
        // 3 iterations: the stall is intermittent (the previous probe
        // ran 6 iterations + 2 full-suite legs without reproducing it),
        // and each iteration uses a FRESH kit + FRESH server so the
        // one-shot transfer portal is armed (its counter is closure
        // state per harness start; reset() does not re-arm it).
        repeat(3) { iteration ->
            start()
            val trace = mutableListOf<String>()
            var reparkObserved = false
            var resumedOnce = false
            var completed = false
            var clearAtMs = 0L
            val startedAtMs = System.currentTimeMillis()

            // Entry-gate park: the snapshot says "portal" BEFORE the
            // enqueue, so the worker parks at the network gate before
            // any transfer request — the one-shot transfer portal is
            // NOT consumed, and the resume's transfer is the request
            // that will hit it.
            pol().setCaptivePortal(true)
            val id = k().engine.enqueue(
                EnqueueRequest(srv().url("captive-portal") + "?mode=transfer"),
            )
            awaitStatus(id, DownloadStatus.WAITING_NETWORK, timeoutMs = 60_000)
            val parked = k().repository.get(id)!!
            assertEquals("CAPTIVE_PORTAL", parked.errorReason)
            assertEquals(
                "entry-gate park must not have transferred any bytes",
                0, parked.downloadedBytes,
            )
            trace.add(dispatchSnapshot(id, "parked"))

            // Tracer: samples the dispatch state every 100 ms from the
            // clear until completion, so a stall leaves a timeline
            // instead of a single final state.
            val tracer: Job = launch {
                while (true) {
                    val row = k().repository.get(id)
                    if (row != null && clearAtMs > 0) {
                        // A re-park is WAITING_NETWORK observed AFTER
                        // the row already left it once (the first resume
                        // started the worker). The row is WAITING_NETWORK
                        // immediately after the clear too (before the
                        // first resume fires), which is NOT a re-park.
                        if (row.status == DownloadStatus.RUNNING ||
                            row.status == DownloadStatus.PROBING
                        ) {
                            resumedOnce = true
                        } else if (row.status == DownloadStatus.WAITING_NETWORK && resumedOnce) {
                            reparkObserved = true
                        }
                    }
                    trace.add(dispatchSnapshot(id, "t+${System.currentTimeMillis() - startedAtMs}ms"))
                    delay(100)
                }
            }
            try {
                // The clear: the moment the resume dispatch matters.
                // Capture the dispatch state at the clear itself, then
                // at +100 ms / +500 ms / +1 s — a resume job that never
                // appears, or a stale worker handle, is visible here.
                clearAtMs = System.currentTimeMillis()
                pol().setCaptivePortal(false)
                trace.add(dispatchSnapshot(id, "CLEAR"))
                delay(100)
                trace.add(dispatchSnapshot(id, "CLEAR+100ms"))
                delay(400)
                trace.add(dispatchSnapshot(id, "CLEAR+500ms"))
                delay(500)
                trace.add(dispatchSnapshot(id, "CLEAR+1000ms"))

                try {
                    awaitCompleted(id, timeoutMs = 120_000)
                    completed = true
                } catch (_: Exception) {
                    // The stall reproduced: fail with the full trace so
                    // the diagnosis has the dispatch state, not just a
                    // timeout. Keep the harness request log too.
                    val log = runCatching { srv().log() }.getOrNull() ?: "<no harness log>"
                    fail(
                        "PORTAL STALL REPRODUCED (iteration ${iteration + 1}): " +
                            "no completion 120 s after the portal cleared.\n" +
                            "reparkObserved=$reparkObserved\n" +
                            "dispatch trace:\n${trace.joinToString("\n")}\n" +
                            "harness log:\n$log",
                    )
                }
            } finally {
                tracer.cancel()
            }

            assertTrue("iteration ${iteration + 1} must complete", completed)
            // The re-park proves the one-shot portal was actually hit
            // on the resume's transfer (the gate-fix shape). If it was
            // NOT observed, the portal was already consumed (real
            // harness shared across the suite) and this iteration only
            // proves the entry-gate resume, not the re-park shape —
            // still a pass, but say so plainly.
            println(
                "[PortalResumeProbe] iteration ${iteration + 1}: " +
                    "completed=true reparkObserved=$reparkObserved " +
                    "resumeDelays=${k().delays}",
            )
            // Fresh kit + server for the next iteration.
            kit?.close()
            server?.close()
            kit = null
            server = null
            policy = null
        }
    }
}
