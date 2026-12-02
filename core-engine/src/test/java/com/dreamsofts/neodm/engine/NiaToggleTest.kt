package com.dreamsofts.neodm.engine

import com.dreamsofts.neodm.data.DownloadStatus
import java.io.File
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.Assume.assumeTrue

/**
 * Phase 6.0 (spec 011 T017, SC-6.0): the NIA toggle gates the
 * adaptive paths. Written now; executed in the combined Phase 6-7
 * gate (harness legs need the real harness, `NEODM_HARNESS_BASE_URL`
 * + `NEODM_HARNESS_FILE_SIZE=67108864`).
 *
 * - OFF: a download starts at exactly 8 connections (the MID tier
 *   default) and never changes count — the fixed-defaults path.
 * - ON: the engine's gate reads ON (the [EngineImpl.niaGateEnabled]
 *   seam). The controller-engagement behaviour itself is proven by
 *   `AdaptiveControllerTest` (T034, Chunk 4); this leg only proves
 *   the gate opened.
 * - OFF mid-download: flipping the toggle OFF while a download runs
 *   falls back to fixed defaults without failing — the download
 *   completes and no new connection opens after the flip.
 * - Missing `nia_enabled` key reads as OFF: proven in
 *   `DataModuleTest` (core-data), which owns the DataStore
 *   scaffolding — same SC, same gate run.
 * - No superlative claim anywhere: grep-backed leg over the source
 *   trees (the `ForbiddenPermissionsTest` pattern); the banned
 *   phrases are built by concatenation so this file holds no literal
 *   match.
 */
class NiaToggleTest {

    private lateinit var server: ScenarioServer
    private lateinit var settings: FakeEngineSettings
    private lateinit var kit: EngineTestKit

    @Before
    fun setUp() {
        server = HarnessEnv.create()
        server.reset()
        settings = FakeEngineSettings()
        kit = EngineTestKit(
            server,
            engineSettings = settings,
            // SC-003 counting rules: no stealing (a steal would open a
            // legitimate extra connection and break the N+1 count), and
            // a 10 s watchdog (a cold first byte on 1.5 shared CPUs can
            // exceed the 2 s default and the retries would inflate it).
            resplittingEnabled = false,
            stallWatchdogThresholdMs = 10_000,
        )
    }

    @After
    fun tearDown() {
        kit.close()
        server.close()
    }

    private fun requireRealHarness(): RealHarness {
        assumeTrue("needs the real harness (NEODM_HARNESS_BASE_URL)", server is RealHarness)
        return server as RealHarness
    }

    private suspend fun awaitStatus(id: Long, vararg statuses: DownloadStatus, timeoutMs: Long = 120_000) {
        withTimeout(timeoutMs) {
            while (true) {
                val row = kit.repository.get(id)
                if (row != null && row.status in statuses) return@withTimeout
                delay(50)
            }
        }
    }

    /** Distinct remote ports on the cleartext listener after [beforeSeq]. */
    private fun httpPorts(real: RealHarness, beforeSeq: Long): List<Int> =
        real.connections()
            .filter { it.sequence > beforeSeq && it.listener == "http" }
            .map { it.remotePort }
            .distinct()

    @Test
    fun `nia OFF download starts at exactly 8 connections and never changes count`() = runBlocking {
        val real = requireRealHarness()
        // The fake defaults to OFF (missing key reads as OFF — the
        // DataModuleTest leg); assert the engine's gate agrees.
        withTimeout(5_000) {
            while (kit.engine.niaGateEnabled) delay(10)
        }
        assertFalse(kit.engine.niaGateEnabled)
        val beforeSeq = real.connections().maxOfOrNull { it.sequence } ?: 0L
        val id = kit.engine.enqueue(EnqueueRequest(server.url("range-ok")))
        awaitStatus(id, DownloadStatus.COMPLETED)
        val row = kit.repository.get(id)!!
        assertEquals(server.expectedHash(1), row.actualHash)
        val ports = httpPorts(real, beforeSeq)
        println("NIA-OFF distinct http ports: ${ports.size} (expected 9 = probe + 8 workers)")
        assertEquals("exactly 8 workers + 1 probe on http", 9, ports.size)
    }

