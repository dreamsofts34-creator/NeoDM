package com.dreamsofts.neodm.engine

import com.dreamsofts.neodm.data.DownloadEntity
import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.data.TransferKind
import com.dreamsofts.neodm.network.HealthProbeClient
import com.dreamsofts.neodm.runtime.LinkHealthStore
import com.dreamsofts.neodm.runtime.LinkHealthVerdict
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Phase 6.4 (spec 011, T040, SC-6.4): the health-check harness legs.
 * Written now; executed in the combined Phase 6–7 gate (compile-check
 * only in this chunk).
 *
 * The service under test runs against the harness (fake by default,
 * real when `NEODM_HARNESS_BASE_URL` is set) with rows inserted
 * straight into the in-memory repository — the worker's read path, no
 * engine run needed. The killed link is `nia-killed-link` (every
 * request 404s); the live link is `nia-fast-host`.
 *
 * - Harness kills a link → the next run flags it DEAD and the
 *   verdict offers refresh (`refreshAvailable`).
 * - Single-use URL (`expires=`/`signature=`) is never probed — the
 *   harness log proves zero requests to it — and reads "not checked
 *   — single-use link".
 * - Unreachable host → UNKNOWN, never a false DEAD.
 * - Never opted in (NIA OFF) → no probe runs at all (zero harness
 *   requests, no verdict recorded).
 * - The probe is `GET Range: bytes=0-0`, never HEAD — proven from
 *   the harness request log (`server.log()`), not from the client's
 *   word: every request to a checked link is a GET carrying
 *   `Range: bytes=0-0`, and no HEAD appears anywhere in the log.
 *
 * The mobile-data deferral is NOT a harness leg: the network type is
 * a WorkManager constraint, proven in `HealthCheckWorkerTest` by the
 * `UNMETERED` assertion on the built request (the platform defers
 * the run; the service never sees the network type).
 */
class NiaHealthTest {

    private val MiB = 1024L * 1024L

    private var server: ScenarioServer? = null
    private var settings: FakeEngineSettings? = null
    private var repository: InMemoryRepository? = null
    private var store: LinkHealthStore? = null
    private var service: HealthCheckService? = null

    @Before
    fun setUp() {
        settings = FakeEngineSettings()
        // setNiaEnabled is suspend (the EngineSettings interface) —
        // set the default ON here; the opted-out leg overrides it
        // inside its own runBlocking body.
        runBlocking { settings!!.setNiaEnabled(true) }
        repository = InMemoryRepository()
        store = LinkHealthStore()
        service = HealthCheckService(
            repository = repository!!,
            probeClient = HealthProbeClient(
                OkHttpClient.Builder().followRedirects(false).build(),
            ),
            store = store!!,
            engineSettings = settings!!,
        )
    }

    @After
    fun tearDown() {
        server?.close()
        server = null
    }

    private fun isRealHarness(): Boolean {
        val real = System.getenv("NEODM_HARNESS_BASE_URL")?.takeIf { it.isNotBlank() }
            ?: System.getProperty("neodm.harness.baseUrl")?.takeIf { it.isNotBlank() }
        return real != null
    }

    private fun startServer() {
        server?.close()
        val s = if (isRealHarness()) HarnessEnv.create() else FakeHarness(1 * MiB)
        s.reset()
        server = s
    }

    private fun srv(): ScenarioServer = server!!

    private suspend fun insertQueued(url: String): Long {
        val now = System.currentTimeMillis()
        return repository!!.insert(
            DownloadEntity(
                url = url,
                finalUrl = url,
                fileName = "file.bin",
                mimeType = "application/octet-stream",
                totalBytes = srv().fileSize(),
                transferKind = TransferKind.RANGE,
                status = DownloadStatus.QUEUED,
                partPath = "",
                downloadedBytes = 0,
                createdAt = now,
                updatedAt = now,
            ),
        )
    }

    @Test
    fun `harness kills a link - the next run flags it DEAD and offers refresh`() = runBlocking {
        startServer()
        val id = insertQueued(srv().url("nia-killed-link"))
        // RealHarness.reset() is a no-op (no reset endpoint), so the
        // harness log accumulates across tests in this worker — slice
        // assertions to this test's own requests (gate fix, spec 011).
        val logBefore = srv().log().size
        val outcome = service!!.runCheck()
        assertTrue(outcome is HealthCheckService.Outcome.Checked)
        val checked = outcome as HealthCheckService.Outcome.Checked
        assertEquals(1, checked.probed)
        assertEquals(1, checked.dead)
        assertEquals(0, checked.notChecked)
        val health = store!!.get(id)
        assertTrue("a verdict must be recorded", health != null)
        assertEquals(LinkHealthVerdict.DEAD, health!!.verdict)
        assertTrue("a DEAD link must offer the refresh path", health.refreshAvailable)
        assertTrue(health.reason.contains("refresh available"))
        // Request-log proof: the probe was a ranged GET, never HEAD.
        val probeRequests = srv().log().filter { it.path.contains("nia-killed-link") }
        assertTrue("the killed link must have been probed", probeRequests.isNotEmpty())
        assertTrue(probeRequests.all { it.method == "GET" })
        assertTrue(probeRequests.all { it.range == "bytes=0-0" })
        assertTrue(
            "no HEAD may appear in this test's own probe requests",
            srv().log().drop(logBefore).none { it.method == "HEAD" },
        )
    }

