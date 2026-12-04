package com.dreamsofts.neodm.engine

import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.network.ProbeClient
import com.dreamsofts.neodm.network.ProbeResult
import com.dreamsofts.neodm.runtime.DeviceProfile
import com.dreamsofts.neodm.runtime.DeviceTier
import java.io.IOException
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Beta fix plan — ENGINE lane, Bug 5 (owner 2026-11-30 15:44 PKT).
 *
 * The owner pasted a direct link in the Add sheet and the download
 * never started — no row appeared running, and no error explained why.
 * The start path (`NeoViewModel.start` → `downloadCommands.add`) only
 * signals failure when `add` THROWS; if the enqueue returns but the
 * download never runs, the UI shows nothing and gives no reason.
 *
 * E1 (reproduce): drive the SAME Add path — `engine.enqueue(
 * EnqueueRequest(url))`, the call `NeoViewModel.start` makes — across
 * the link shapes a pasted direct link can hit, and record the
 * user-visible outcome (row status + `errorReason` + event) for each.
 * A shape is a bug if the enqueue returns normally and leaves NO row
 * with a real reason (a silent nothing), or a row stuck with no cause.
 *
 * E3 (proper error handling): every shape below must end in a VISIBLE
 * row carrying the REAL reason — a FAILED row with its cause, or a
 * WAITING_NETWORK row with its wait reason — never an empty list and
 * never a row with no reason. The row's `errorReason` is what the UI
 * must show (the app's fixed "Waiting for Wi-Fi" label for every
 * Waiting state is a UI gap the engine cannot fix from here — see the
 * lane report — but the engine already persists the real reason on
 * the row, so the UI has the truth to display).
 */
class DirectLinkStartTest {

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

    private fun start(size: Long = 1L * 1024 * 1024) {
        kit?.close()
        server?.close()
        val s = newServer(size)
        s.reset()
        server = s
        kit = EngineTestKit(
            s,
            deviceProfile = DeviceProfile(DeviceTier.MID, 100),
        )
    }

    private fun k(): EngineTestKit = kit!!
    private fun srv(): ScenarioServer = server!!

