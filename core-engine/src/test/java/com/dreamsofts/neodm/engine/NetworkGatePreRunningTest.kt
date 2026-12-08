package com.dreamsofts.neodm.engine

import com.dreamsofts.neodm.data.DownloadEntity
import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.runtime.DeviceProfile
import com.dreamsofts.neodm.runtime.DeviceTier
import java.io.File
import java.util.Collections
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * B-3 regression tests (backend stability audit §8, 2026-12-08):
 * the network gate runs BEFORE the RUNNING transition, so a start
 * the network forbids parks pre-RUNNING — the row never flashes
 * Running → Waiting — and the wait reason rides on the row (the
 * list renders it via `waitReasonText(errorReason)`, Beta Bug 3).
 *
 * The rows are seeded directly (RecoveryTest pattern) so the event
 * collector attaches BEFORE the worker starts — a collector started
 * after `enqueue` returns could miss a microsecond RUNNING flash,
 * while a seeded row + pre-attached collector sees every transition.
 * Seeding also bypasses the probe, so the harness log proves no
 * transfer request ever went out on the forbidden network.
 */
class NetworkGatePreRunningTest {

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
            isWifi = false,
            isMetered = true,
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

    private suspend fun awaitCompleted(id: Long, timeoutMs: Long = 120_000) {
        awaitStatus(id, DownloadStatus.COMPLETED, timeoutMs = timeoutMs)
    }

    /**
     * A pre-probed row in [status], ready for a worker start: the
     * probe already ran (finalUrl set), so `runWorker` goes straight
     * to the preflight + gate.
     */
    private suspend fun seed(
        status: DownloadStatus,
        wifiOnly: Boolean = true,
        downloadedBytes: Long = 0,
        nextRetryAt: Long? = null,
    ): Long {
        val now = System.currentTimeMillis()
        val url = srv().url("range-ok")
        val id = k().repository.insert(
            DownloadEntity(
                url = url,
                finalUrl = url,
                fileName = "file.bin",
                partPath = "",
                totalBytes = 1L * 1024 * 1024,
                downloadedBytes = downloadedBytes,
                status = status,
                wifiOnly = wifiOnly,
                nextRetryAt = nextRetryAt,
                createdAt = now,
                updatedAt = now,
            ),
        )
        val partFile = File(k().partDir, "$id.part")
        k().repository.update(k().repository.get(id)!!.copy(partPath = partFile.absolutePath))
        return id
    }

    /** Records every StateChanged status for [id] from now on. */
    private fun CoroutineScope.recordStatuses(
        id: Long,
        seen: MutableList<DownloadStatus>,
    ) = launch {
        k().engine.observe(id).collect { event ->
            if (event is DownloadEvent.StateChanged) seen.add(event.status)
        }
    }

    private fun nonHarnessRequests() =
        srv().log().filter { !it.path.startsWith("/__harness/") }

    @Test
    fun `gate refuses a wifi-only start before RUNNING - row never flashes RUNNING and carries WIFI_ONLY`() =
        runBlocking {
            val id = seed(DownloadStatus.QUEUED)
            val seen = Collections.synchronizedList(mutableListOf<DownloadStatus>())
            val collectJob = recordStatuses(id, seen)
            try {
                k().engine.resume(id)
                awaitStatus(id, DownloadStatus.WAITING_NETWORK)
                val row = k().repository.get(id)!!
                assertEquals("WIFI_ONLY", row.errorReason)
                assertEquals(0, row.downloadedBytes)
                assertFalse(
                    "row must never flash RUNNING: $seen",
                    DownloadStatus.RUNNING in seen,
                )
                assertTrue(
                    "no transfer request on the forbidden network: ${nonHarnessRequests()}",
                    nonHarnessRequests().isEmpty(),
                )
                // Wi-Fi returns: the auto-redrive still works — the
                // parked row resumes and completes with no tap.
                pol().setWifi(true)
                pol().setMetered(false)
                awaitCompleted(id)
            } finally {
                collectJob.cancel()
            }
        }

    @Test
    fun `resume on a WAITING_NETWORK row with the network still forbidding starts no worker`() =
        runBlocking {
            val id = seed(DownloadStatus.QUEUED)
            k().engine.resume(id)
            awaitStatus(id, DownloadStatus.WAITING_NETWORK)

            val seen = Collections.synchronizedList(mutableListOf<DownloadStatus>())
            val collectJob = recordStatuses(id, seen)
            try {
                k().engine.resume(id)
                delay(500)
                val row = k().repository.get(id)!!
                assertEquals(DownloadStatus.WAITING_NETWORK, row.status)
                assertEquals("WIFI_ONLY", row.errorReason)
                assertFalse(
                    "a refused resume must not start a worker: $seen",
                    DownloadStatus.RUNNING in seen,
                )
                assertTrue(
                    "no transfer request from the refused resume: ${nonHarnessRequests()}",
                    nonHarnessRequests().isEmpty(),
                )
                // The refused tap did not cancel the auto-redrive:
                // Wi-Fi returning still resumes the row.
                pol().setWifi(true)
                pol().setMetered(false)
                awaitCompleted(id)
            } finally {
                collectJob.cancel()
            }
        }

    @Test
    fun `manual resume of a PAUSED row while the network forbids parks in WAITING_NETWORK and auto-resumes`() =
        runBlocking {
            val id = seed(DownloadStatus.PAUSED)
            val seen = Collections.synchronizedList(mutableListOf<DownloadStatus>())
            val collectJob = recordStatuses(id, seen)
            try {
                k().engine.resume(id)
                awaitStatus(id, DownloadStatus.WAITING_NETWORK)
                val row = k().repository.get(id)!!
                assertEquals("WIFI_ONLY", row.errorReason)
                assertFalse(
                    "a resumed PAUSED row must never flash RUNNING: $seen",
                    DownloadStatus.RUNNING in seen,
                )
                pol().setWifi(true)
                pol().setMetered(false)
                awaitCompleted(id)
            } finally {
                collectJob.cancel()
            }
        }

    @Test
    fun `gate refusal of a RETRY_WAIT row parks in WAITING_NETWORK without flashing RUNNING`() =
        runBlocking {
            val id = seed(
                DownloadStatus.RETRY_WAIT,
                nextRetryAt = System.currentTimeMillis() - 1_000,
            )
            val seen = Collections.synchronizedList(mutableListOf<DownloadStatus>())
            val collectJob = recordStatuses(id, seen)
            try {
                k().engine.resume(id)
                awaitStatus(id, DownloadStatus.WAITING_NETWORK)
                assertEquals("WIFI_ONLY", k().repository.get(id)!!.errorReason)
                assertFalse(
                    "a refused RETRY_WAIT row must never flash RUNNING: $seen",
                    DownloadStatus.RUNNING in seen,
                )
                pol().setWifi(true)
                pol().setMetered(false)
                awaitCompleted(id)
            } finally {
                collectJob.cancel()
            }
        }
}