    @Test
    fun `live link - the run flags it HEALTHY`() = runBlocking {
        startServer()
        val id = insertQueued(srv().url("nia-fast-host"))
        val outcome = service!!.runCheck()
        assertTrue(outcome is HealthCheckService.Outcome.Checked)
        assertEquals(LinkHealthVerdict.HEALTHY, store!!.get(id)!!.verdict)
        assertEquals("link alive", store!!.get(id)!!.reason)
    }

    @Test
    fun `single-use URL - never probed and reads not checked`() = runBlocking {
        startServer()
        val signedUrl = srv().url("nia-fast-host") + "?expires=1893456000&signature=abc123"
        val id = insertQueued(signedUrl)
        // Log accumulates across tests in this worker (no reset
        // endpoint) — slice to this test's own requests (gate fix).
        val logBefore = srv().log().size
        val outcome = service!!.runCheck()
        assertTrue(outcome is HealthCheckService.Outcome.Checked)
        val checked = outcome as HealthCheckService.Outcome.Checked
        assertEquals("a single-use URL must not be probed", 0, checked.probed)
        assertEquals(1, checked.notChecked)
        val health = store!!.get(id)
        assertTrue("a verdict must be recorded", health != null)
        assertEquals(LinkHealthVerdict.NOT_CHECKED, health!!.verdict)
        assertTrue(health.reason.contains("not checked — single-use link"))
        assertTrue(
            "the harness log must prove zero requests to the single-use URL",
            srv().log().drop(logBefore).none { it.path.contains("nia-fast-host") },
        )
    }

    @Test
    fun `unreachable host - UNKNOWN never a false DEAD`() = runBlocking {
        startServer()
        val id = insertQueued("http://127.0.0.1:1/file.bin")
        val outcome = service!!.runCheck()
        assertTrue(outcome is HealthCheckService.Outcome.Checked)
        val health = store!!.get(id)
        assertTrue("a verdict must be recorded", health != null)
        assertEquals(
            "an unreachable host must be UNKNOWN, never a false DEAD",
            LinkHealthVerdict.UNKNOWN,
            health!!.verdict,
        )
        assertTrue(health.reason.contains("could not check"))
    }

    @Test
    fun `never opted in - no probe runs at all`() = runBlocking {
        startServer()
        settings!!.setNiaEnabled(false)
        val id = insertQueued(srv().url("nia-killed-link"))
        // Log accumulates across tests in this worker (no reset
        // endpoint) — slice to this test's own requests (gate fix).
        val logBefore = srv().log().size
        val outcome = service!!.runCheck()
        assertTrue(outcome is HealthCheckService.Outcome.Skipped)
        assertEquals("no verdict may be recorded while opted out", null, store!!.get(id))
        assertTrue(
            "the harness log must prove zero probe requests while opted out",
            srv().log().drop(logBefore).none { it.path.contains("nia-killed-link") },
        )
    }

    @Test
    fun `paused rows are checked, running and completed rows are not`() = runBlocking {
        startServer()
        val now = System.currentTimeMillis()
        val pausedId = repository!!.insert(
            DownloadEntity(
                url = srv().url("nia-fast-host"),
                finalUrl = srv().url("nia-fast-host"),
                fileName = "paused.bin",
                transferKind = TransferKind.RANGE,
                status = DownloadStatus.PAUSED,
                partPath = "",
                createdAt = now,
                updatedAt = now,
            ),
        )
        val runningId = repository!!.insert(
            DownloadEntity(
                url = srv().url("nia-fast-host"),
                finalUrl = srv().url("nia-fast-host"),
                fileName = "running.bin",
                transferKind = TransferKind.RANGE,
                status = DownloadStatus.RUNNING,
                partPath = "",
                createdAt = now,
                updatedAt = now,
            ),
        )
        val outcome = service!!.runCheck()
        assertTrue(outcome is HealthCheckService.Outcome.Checked)
        assertEquals("only the paused row is probed", 1, (outcome as HealthCheckService.Outcome.Checked).probed)
        assertTrue("a paused row gets a verdict", store!!.get(pausedId) != null)
        assertEquals("a running row is never probed", null, store!!.get(runningId))
    }
}
