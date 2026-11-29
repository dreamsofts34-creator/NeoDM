package com.dreamsofts.neodm.engine

import com.dreamsofts.neodm.data.DownloadEntity
import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.data.TransferKind
import com.dreamsofts.neodm.network.HealthProbeClient
import com.dreamsofts.neodm.runtime.LinkHealthStore
import com.dreamsofts.neodm.runtime.LinkHealthVerdict
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequest
import kotlinx.coroutines.runBlocking
import okhttp3.Call
import okhttp3.Headers
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 6.4 (spec 011, T041, SC-6.4): the health-check worker tests.
 * Written now; executed in the combined Phase 6–7 gate (compile-check
 * only in this chunk).
 *
 * - WorkManager periodic constraints: 6-hour interval (far above the
 *   15-minute platform floor — `MIN_PERIODIC_INTERVAL_MILLIS`),
 *   Doze-deferrable by construction (periodic work never runs in
 *   Doze), Wi-Fi-only (`UNMETERED` — on mobile-data-only WorkManager
 *   defers the run; the service never sees the network type).
 * - Verdict mapping (the pure `verdictFor` rule): 2xx HEALTHY,
 *   404/410 DEAD, everything else UNKNOWN — never a false DEAD.
 * - Budget recording (T008): one run's accounting (probed / dead /
 *   not-checked) is surfaced in the worker result's output data.
 * - Single-use exclusion + expiry score: the pure rules, including
 *   that the score only warns (it never triggers a probe).
 *
 * The worker's `doWork` glue (Hilt entry-point resolution) is not
 * unit-testable — there is no Hilt app in a JVM unit test, and
 * `work-testing` is not in the tree — so it is verified in the
 * combined gate, where the worker runs against the real harness
 * (`NiaHealthTest`'s killed-link leg drives the same service). The
 * mapping it applies (`resultFor`) is tested here directly.
 */
class HealthCheckWorkerTest {

    private val requests = mutableListOf<Request>()

    /** A probe client answering [statusByUrl] per URL, recording every request. */
    private fun clientReturning(statusByUrl: (String) -> Int?): HealthProbeClient {
        val factory = Call.Factory { request ->
            requests.add(request)
            FakeCall(request) {
                val status = statusByUrl(request.url.toString())
                if (status == null) throw java.io.IOException("unreachable test host")
                Response.Builder()
                    .request(request)
                    .protocol(Protocol.HTTP_1_1)
                    .code(status)
                    .message("test")
                    .headers(Headers.headersOf("Content-Length", "1"))
                    .body("x".toResponseBody(null))
                    .build()
            }
        }
        return HealthProbeClient(factory)
    }

    private fun serviceWith(
        repository: InMemoryRepository,
        probeClient: HealthProbeClient,
        store: LinkHealthStore,
        niaEnabled: Boolean,
    ): HealthCheckService {
        val settings = FakeEngineSettings()
        runBlocking { settings.setNiaEnabled(niaEnabled) }
        return HealthCheckService(
            repository = repository,
            probeClient = probeClient,
            store = store,
            engineSettings = settings,
        )
    }

    private suspend fun insertQueued(
        repository: InMemoryRepository,
        url: String,
        status: DownloadStatus = DownloadStatus.QUEUED,
    ): Long {
        val now = System.currentTimeMillis()
        return repository.insert(
            DownloadEntity(
                url = url,
                finalUrl = url,
                fileName = "file.bin",
                transferKind = TransferKind.RANGE,
                status = status,
                partPath = "",
                createdAt = now,
                updatedAt = now,
            ),
        )
    }

    // ---- WorkManager periodic constraints (FR-641) ----

    @Test
    fun `buildRequest is periodic, six-hourly, and Wi-Fi-only`() {
        val request = HealthCheckWorker.buildRequest()
        assertEquals(HealthCheckWorker.WORK_NAME, "health-check")
        assertEquals(
            "the interval must clear the 15-minute platform floor by a wide margin",
            6L * 60L * 60L * 1000L,
            request.workSpec.intervalDuration,
        )
        assertTrue(
            "the interval must be at least the platform minimum",
            request.workSpec.intervalDuration >= PeriodicWorkRequest.MIN_PERIODIC_INTERVAL_MILLIS,
        )
        assertEquals(
            "Wi-Fi-only by default: the run defers on mobile data and never spends it on probes",
            NetworkType.UNMETERED,
            request.workSpec.constraints.requiredNetworkType,
        )
        assertFalse(
            "no battery constraint is set (FR-641 names only the network type)",
            request.workSpec.constraints.requiresBatteryNotLow(),
        )
        assertTrue(
            "periodic work is Doze-deferrable by construction",
            request.workSpec.isPeriodic,
        )
    }

    @Test
    fun `resultFor surfaces the run accounting in the output data`() {
        val result = HealthCheckWorker.resultFor(
            HealthCheckService.Outcome.Checked(probed = 3, dead = 1, notChecked = 1),
        )
        assertEquals(3, result.outputData.getInt("probed", -1))
        assertEquals(1, result.outputData.getInt("dead", -1))
        assertEquals(1, result.outputData.getInt("not_checked", -1))
        val skipped = HealthCheckWorker.resultFor(
            HealthCheckService.Outcome.Skipped("NIA off"),
        )
        assertEquals("NIA off", skipped.outputData.getString("skipped"))
    }

    // ---- Verdict mapping (FR-646) ----

    @Test
    fun `verdict mapping - 2xx healthy, 404 and 410 dead, everything else unknown`() {
        val service = serviceWith(
            InMemoryRepository(),
            clientReturning { 200 },
            LinkHealthStore(),
            niaEnabled = true,
        )
        assertEquals(LinkHealthVerdict.HEALTHY, service.verdictFor(200))
        assertEquals(LinkHealthVerdict.HEALTHY, service.verdictFor(206))
        assertEquals(LinkHealthVerdict.DEAD, service.verdictFor(404))
        assertEquals(LinkHealthVerdict.DEAD, service.verdictFor(410))
        assertEquals(LinkHealthVerdict.UNKNOWN, service.verdictFor(401))
        assertEquals(LinkHealthVerdict.UNKNOWN, service.verdictFor(403))
        assertEquals(LinkHealthVerdict.UNKNOWN, service.verdictFor(500))
        assertEquals(LinkHealthVerdict.UNKNOWN, service.verdictFor(503))
        assertEquals(LinkHealthVerdict.UNKNOWN, service.verdictFor(null))
    }

    // ---- Budget recording (T008) + single-use exclusion (FR-643/FR-644) ----

    @Test
    fun `one run records its budget - probed, dead, and not-checked counts`() = runBlocking {
        val repository = InMemoryRepository()
        val store = LinkHealthStore()
        insertQueued(repository, "https://example.test/live.bin")
        insertQueued(repository, "https://example.test/dead.bin")
        insertQueued(repository, "https://example.test/signed.bin?expires=1893456000&signature=abc")
        val service = serviceWith(
            repository,
            clientReturning { url -> if (url.contains("dead.bin")) 404 else 200 },
            store,
            niaEnabled = true,
        )
        val outcome = service.runCheck()
        assertTrue(outcome is HealthCheckService.Outcome.Checked)
        val checked = outcome as HealthCheckService.Outcome.Checked
        assertEquals("two links probed, the signed one excluded", 2, checked.probed)
        assertEquals(1, checked.dead)
        assertEquals(1, checked.notChecked)
        assertEquals("the probe budget is exactly the two ranged GETs", 2, requests.size)
        assertTrue(requests.all { it.method == "GET" })
        assertTrue(requests.all { it.header("Range") == "bytes=0-0" })
    }

    @Test
    fun `single-use exclusion - the four params, and the score only warns`() {
        val service = serviceWith(
            InMemoryRepository(),
            clientReturning { 200 },
            LinkHealthStore(),
            niaEnabled = true,
        )
        val base = "https://example.test/file.bin"
        assertFalse(service.isSingleUse(base))
        assertEquals(0, service.expiryScore(base))
        assertTrue(service.isSingleUse("$base?expires=1"))
        assertTrue(service.isSingleUse("$base?signature=abc"))
        assertTrue(service.isSingleUse("$base?token=abc"))
        assertTrue(service.isSingleUse("$base?auth=abc"))
        assertEquals(25, service.expiryScore("$base?expires=1"))
        assertEquals(50, service.expiryScore("$base?expires=1&signature=abc"))
        assertEquals(100, service.expiryScore("$base?expires=1&signature=a&token=b&auth=c"))
        // A param in the path is not a signing param.
        assertFalse(service.isSingleUse("https://example.test/expires/file.bin"))
        // The score never triggers a probe: the service records
        // NOT_CHECKED for a scored URL instead of probing it (proven
        // by the budget test above — zero requests for the signed URL).
    }

    @Test
    fun `unreachable host is UNKNOWN and still counts as probed`() = runBlocking {
        val repository = InMemoryRepository()
        val store = LinkHealthStore()
        val id = insertQueued(repository, "https://unreachable.test/file.bin")
        val service = serviceWith(
            repository,
            clientReturning { null },
            store,
            niaEnabled = true,
        )
        val outcome = service.runCheck()
        assertTrue(outcome is HealthCheckService.Outcome.Checked)
        assertEquals(1, (outcome as HealthCheckService.Outcome.Checked).probed)
        assertEquals(LinkHealthVerdict.UNKNOWN, store.get(id)!!.verdict)
        assertFalse(store.get(id)!!.refreshAvailable)
    }
}