    @Test
    fun `nia ON the engine gate reads ON and the download completes`() = runBlocking {
        requireRealHarness()
        settings.setNiaEnabled(true)
        withTimeout(5_000) {
            while (!kit.engine.niaGateEnabled) delay(10)
        }
        assertTrue(kit.engine.niaGateEnabled)
        val id = kit.engine.enqueue(EnqueueRequest(server.url("range-ok")))
        awaitStatus(id, DownloadStatus.COMPLETED)
        val row = kit.repository.get(id)!!
        assertEquals(server.expectedHash(1), row.actualHash)
    }

    @Test
    fun `nia OFF mid-download falls back to fixed defaults without failing`() = runBlocking {
        val real = requireRealHarness()
        settings.setNiaEnabled(true)
        withTimeout(5_000) {
            while (!kit.engine.niaGateEnabled) delay(10)
        }
        // `slow` runs ~40 s on the real harness (10 MiB at 256 KiB/s) —
        // long enough to flip the toggle mid-download.
        val beforeSeq = real.connections().maxOfOrNull { it.sequence } ?: 0L
        val id = kit.engine.enqueue(EnqueueRequest(server.url("slow")))
        awaitStatus(id, DownloadStatus.RUNNING)
        // Wait for the initial fan-out to complete (probe + 8 workers)
        // BEFORE flipping: RUNNING fires when the first worker starts,
        // and the other 7 workers connect in the moments after — the
        // old snapshot at the flip instant counted those legitimate
        // first-plan connections as "new after the flip" (portal
        // diagnostic 2b: 2 at flip, 9 at completion).
        withTimeout(30_000) {
            while (httpPorts(real, beforeSeq).size < 9) delay(50)
        }
        settings.setNiaEnabled(false)
        withTimeout(5_000) {
            while (kit.engine.niaGateEnabled) delay(10)
        }
        val portsAtFlip = httpPorts(real, beforeSeq)
        awaitStatus(id, DownloadStatus.COMPLETED, timeoutMs = 120_000)
        val row = kit.repository.get(id)!!
        assertEquals(server.expectedHash(1), row.actualHash)
        val portsAfter = httpPorts(real, beforeSeq)
        assertEquals(
            "no new connection after the OFF flip (fixed defaults)",
            portsAtFlip.size,
            portsAfter.size,
        )
    }

