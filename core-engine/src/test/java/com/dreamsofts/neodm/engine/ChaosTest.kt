package com.dreamsofts.neodm.engine

import com.dreamsofts.neodm.data.DownloadEntity
import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.data.HostHistoryEntity
import com.dreamsofts.neodm.data.SegmentEntity
import com.dreamsofts.neodm.data.SegmentState
import com.dreamsofts.neodm.runtime.Doctor
import com.dreamsofts.neodm.runtime.DoctorHealth
import com.dreamsofts.neodm.runtime.DoctorRebuildOutcome
import com.dreamsofts.neodm.runtime.DoctorReconcileOutcome
import com.dreamsofts.neodm.runtime.FaultHooks
import com.dreamsofts.neodm.runtime.HealLog
import com.dreamsofts.neodm.runtime.HealLogSink
import com.dreamsofts.neodm.runtime.Health
import com.dreamsofts.neodm.runtime.JournalSnapshot
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Collections
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

/**
 * Phase 2.12 chaos tests (spec 008 T082, T085, T090; contracts §8;
 * FR-1201–FR-1208, SC-12.1, SC-12.2, SC-12.4) + the 2.6 chaos leg
 * from the T036 split (injected stall → supervisor reduce, run-local
 * only — never a learned-limit write, never host-limit evidence).
 *
 * The chaos set is one-shot per download run (a per-run guard on the
 * worker handle), so each leg is deterministic: the fault fires
 * exactly once, the heal runs, and the download either recovers or
 * fails honestly — never an infinite fault loop.
 *
 * Runs against the embedded fake harness by default; against the real
 * harness when `NEODM_HARNESS_BASE_URL` is set (same assertions, real
 * server — the file size then comes from the harness, so every size
 * below is read from the row / `srv().fileSize()`, never assumed).
 * Written now; executed in the combined Phase 2 gate (compile-check
 * only in this chunk).
 */
class ChaosTest {

    private val KiB = 1024L
    private val MiB = 1024L * KiB

    private var server: ScenarioServer? = null
    private var kit: EngineTestKit? = null
    private var extraScope: CoroutineScope? = null

    /** Mutable chaos hooks: armed between phases of one test. */
    private class MutableHooks : FaultHooks {
        override var failPartOpen: Boolean = false
        override var failDbOpen: Boolean = false
        override var throwInWorker: Boolean = false
        override var stallReads: Boolean = false
        override var killWorker: Boolean = false
        override var deletePart: Boolean = false
        override var truncatePart: Boolean = false
        override var diskFull: Boolean = false
        override var flapNetwork: Boolean = false
        override var corruptDb: Boolean = false
        override var throwInModuleStart: Boolean = false
    }

    /** Recording HealLog sink: every heal is observable to the test. */
    private class RecordingSink : HealLogSink {
        data class Entry(val module: String, val event: String, val action: String?, val outcome: String?)
        val entries = Collections.synchronizedList(mutableListOf<Entry>())
        override suspend fun write(module: String, event: String, action: String?, outcome: String?) {
            entries.add(Entry(module, event, action, outcome))
        }
        fun has(module: String, event: String, action: String, outcomePrefix: String? = null): Boolean =
            entries.any {
                it.module == module && it.event == event && it.action == action &&
                    (outcomePrefix == null || (it.outcome ?: "").startsWith(outcomePrefix))
            }
    }

    @Before
    fun setUp() {
        start()
    }

    @After
    fun tearDown() {
        extraScope?.cancel()
        kit?.close()
        server?.close()
        kit = null
        server = null
        extraScope = null
    }

    // ---- setup helpers ----

    private fun isRealHarness(): Boolean {
        val real = System.getenv("NEODM_HARNESS_BASE_URL")?.takeIf { it.isNotBlank() }
            ?: System.getProperty("neodm.harness.baseUrl")?.takeIf { it.isNotBlank() }
        return real != null
    }

    private fun newServer(size: Long): ScenarioServer =
        if (isRealHarness()) HarnessEnv.create() else FakeHarness(size)