    private suspend fun awaitStatus(
        id: Long,
        vararg statuses: DownloadStatus,
        timeoutMs: Long = 60_000,
    ) {
        try {
            withTimeout(timeoutMs) {
                while (true) {
                    val row = k().repository.get(id)
                    if (row != null && row.status in statuses) return@withTimeout
                    delay(10)
                }
            }
        } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
            // CI-fix-33 diagnostic: the bare timeout hid WHERE the
            // row was stuck (QUEUED vs PROBING vs WAITING_NETWORK vs
            // FAILED). This test flaked under full-suite load with
            // the row never reaching RUNNING in 60 s, and the stuck
            // state is the identifier for the next occurrence. Same
            // timeout, same fail condition — only the message changes.
            val row = k().repository.get(id)
            throw AssertionError(
                "awaitStatus(${statuses.toList()}) timed out after ${timeoutMs}ms; " +
                    "stuck row: status=${row?.status} errorReason=${row?.errorReason} " +
                    "downloaded=${row?.downloadedBytes} total=${row?.totalBytes} " +
                    "updatedAt=${row?.updatedAt}",
                e,
            )
        }
    }

    private suspend fun awaitCompleted(id: Long, timeoutMs: Long = 180_000) {
        awaitStatus(id, DownloadStatus.COMPLETED, timeoutMs = timeoutMs)
        val row = k().repository.get(id)!!
        assertEquals(srv().expectedHash(), row.actualHash)
    }

    /**
     * The Add-path outcome for one pasted link: the row that must exist
     * after `add` returns, with the reason the user must be shown.
     * Fails the test if there is no row, or a row with no reason in a
     * non-running state.
     */
    private suspend fun assertVisibleRowWithReason(id: Long, vararg statuses: DownloadStatus): String {
        val row = k().repository.get(id)
        assertNotNull("a pasted link must leave a visible row (id=$id)", row)
        assertTrue(
            "row must be in ${statuses.toList()}, was ${row!!.status}",
            row.status in statuses,
        )
        return row.errorReason ?: ""
    }

    @Test
    fun `valid direct link starts and completes through the Add path`() = runBlocking {
        // The happy path: the exact call the Add sheet makes.
        val id = k().engine.enqueue(EnqueueRequest(srv().url("range-ok")))
        // CI-fix-35: accept COMPLETED — same observation race as the
        // range-ignored test (RUNNING can be missed between polls).
        awaitStatus(id, DownloadStatus.RUNNING, DownloadStatus.COMPLETED, timeoutMs = 60_000)
        awaitCompleted(id)
    }

    @Test
    fun `404 link fails with a visible FAILED row naming NOT_FOUND`() = runBlocking {
        // An unknown scenario answers 404 {"error":"unknown_scenario"}
        // (ScenarioRegistry) — a dead link pasted in Add.
        val id = k().engine.enqueue(EnqueueRequest(srv().url("no-such-scenario")))
        awaitStatus(id, DownloadStatus.FAILED, timeoutMs = 60_000)
        val reason = assertVisibleRowWithReason(id, DownloadStatus.FAILED)
        assertEquals("NOT_FOUND", reason)
    }

    @Test
    fun `html interstitial parks with CAPTIVE_PORTAL never a silent nothing`() = runBlocking {
        // A link that serves an HTML page where a file was expected
        // (a file-host landing page, a hotel Wi-Fi page): the probe
        // answers the portal page, so the download parks — but the row
        // must carry the REAL reason, not a blank wait. This is the
        // most likely shape of the owner's report: a row parked as
        // CAPTIVE_PORTAL reads in the app as "Waiting for Wi-Fi" (the
        // app's fixed label for every Waiting state), so the owner saw
        // a download that "never started" with no cause.
        val id = k().engine.enqueue(EnqueueRequest(srv().url("captive-portal")))
        awaitStatus(id, DownloadStatus.WAITING_NETWORK, timeoutMs = 60_000)
        val reason = assertVisibleRowWithReason(id, DownloadStatus.WAITING_NETWORK)
        assertEquals("CAPTIVE_PORTAL", reason)
        val row = k().repository.get(id)!!
        assertEquals(0, row.downloadedBytes)
    }

    @Test
    fun `403 link fails with a visible FAILED row naming LINK_EXPIRED`() = runBlocking {
        // A signed/expired link: the probe answers 403, which is
        // AUTH_EXPIRED by definition; with no link refresher the row
        // fails now (never waits forever for a refresher that does
        // not exist) with LINK_EXPIRED.
        val id = k().engine.enqueue(EnqueueRequest(srv().url("forbidden-first-request")))
        awaitStatus(id, DownloadStatus.FAILED, timeoutMs = 60_000)
        val reason = assertVisibleRowWithReason(id, DownloadStatus.FAILED)
        assertEquals("LINK_EXPIRED", reason)
    }

    @Test
    fun `unreachable host fails with a visible FAILED row naming the cause`() = runBlocking {
        // A host that never answers (connection refused on a closed
        // port): the probe fails after its retries, and the row must
        // still exist as FAILED with the network cause — not vanish.
        val id = k().engine.enqueue(EnqueueRequest("http://127.0.0.1:1/file.bin"))
        awaitStatus(id, DownloadStatus.FAILED, timeoutMs = 120_000)
        val reason = assertVisibleRowWithReason(id, DownloadStatus.FAILED)
        assertTrue("a failed start must name its cause, was '$reason'", reason.isNotEmpty())
    }

    @Test
    fun `probe that throws falls through to a transfer with unknown size`() = runBlocking {
        // E2E run 3 (F09-P0): the probe is not a gate — when the probe
        // itself throws, the download must still start (stream mode,
        // unknown size) instead of failing. 1DM has no pre-transfer
        // probe gate (its engine starts the transfer with length -1
        // when unknown). The throwing probe returns null at once (no
        // retry on exceptions), so this leg is fast.
        val throwingProbeKit = EngineTestKit(
            srv(),
            deviceProfile = DeviceProfile(DeviceTier.MID, 100),
            probeClientOverride = object : ProbeClient {
                override suspend fun probe(url: String, headers: Map<String, String>): ProbeResult =
                    throw IOException("simulated transport failure")
            },
        )
        try {
            val id = throwingProbeKit.engine.enqueue(EnqueueRequest(srv().url("range-ok")))
            // CI-fix-35: accept COMPLETED — same observation race
            // (RUNNING can be missed between 10 ms polls).
            withTimeout(60_000) {
                while (throwingProbeKit.repository.get(id)?.status !in
                    setOf(DownloadStatus.RUNNING, DownloadStatus.COMPLETED)) delay(10)
            }
            withTimeout(180_000) {
                while (throwingProbeKit.repository.get(id)?.status != DownloadStatus.COMPLETED) delay(10)
            }
            val row = throwingProbeKit.repository.get(id)!!
            assertEquals(srv().expectedHash(), row.actualHash)
            assertNull("total stays unknown — the probe never answered", row.totalBytes)
        } finally {
            throwingProbeKit.close()
        }
    }

    @Test
    fun `probe answering NETWORK_ERROR falls through to a transfer with unknown size`() = runBlocking {
        // E2E run 3 (F09-P0), the exact run-3 shape: the probe answers
        // NETWORK_ERROR (both GET and HEAD threw IOException) after its
        // retries. The download must still start and complete as a
        // single stream — never fail at the probe. The 120 s RUNNING
        // bound covers the probe's retry backoff (5 attempts).
        val failingProbeKit = EngineTestKit(
            srv(),
            deviceProfile = DeviceProfile(DeviceTier.MID, 100),
            probeClientOverride = FakeProbeClient(
                ProbeResult(
                    finalUrl = "http://127.0.0.1/nope/file.bin",
                    redirectTrail = emptyList(),
                    totalBytes = null,
                    rangeSupported = false,
                    etag = null,
                    etagWeak = null,
                    lastModified = null,
                    fileName = "file.bin",
                    mimeType = null,
                    isTrap = false,
                    failureReason = "NETWORK_ERROR",
                ),
            ),
        )
        try {
            val id = failingProbeKit.engine.enqueue(EnqueueRequest(srv().url("range-ok")))
            // CI-fix-35: accept COMPLETED — same observation race
            // (RUNNING can be missed between 10 ms polls).
            withTimeout(120_000) {
                while (failingProbeKit.repository.get(id)?.status !in
                    setOf(DownloadStatus.RUNNING, DownloadStatus.COMPLETED)) delay(10)
            }
            withTimeout(180_000) {
                while (failingProbeKit.repository.get(id)?.status != DownloadStatus.COMPLETED) delay(10)
            }
            val row = failingProbeKit.repository.get(id)!!
            assertEquals(srv().expectedHash(), row.actualHash)
            assertNull("total stays unknown — the probe never answered", row.totalBytes)
        } finally {
            failingProbeKit.close()
        }
    }

    @Test
    fun `range-ignored link still starts as a single stream`() = runBlocking {
        // A server that answers 200 with no Accept-Ranges (Range
        // ignored): the download must still start — as one stream —
        // never sit QUEUED forever because the planner wanted ranges.
        val id = k().engine.enqueue(EnqueueRequest(srv().url("no-range")))
        // CI-fix-35: accept COMPLETED — the 1 MiB localhost download
        // can finish between 10 ms polls, so RUNNING is never observed
        // (test-observation race, not a product failure: a COMPLETED
        // row proves the link started as a single stream).
        awaitStatus(id, DownloadStatus.RUNNING, DownloadStatus.COMPLETED, timeoutMs = 60_000)
        awaitCompleted(id)
    }

    @Test
    fun `redirect link follows to the file and starts`() = runBlocking {
        // A short link / redirect chain: the probe follows the
        // redirect to the real file and the download starts.
        val id = k().engine.enqueue(EnqueueRequest(srv().url("redirect-chain")))
        // CI-fix-35: accept COMPLETED — same observation race as the
        // range-ignored test (RUNNING can be missed between polls).
        awaitStatus(id, DownloadStatus.RUNNING, DownloadStatus.COMPLETED, timeoutMs = 60_000)
        awaitCompleted(id)
    }
}