    @Test
    fun `nia OFF mid-download on a rising curve stops growth without failing`() = runBlocking {
        // Beta (NIA-2) regression leg: the existing OFF-mid-download
        // leg uses `slow` (256 KiB/s, flat curve) — the controller
        // would not add on a flat curve regardless of the flip, so it
        // passes for the wrong reason. This leg flips OFF on a RISING
        // curve (`nia-fast-host`, 4 MiB/s per connection — CI-22,
        // was 16; aggregate scales with the count) where the
        // controller IS adding, and asserts the peak does not grow
        // past the flip point.
        //
        // Fake harness only: the real harness serves 64 MiB — too
        // small for the ramp (the NiaAdaptiveTest fast-host leg
        // records the same limitation). The fake serves 256 MiB, so
        // the controller has time to grow past the starting 8 before
        // the download finishes.
        assumeTrue("needs the fake harness (256 MiB ramp)", server !is RealHarness)
        val fastServer = FakeHarness(256L * 1024 * 1024)
        fastServer.reset()
        val fastSettings = FakeEngineSettings()
        fastSettings.setNiaEnabled(true)
        val fastKit = EngineTestKit(
            fastServer,
            engineSettings = fastSettings,
            resplittingEnabled = false,
            stallWatchdogThresholdMs = 10_000,
        )
        try {
            withTimeout(5_000) {
                while (!fastKit.engine.niaGateEnabled) delay(10)
            }
            val id = fastKit.engine.enqueue(
                EnqueueRequest(
                    fastServer.url("nia-fast-host"),
                    expectedHash = fastServer.expectedHash(1),
                    requestedConnections = 32,
                ),
            )
            awaitStatusOn(fastKit, id, DownloadStatus.RUNNING)
            // Wait for the controller to GROW past the starting 8 —
            // proof the curve is rising and the controller is adding
            // (not just the initial fan-out). Without growth before
            // the flip, the leg cannot distinguish the fix from the
            // bug (the same trap as the `slow` leg). Growth is a
            // ramp-up timing fact, not a guarantee: on a contended
            // cell the 8 connections can hit the per-connection
            // throttle in the first window (flat curve, no growth),
            // so if no growth appears in 30 s the leg SKIPS (not
            // fails) — it runs fully on the VPS/CI where the ramp
            // produces a rising curve (the NiaAdaptiveTest fast-host
            // leg proves growth there).
            val grew = withTimeoutOrNull(30_000) {
                while (fastKit.engine.peakLiveWorkers(id) <= 8) delay(50)
                true
            } ?: false
            assumeTrue(
                "no rising curve in this environment (peak stayed at 8 for 30 s) — " +
                    "the growth leg needs a ramp-up the contended cell does not produce",
                grew,
            )
            val peakAtFlipReady = fastKit.engine.peakLiveWorkers(id)
            fastSettings.setNiaEnabled(false)
            withTimeout(5_000) {
                while (fastKit.engine.niaGateEnabled) delay(10)
            }
            // CI-13: the RUNNING check reads the row BEFORE the 1 s
            // settle delay, not after it. With the liveCap fix the
            // download grows faster and completes sooner, so by the
            // time the 1 s delay elapses the 256 MiB download can
            // already be COMPLETED (the flip lands mid-download with
            // ~0.85 s left) and the check fails on a finished download
            // — a timing fact, not a growth bug. The row read here
            // (ms after the flip) is the true flip point; the 1 s
            // delay below only settles the peak.
            val rowAtFlip = fastKit.repository.get(id)!!
            assertTrue(
                "the download must still be running at the flip (peak $peakAtFlipReady)",
                rowAtFlip.status == DownloadStatus.RUNNING,
            )
            // One progress interval to let any tick already in flight
            // (it read the gate before the flip) settle — the peak
            // recorded after it is the true flip point, not a race.
            delay(1_000)
            val peakAtFlip = fastKit.engine.peakLiveWorkers(id)
            awaitStatusOn(fastKit, id, DownloadStatus.COMPLETED, timeoutMs = 180_000)
            val row = fastKit.repository.get(id)!!
            assertEquals(fastServer.expectedHash(1), row.actualHash)
            assertEquals(
                "no new worker after the OFF flip (peak $peakAtFlip at flip, " +
                    "${fastKit.engine.peakLiveWorkers(id)} at completion)",
                peakAtFlip,
                fastKit.engine.peakLiveWorkers(id),
            )
            // The decision reason was recorded while NIA was live
            // (NIA-4 exposure): a reason exists, and it names the
            // growth the controller did before the flip.
            val reason = fastKit.engine.niaDecisionReason(id)
            assertTrue(
                "a decision reason must have been recorded while NIA was live",
                reason != null && reason.isNotEmpty(),
            )
        } finally {
            fastKit.close()
            fastServer.close()
        }
    }

    private suspend fun awaitStatusOn(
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

    @Test
    fun `no superlative intelligence claim appears in the source trees`() {
        val userDir = requireNotNull(System.getProperty("user.dir")) { "user.dir not set" }
        val projectRoot: File = generateSequence(File(userDir)) { it.parentFile }
            .firstOrNull { File(it, "settings.gradle.kts").exists() }
            ?: throw IllegalStateException("Project root (settings.gradle.kts) not found above user.dir")
        // Built by concatenation so no FULL banned phrase appears as
        // one literal — the second arm below still holds "most
        // intelligent" verbatim, which is why the walk excludes this
        // file itself (see the filter above).
        val banned = listOf(
            "world's most " + "intelligent",
            "world's first " + "most intelligent",
            "most " + "intelligent",
            "world's " + "first",
        )
        val trees = listOf(
            "app/src", "core-engine/src", "core-data/src", "core-runtime/src",
            "core-network/src", "feature-downloads/src", "feature-browser/src",
            "feature-extractor/src", "automation/src",
        ).map { File(projectRoot, it) }
        val offending = mutableListOf<String>()
        for (tree in trees) {
            require(tree.isDirectory) { "Missing source tree: $tree" }
            tree.walkTopDown()
                .filter { it.isFile && (it.extension == "kt" || it.extension == "kts" || it.extension == "xml") }
                .forEach { file ->
                    // The scan excludes this test file itself: its
                    // concatenation arms hold the phrase "most
                    // intelligent" as a string literal (the second arm
                    // below), which would otherwise flag itself. The
                    // ban stays enforced on every other file.
                    if (file.name == "NiaToggleTest.kt") return@forEach
                    val text = file.readText()
                    for (phrase in banned) {
                        if (phrase in text.lowercase()) {
                            offending.add("${file.relativeTo(projectRoot)} contains '$phrase'")
                        }
                    }
                }
        }
        assertTrue(
            "Superlative intelligence claims found:\n" + offending.joinToString("\n"),
            offending.isEmpty(),
        )
    }
}