    private fun start(
        size: Long = 8 * MiB,
        hooks: FaultHooks? = null,
        doctor: Doctor? = null,
        healLogSink: HealLogSink? = null,
    ) {
        kit?.close()
        server?.close()
        val s = newServer(size)
        s.reset()
        server = s
        kit = EngineTestKit(
            s,
            faultHooks = hooks,
            doctor = doctor,
            healLogSink = healLogSink,
        )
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

    private fun sha256Hex(file: File): String =
        MessageDigest.getInstance("SHA-256").digest(file.readBytes())
            .joinToString("") { "%02x".format(it) }

    /**
     * Bytes the server was asked for in `log[fromIndex..]`, from the
     * `Range` headers (`bytes=A-B` → B−A+1). The 1-byte probe
     * (`bytes=0-0`) is excluded — it is not a re-download. Used to
     * prove a resume re-requests only the missing bytes.
     */
    private fun requestedBytes(log: List<LoggedRequest>, fromIndex: Int): Long {
        var total = 0L
        for (entry in log.drop(fromIndex)) {
            val range = entry.range ?: continue
            if (range == "bytes=0-0") continue
            val match = Regex("""bytes=(\d+)-(\d*)""").find(range) ?: continue
            val start = match.groupValues[1].toLong()
            val end = match.groupValues[2].toLongOrNull()
            total += if (end != null) end - start + 1 else 0L
        }
        return total
    }

    /** Deterministic harness bytes: byte at offset i is `(i and 0xFF)`. */
    private fun deterministicBytes(length: Long): ByteArray =
        ByteArray(length.toInt()) { (it and 0xFF).toByte() }

    private fun sampleRow(url: String): DownloadEntity =
        DownloadEntity(
            url = url,
            fileName = "file.bin",
            partPath = "",
            totalBytes = 1 * MiB,
            downloadedBytes = 0,
            status = DownloadStatus.PAUSED,
            createdAt = 1_700_000_000_000L,
            updatedAt = 1_700_000_000_000L,
        )

    // ---- T082 (US-12.1): the stall ladder, unit level ----

    @Test
    fun `ladder recovers at recycle when the probe succeeds`() = runBlocking {
        val recorded = RecordingSink()
        val ladder = StallLadder(
            healLog = HealLog(recorded),
            recycleProbe = { true },
            reduceConnections = { error("reduce must not run after a successful recycle") },
            linkRefresher = null,
            mirrorProvider = null,
        )
        assertEquals(
            StallLadderResult.Recovered(StallStep.RECYCLE_CONNECTION),
            ladder.run(sampleRow("http://127.0.0.1:1/range-ok/file.bin")),
        )
        assertTrue(recorded.has("core-engine", "STALL", "RECYCLE_CONNECTION", "RECOVERED"))
    }

    @Test
    fun `ladder reduces connections when recycle fails but the re-probe succeeds - T036`() = runBlocking {
        val recorded = RecordingSink()
        var probes = 0
        var reduced = false
        val ladder = StallLadder(
            healLog = HealLog(recorded),
            // First probe (recycle) fails; the re-probe after the
            // reduce succeeds — the ladder recovers at REDUCE.
            recycleProbe = { ++probes > 1 },
            reduceConnections = { reduced = true },
            linkRefresher = null,
            mirrorProvider = null,
        )
        assertEquals(
            StallLadderResult.Recovered(StallStep.REDUCE_CONNECTIONS),
            ladder.run(sampleRow("http://127.0.0.1:1/range-ok/file.bin")),
        )
        assertTrue(reduced)
        assertTrue(recorded.has("core-engine", "STALL", "RECYCLE_CONNECTION", "FAILED"))
        assertTrue(recorded.has("core-engine", "STALL", "REDUCE_CONNECTIONS", "RECOVERED"))
    }

    @Test
    fun `ladder refreshes the link when recycle and reduce both fail`() = runBlocking {
        val recorded = RecordingSink()
        val ladder = StallLadder(
            healLog = HealLog(recorded),
            recycleProbe = { false },
            reduceConnections = {},
            linkRefresher = LinkRefresher { _ ->
                RefreshedLink(
                    url = "http://127.0.0.1:1/range-ok/file.bin",
                    fileName = null,
                    totalBytes = null,
                    etag = null,
                )
            },
            mirrorProvider = null,
            applyRefreshedLink = { _, _ -> true },
        )
        assertEquals(
            StallLadderResult.Recovered(StallStep.LINK_REFRESH),
            ladder.run(sampleRow("http://127.0.0.1:1/range-ok/file.bin")),
        )
        assertTrue(recorded.has("core-engine", "STALL", "LINK_REFRESH", "RECOVERED"))
    }

    @Test
    fun `ladder fails honestly when every step fails and no mirror exists`() = runBlocking {
        val recorded = RecordingSink()
        val ladder = StallLadder(
            healLog = HealLog(recorded),
            recycleProbe = { false },
            reduceConnections = {},
            linkRefresher = null,
            mirrorProvider = null,
        )
        assertEquals(
            StallLadderResult.Failed("STALL_UNRECOVERED"),
            ladder.run(sampleRow("http://127.0.0.1:1/range-ok/file.bin")),
        )
        // The mirror step is skipped with an entry — never faked as a
        // recovery — and the failure is recorded.
        assertTrue(recorded.has("core-engine", "STALL", "MIRROR_SKIPPED", "SKIPPED: no mirror provider"))
        assertTrue(recorded.has("core-engine", "STALL", "STALL_FAILED", "FAILED: stall unrecovered"))
    }

    @Test
    fun `a throwing ladder step is recorded and the ladder moves on`() = runBlocking {
        val recorded = RecordingSink()
        var probes = 0
        val ladder = StallLadder(
            healLog = HealLog(recorded),
            recycleProbe = {
                if (++probes == 1) throw IllegalStateException("injected: probe exploded")
                true
            },
            reduceConnections = {},
            linkRefresher = null,
            mirrorProvider = null,
        )
        assertEquals(
            StallLadderResult.Recovered(StallStep.REDUCE_CONNECTIONS),
            ladder.run(sampleRow("http://127.0.0.1:1/range-ok/file.bin")),
        )
        assertTrue(recorded.has("core-engine", "STALL", "RECYCLE_CONNECTION", "FAILED: injected: probe exploded"))
        assertTrue(recorded.has("core-engine", "STALL", "REDUCE_CONNECTIONS", "RECOVERED"))
    }

    @Test
    fun `ladder uses the mirror when an implementor answers`() = runBlocking {
        val recorded = RecordingSink()
        val ladder = StallLadder(
            healLog = HealLog(recorded),
            recycleProbe = { download -> download.finalUrl?.contains("mirror") == true },
            reduceConnections = {},
            linkRefresher = null,
            mirrorProvider = MirrorProvider { _ -> "http://mirror.example.test/file.bin" },
        )
        assertEquals(
            StallLadderResult.Recovered(StallStep.MIRROR),
            ladder.run(sampleRow("http://127.0.0.1:1/range-ok/file.bin")),
        )
        assertTrue(recorded.has("core-engine", "STALL", "MIRROR", "RECOVERED"))
    }

    // ---- Sim run 4 fix: the LINK_REFRESH step is bounded ----

    @Test
    fun `ladder link-refresh timeout fails honestly instead of stranding the worker - sim run 4`() = runBlocking {
        val recorded = RecordingSink()
        val ladder = StallLadder(
            healLog = HealLog(recorded),
            recycleProbe = { false },
            reduceConnections = {},
            // Suspends forever: without the bound this leg would hang
            // the worker in RUNNING with no progress and no failure
            // (the sim run 3 defect — the refresher waits on a
            // capture/tab-close that never comes).
            linkRefresher = LinkRefresher { delay(Long.MAX_VALUE); null },
            mirrorProvider = null,
            applyRefreshedLink = { _, _ -> error("apply must not run after a timed-out refresh") },
            linkRefreshTimeoutMs = 200L,
        )
        val startedMs = System.currentTimeMillis()
        val result = ladder.run(sampleRow("http://127.0.0.1:1/range-ok/file.bin"))
        val elapsedMs = System.currentTimeMillis() - startedMs
        assertEquals(StallLadderResult.Failed("STALL_UNRECOVERED"), result)
        // Bounded wall time: the 200 ms timeout, not the 300 s
        // production bound — the ladder returns in well under 5 s.
        assertTrue("ladder took ${elapsedMs}ms, expected < 5_000ms", elapsedMs < 5_000)
        // The timeout is recorded on the LINK_REFRESH line itself
        // (B-1 diagnostic wording), then the ladder moves on to the
        // mirror step and fails honestly: timeout → mirror → FAILED.
        assertTrue(recorded.has("core-engine", "STALL", "LINK_REFRESH", "FAILED: REFRESH_TIMEOUT"))
        assertTrue(recorded.has("core-engine", "STALL", "MIRROR_SKIPPED", "SKIPPED: no mirror provider"))
        assertTrue(recorded.has("core-engine", "STALL", "STALL_FAILED", "FAILED: stall unrecovered"))
    }

    @Test
    fun `ladder link-refresh inside the timeout still recovers`() = runBlocking {
        val recorded = RecordingSink()
        val ladder = StallLadder(
            healLog = HealLog(recorded),
            recycleProbe = { false },
            reduceConnections = {},
            linkRefresher = LinkRefresher { _ ->
                delay(100)
                RefreshedLink(
                    url = "http://127.0.0.1:1/range-ok/file.bin",
                    fileName = null,
                    totalBytes = null,
                    etag = null,
                )
            },
            mirrorProvider = null,
            applyRefreshedLink = { _, _ -> true },
            linkRefreshTimeoutMs = 5_000L,
        )
        assertEquals(
            StallLadderResult.Recovered(StallStep.LINK_REFRESH),
            ladder.run(sampleRow("http://127.0.0.1:1/range-ok/file.bin")),
        )
        assertTrue(recorded.has("core-engine", "STALL", "LINK_REFRESH", "RECOVERED"))
        assertFalse(recorded.has("core-engine", "STALL", "LINK_REFRESH", "FAILED: REFRESH_TIMEOUT"))
    }

    @Test
    fun `parent cancellation mid-refresh propagates out of the ladder instead of failing it`() = runBlocking {
        val recorded = RecordingSink()
        val ladder = StallLadder(
            healLog = HealLog(recorded),
            recycleProbe = { false },
            reduceConnections = {},
            linkRefresher = LinkRefresher { delay(Long.MAX_VALUE); null },
            mirrorProvider = null,
            applyRefreshedLink = { _, _ -> true },
            // Long on purpose: only the parent cancel below may end
            // this refresh — never the ladder's own bound.
            linkRefreshTimeoutMs = 60_000L,
        )
        // The ladder runs on its own job, as the engine runs it on a
        // worker job: cancelling that job is the user pause/cancel.
        val deferred = async { ladder.run(sampleRow("http://127.0.0.1:1/range-ok/file.bin")) }
        delay(200) // let steps 1–2 pass and the refresh start
        deferred.cancel()
        try {
            deferred.await()
            fail("expected CancellationException to propagate out of ladder.run")
        } catch (_: CancellationException) {
            // Expected: the ladder does not swallow a parent cancel.
        }
        // No swallow-into-Failed: the refresh was never recorded as
        // a failed step and the ladder never reached STALL_FAILED.
        // (Steps 1–2 DID fail honestly before the cancel — only the
        // interrupted LINK_REFRESH step must stay unrecorded.)
        assertFalse(recorded.has("core-engine", "STALL", "LINK_REFRESH", "FAILED"))
        assertFalse(recorded.has("core-engine", "STALL", "STALL_FAILED", "FAILED"))
    }

    // ---- T082 (US-12.1): the stall ladder, engine level ----

    @Test
    fun `injected stall recovers via the ladder and the download completes`() = runBlocking {
        val recorded = RecordingSink()
        val hooks = MutableHooks().apply { stallReads = true }
        start(hooks = hooks, healLogSink = recorded)
        val url = srv().url("range-ok")
        val id = k().engine.enqueue(
            EnqueueRequest(url, expectedHash = srv().expectedHash(1), requestedConnections = 8),
        )
        awaitStatus(id, DownloadStatus.COMPLETED)
        // The engine's own publish verify passed (a hash mismatch
        // would have failed the download instead).
        assertEquals(srv().expectedHash(1), sha256Hex(File(k().publishedDir, "file.bin")))
        // The stall was seen and the ladder recovered at the recycle step.
        assertTrue(recorded.has("core-engine", "STALL", "RECYCLE_CONNECTION", "RECOVERED"))
    }

    @Test
    fun `injected worker kill is retried from the durable offset`() = runBlocking {
        val hooks = MutableHooks().apply { killWorker = true }
        start(hooks = hooks)
        val url = srv().url("range-ok")
        val id = k().engine.enqueue(
            EnqueueRequest(url, expectedHash = srv().expectedHash(1), requestedConnections = 8),
        )
        awaitStatus(id, DownloadStatus.COMPLETED)
        assertEquals(srv().expectedHash(1), sha256Hex(File(k().publishedDir, "file.bin")))
    }

    @Test
    fun `injected network flap is retried by the normal retry machinery`() = runBlocking {
        val hooks = MutableHooks().apply { flapNetwork = true }
        start(hooks = hooks)
        val url = srv().url("range-ok")
        val id = k().engine.enqueue(
            EnqueueRequest(url, expectedHash = srv().expectedHash(1), requestedConnections = 8),
        )
        awaitStatus(id, DownloadStatus.COMPLETED)
        assertEquals(srv().expectedHash(1), sha256Hex(File(k().publishedDir, "file.bin")))
    }

    // ---- T036 (US-6.3 chaos leg): the stall reduce is run-local only ----

    @Test
    fun `injected stall never writes the learned limit and never emits evidence - T036`() = runBlocking {
        val recorded = RecordingSink()
        val hooks = MutableHooks().apply { stallReads = true }
        start(hooks = hooks, healLogSink = recorded)
        val url = srv().url("range-ok")
        val host = HostWaitRegistry.hostOf(url) ?: "127.0.0.1"
        // Seed the learned limit at the tier default (8): a stall
        // episode must leave it exactly there, apart from the +1 a
        // clean completion earns (FR-604). A ladder write would halve
        // it to 4; an evidence event would drop it to 7 and mark the
        // row LIMITED.
        k().hostHistoryDao.upsert(
            HostHistoryEntity(
                host = host,
                learnedConnectionLimit = 8,
                avgThroughput = 0.0,
                lastOutcome = HostHistoryEntity.OUTCOME_SUCCESS,
                updatedAt = 1_700_000_000_000L,
            ),
        )
        val id = k().engine.enqueue(
            EnqueueRequest(url, expectedHash = srv().expectedHash(1), requestedConnections = 8),
        )
        awaitStatus(id, DownloadStatus.COMPLETED)
        val row = k().hostHistoryDao.get(host)
        assertNotNull(row)
        // +1 for the clean completion only (8 → 9); no halve, no −1.
        assertEquals(9, row!!.learnedConnectionLimit)
        assertEquals(HostHistoryEntity.OUTCOME_SUCCESS, row.lastOutcome)
        // And the stall itself was healed (the ladder ran).
        assertTrue(recorded.has("core-engine", "STALL", "RECYCLE_CONNECTION", "RECOVERED"))
    }

    // ---- T085 (US-12.2): the Doctor + reconcile, engine level ----

    @Test
    fun `corrupt database rebuilds from the snapshot and reports DB_REBUILT`() = runBlocking {
        val recorded = RecordingSink()
        // The Doctor is built before the kit (the kit needs it at
        // construction), so its reconcile runs a real Recovery over a
        // test-owned empty repository + temp part dir — the engine's
        // ready() runs the Doctor at kit construction, before the test
        // could hand it the kit's own repository (closing over the kit
        // would race the assignment). With zero rows the report is
        // (0, 0, []); the leg proves the engine's branch: CORRUPT →
        // Rebuilt → reconcile runs → DB_REBUILT health.
        val doctorPartDir = Files.createTempDirectory("neodm-chaos-doctor-test").toFile()
        try {
            var reconciled = false
            val doctor = Doctor(
                healthCheck = { DoctorHealth.CORRUPT },
                reconcile = {
                    reconciled = true
                    val r = Recovery(
                        InMemoryRepository(),
                        doctorPartDir,
                        deletePending = {},
                    ).reconcile()
                    DoctorReconcileOutcome(r.downloadsChecked, r.downloadsRepaired, r.republishIds)
                },
                rebuildFromSnapshot = { DoctorRebuildOutcome.Rebuilt(1) },
                healLog = HealLog(recorded),
            )
            start(doctor = doctor, healLogSink = recorded)
            // Awaits ready() without side effects (no rows to resume).
            k().engine.resumeIfSpaceAvailable()
            assertTrue(reconciled)
            assertEquals(Health.DEGRADED, k().healthBus.observe().value["core-engine"]?.health)
            assertEquals("DB_REBUILT", k().healthBus.observe().value["core-engine"]?.reason)
            assertTrue(recorded.has("core-runtime", "DB_REBUILD", "REBUILD_FROM_SNAPSHOT", "RECOVERED: 1 restored"))
        } finally {
            doctorPartDir.deleteRecursively()
        }
    }

    @Test
    fun `unrecoverable rebuild fails safe - nothing deleted, no restart loop`() = runBlocking {
        // Seed a RUNNING row + .part BEFORE the failing engine is
        // built: the fail-safe path must leave both untouched.
        val total = srv().fileSize()
        val id = seedPaused(
            url = srv().url("range-ok"),
            totalBytes = total,
            partBytes = deterministicBytes(4 * MiB),
            claimedBytes = 4 * MiB,
            status = DownloadStatus.RUNNING,
        )
        val partFile = File(k().partDir, "$id.part")
        val partBytesBefore = partFile.readBytes()
        var reconciled = false
        val doctor = Doctor(
            healthCheck = { DoctorHealth.CORRUPT },
            reconcile = {
                reconciled = true
                DoctorReconcileOutcome(0, 0, emptyList())
            },
            rebuildFromSnapshot = { DoctorRebuildOutcome.FailedSafe("no snapshot") },
            healLog = HealLog(null),
        )
        val scope2 = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        extraScope = scope2
        val engine2 = EngineImpl(
            repository = k().repository,
            probeClient = k().probeClient,
            downloadClient = k().downloadClient,
            partDir = k().partDir,
            deviceProfile = k().deviceProfile,
            healthBus = k().healthBus,
            healLog = k().healLog,
            spacePreflight = k().spacePreflight,
            publisher = k().publisher,
            recovery = Recovery(
                k().repository,
                k().partDir,
                deletePending = { uri -> k().publisher.deletePending(uri) },
            ),
            scope = scope2,
            doctor = doctor,
            linkRefresher = null,
            executionHost = null,
            faultHooks = null,
            engineSettings = k().engineSettings,
            workerDispatcher = k().workerDispatcher,
            hostHistory = k().hostHistory,
            transports = k().transports,
            ftpProbeClient = k().ftpProbeClient,
            proxyClientFactory = k().proxyClientFactory,
        )
        engine2.restartModule() // awaits ready() -> Doctor fail-safe
        assertFalse(reconciled)
        assertEquals(Health.FAILED, k().healthBus.observe().value["core-engine"]?.health)
        assertEquals("DB_CORRUPT", k().healthBus.observe().value["core-engine"]?.reason)
        assertTrue(partFile.exists())
        assertArrayEquals(partBytesBefore, partFile.readBytes())
        val row = k().repository.get(id)!!
        assertEquals(DownloadStatus.RUNNING, row.status)
        assertEquals(4 * MiB, row.downloadedBytes)
        // A second restart sees the same outcome — no restart loop,
        // nothing deleted.
        engine2.restartModule()
        assertTrue(partFile.exists())
        assertArrayEquals(partBytesBefore, partFile.readBytes())
    }

    @Test
    fun `corruptDb hook drives the doctor to fail safe with nothing deleted`() = runBlocking {
        // The hook forces the Doctor's health check to CORRUPT (the
        // health gate itself is never faked). The engine under test
        // has a journal snapshot but no Room database, so the rebuild
        // cannot run and must fail safe — exactly like the fake-Doctor
        // leg above, but driven through the real `buildDoctor` wiring.
        val total = srv().fileSize()
        val id = seedPaused(
            url = srv().url("range-ok"),
            totalBytes = total,
            partBytes = deterministicBytes(4 * MiB),
            claimedBytes = 4 * MiB,
            status = DownloadStatus.RUNNING,
        )
        val partFile = File(k().partDir, "$id.part")
        val partBytesBefore = partFile.readBytes()
        val hooks = MutableHooks().apply { corruptDb = true }
        val snapshotDir = Files.createTempDirectory("neodm-chaos-corruptdb-test").toFile()
        try {
            val scope2 = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            extraScope = scope2
            val engine2 = EngineImpl(
                repository = k().repository,
                probeClient = k().probeClient,
                downloadClient = k().downloadClient,
                partDir = k().partDir,
                deviceProfile = k().deviceProfile,
                healthBus = k().healthBus,
                healLog = k().healLog,
                spacePreflight = k().spacePreflight,
                publisher = k().publisher,
                recovery = Recovery(
                    k().repository,
                    k().partDir,
                    deletePending = { uri -> k().publisher.deletePending(uri) },
                ),
                scope = scope2,
                linkRefresher = null,
                executionHost = null,
                faultHooks = hooks,
                journalSnapshot = JournalSnapshot(snapshotDir),
                engineSettings = k().engineSettings,
                workerDispatcher = k().workerDispatcher,
                hostHistory = k().hostHistory,
                transports = k().transports,
                ftpProbeClient = k().ftpProbeClient,
                proxyClientFactory = k().proxyClientFactory,
            )
            engine2.restartModule() // awaits ready() -> Doctor fail-safe
            assertEquals(Health.FAILED, k().healthBus.observe().value["core-engine"]?.health)
            assertEquals("DB_CORRUPT", k().healthBus.observe().value["core-engine"]?.reason)
            assertTrue(partFile.exists())
            assertArrayEquals(partBytesBefore, partFile.readBytes())
            val row = k().repository.get(id)!!
            assertEquals(DownloadStatus.RUNNING, row.status)
            assertEquals(4 * MiB, row.downloadedBytes)
        } finally {
            snapshotDir.deleteRecursively()
        }
    }

    @Test
    fun `running row with no worker rests at paused after recovery`() = runBlocking {
        val total = srv().fileSize()
        val id = seedPaused(
            url = srv().url("range-ok"),
            totalBytes = total,
            partBytes = deterministicBytes(4 * MiB),
            claimedBytes = 4 * MiB,
            status = DownloadStatus.RUNNING,
        )
        // The kit engine's ready() already ran (before the row was
        // seeded); the restart re-runs recovery over the new row.
        k().engine.restartModule()
        val row = k().repository.get(id)!!
        assertEquals(DownloadStatus.PAUSED, row.status)
        assertEquals(4 * MiB, row.downloadedBytes)
    }

    @Test
    fun `deleted part - reconcile resets the row and resume re-downloads the whole file`() = runBlocking {
        // CI-36: await startup first. The engine's `ready` async runs
        // the startup reconcile in the background; if it lands after
        // the seed but before the explicit reconcile below, it clamps
        // the row to 0 first and the explicit reconcile sees
        // claimed=0 and returns VALIDATOR_MISMATCH_PENDING instead of
        // PART_MISSING (a race that failed this test on CI).
        k().engine.awaitReady()
        val total = srv().fileSize()
        val id = seedPaused(
            url = srv().url("range-ok"),
            totalBytes = total,
            partBytes = null, // the .part is gone
            claimedBytes = 4 * MiB,
            status = DownloadStatus.PAUSED,
        )
        val report = Recovery(
            k().repository,
            k().partDir,
            deletePending = { uri -> k().publisher.deletePending(uri) },
        ).reconcile()
        val finding = report.perDownload.single { it.downloadId == id }
        assertEquals(RecoveryFindingKind.PART_MISSING, finding.finding)
        assertEquals(4 * MiB, finding.bytesDiscarded)
        assertEquals(0L, finding.bytesResumedFrom)
        val after = k().repository.get(id)!!
        assertEquals(0L, after.downloadedBytes)

        val logBefore = srv().log().size
        k().engine.resume(id)
        awaitStatus(id, DownloadStatus.COMPLETED)
        assertEquals(srv().expectedHash(1), sha256Hex(File(k().publishedDir, "file.bin")))
        // The whole file was re-requested (its part was gone) — and
        // nothing more than the file plus one buffer of slack.
        val reRequested = requestedBytes(srv().log(), logBefore)
        assertTrue(
            "re-requested $reRequested, total $total",
            reRequested in (total - 128 * KiB)..(total + 128 * KiB),
        )
    }

    @Test
    fun `truncated part - reconcile clamps and resume re-downloads only the missing tail`() = runBlocking {
        // CI-54: same awaitReady as the deleted-part test above. The
        // engine's `ready` async runs the startup reconcile in the
        // background; if it lands after the seed but before the
        // explicit reconcile below, it clamps the row to the actual
        // part size first and the explicit reconcile sees a row whose
        // claims no longer match the seeded state and returns
        // VALIDATOR_MISMATCH_PENDING instead of PART_TRUNCATED
        // (a race that failed this test on CI run 46738095825).
        k().engine.awaitReady()
        val total = srv().fileSize()
        // The segments claim 6 MiB but the .part holds only 4 MiB:
        // the tail (2 MiB of claims) is discarded, the intact 4 MiB
        // is kept, and the resume re-requests only the missing half.
        val id = seedPaused(
            url = srv().url("range-ok"),
            totalBytes = total,
            partBytes = deterministicBytes(total / 2),
            claimedBytes = total / 2 + 2 * MiB,
            status = DownloadStatus.PAUSED,
        )
        val report = Recovery(
            k().repository,
            k().partDir,
            deletePending = { uri -> k().publisher.deletePending(uri) },
        ).reconcile()
        val finding = report.perDownload.single { it.downloadId == id }
        assertEquals(RecoveryFindingKind.PART_TRUNCATED, finding.finding)
        assertEquals(2 * MiB, finding.bytesDiscarded)
        assertEquals(total / 2, finding.bytesResumedFrom)
        val after = k().repository.get(id)!!
        assertEquals(total / 2, after.downloadedBytes)

        val logBefore = srv().log().size
        k().engine.resume(id)
        awaitStatus(id, DownloadStatus.COMPLETED)
        assertEquals(srv().expectedHash(1), sha256Hex(File(k().publishedDir, "file.bin")))
        // Only the missing half was re-requested — the intact half
        // was never fetched again.
        val reRequested = requestedBytes(srv().log(), logBefore)
        val missing = total - total / 2
        assertTrue(
            "re-requested $reRequested, missing $missing",
            reRequested in (missing - 128 * KiB)..(missing + 128 * KiB),
        )
    }

    // ---- T090 (US-12.4): disk-full auto-resume ----

    /**
     * Drives a download to a durable mid-file offset, then arms the
     * disk-full fault and resumes: the first read fails with ENOSPC
     * and the row pauses with `OUT_OF_SPACE`. Returns the paused row.
     */
    private suspend fun pauseWithDiskFull(): DownloadEntity {
        val hooks = MutableHooks()
        start(hooks = hooks)
        val total = srv().fileSize()
        val url = srv().url("range-ok")
        val id = k().engine.enqueue(
            EnqueueRequest(url, expectedHash = srv().expectedHash(1), requestedConnections = 8),
        )
        // Slow the transfer so the pause lands mid-file.
        k().engine.setDownloadSpeedLimit(id, 2 * MiB)
        withTimeout(60_000) {
            while ((k().repository.get(id)?.downloadedBytes ?: 0L) < 2 * MiB) delay(50)
        }
        k().engine.pause(id)
        awaitStatus(id, DownloadStatus.PAUSED)
        val durableAtPause = k().repository.get(id)!!.downloadedBytes
        assertTrue("durable $durableAtPause", durableAtPause >= 2 * MiB)
        assertTrue("durable $durableAtPause < total $total", durableAtPause < total)
        // Arm the fault and resume: the first read fails with ENOSPC.
        hooks.diskFull = true
        k().engine.resume(id)
        // Follow-up fix 2026-11-27: awaitStatus(PAUSED) alone returns
        // at once — the row is already PAUSED from the user pause
        // above — so the reason assertion below read the pre-resume
        // row (errorReason null). Wait for the resumed run to actually
        // pause with the reason.
        withTimeout(60_000) {
            while (true) {
                val row = k().repository.get(id)
                if (row != null && row.status == DownloadStatus.PAUSED &&
                    row.errorReason == "OUT_OF_SPACE"
                ) break
                delay(50)
            }
        }
        // Follow-up fix 2026-11-27 (second layer): the fault is a
        // one-shot injection for the pause — disarm it before
        // returning, or the auto-resume leg re-pauses with ENOSPC on
        // its first read and never completes (the first run never
        // reached that leg, so the armed hook was invisible until
        // this waiter fixed the helper). The caller owns what happens
        // next: free space + resume, or stay paused.
        hooks.diskFull = false
        val paused = k().repository.get(id)!!
        assertEquals("OUT_OF_SPACE", paused.errorReason)
        assertTrue(paused.downloadedBytes >= durableAtPause)
        return paused
    }

    @Test
    fun `disk-full injected mid-download pauses with OUT_OF_SPACE, then auto-resumes from the durable offset`() =
        runBlocking {
            val paused = pauseWithDiskFull()
            val total = srv().fileSize()
            // Free the space (remaining + max(64 MiB, 10%) margin) and
            // auto-resume: the remaining bytes come from the durable
            // offset, and the hash matches.
            k().spacePreflight.availableBytes = 1L * 1024 * MiB
            val logBefore = srv().log().size
            k().engine.resumeIfSpaceAvailable()
            awaitStatus(paused.id, DownloadStatus.COMPLETED)
            assertEquals(srv().expectedHash(1), sha256Hex(File(k().publishedDir, "file.bin")))
            val remaining = total - paused.downloadedBytes
            val reRequested = requestedBytes(srv().log(), logBefore)
            assertTrue(
                "re-requested $reRequested, remaining $remaining",
                reRequested in (remaining - 128 * KiB)..(remaining + 128 * KiB),
            )
        }

    @Test
    fun `space still short - the download stays paused with the same reason`() = runBlocking {
        val paused = pauseWithDiskFull()
        // 1 MiB free is far short of remaining + max(64 MiB, 10%).
        k().spacePreflight.availableBytes = 1 * MiB
        k().engine.resumeIfSpaceAvailable()
        delay(1_500)
        val still = k().repository.get(paused.id)!!
        assertEquals(DownloadStatus.PAUSED, still.status)
        assertEquals("OUT_OF_SPACE", still.errorReason)
        assertEquals(paused.downloadedBytes, still.downloadedBytes)
    }

    // ---- seed helper (RecoveryTest pattern) ----

    /**
     * Seeds a download row + 1 MiB segment rows and (optionally) its
     * `.part` file with [partBytes]. [claimedBytes] is how much the
     * segments claim as downloaded (which may exceed what the file
     * holds — that is exactly the truncation the reconcile must clamp).
     * No validators are seeded, so the resume re-probe adopts the
     * server's fresh ones instead of tripping a validator mismatch.
     */
    private suspend fun seedPaused(
        url: String,
        totalBytes: Long,
        partBytes: ByteArray?,
        claimedBytes: Long,
        status: DownloadStatus,
    ): Long {
        // CI-2: await the kit engine's startup reconcile before seeding
        // — the same race the CI-36/CI-54 lanes fixed at two call sites.
        // The reconcile runs in the background from setUp; if it lands
        // between the insert below and the .part write at the end, it
        // sees partPath set but no .part on disk, so clampSegments
        // trusts 0 bytes and the row loses its durable offset (a RUNNING
        // row also flips to PAUSED). That is exactly how the
        // "running row with no worker" test failed locally with
        // expected 4 MiB but was 0. Awaiting ready here makes the
        // reconcile finish on the empty database before the row exists,
        // which hardens all five callers at once; the two call-site
        // awaits below stay as harmless no-ops.
        k().engine.awaitReady()
        val id = k().repository.insert(
            DownloadEntity(
                url = url,
                fileName = "file.bin",
                partPath = "",
                totalBytes = totalBytes,
                downloadedBytes = claimedBytes,
                status = status,
                createdAt = 1_700_000_000_000L,
                updatedAt = 1_700_000_000_000L,
            ),
        )
        val partFile = File(k().partDir, "$id.part")
        k().repository.update(k().repository.get(id)!!.copy(partPath = partFile.absolutePath))
        val segSize = 1 * MiB
        val count = (totalBytes / segSize).toInt()
        var remaining = claimedBytes
        for (i in 0 until count) {
            val start = i * segSize
            val end = minOf(start + segSize - 1, totalBytes - 1)
            val length = end - start + 1
            val segDownloaded = minOf(remaining, length).coerceAtLeast(0L)
            remaining -= segDownloaded
            k().repository.insertSegment(
                SegmentEntity(
                    downloadId = id,
                    segmentIndex = i,
                    startByte = start,
                    endByte = end,
                    downloadedBytes = segDownloaded,
                    state = if (segDownloaded == length) SegmentState.DONE else SegmentState.PENDING,
                ),
            )
        }
        if (partBytes != null) partFile.writeBytes(partBytes)
        return id
    }
}
