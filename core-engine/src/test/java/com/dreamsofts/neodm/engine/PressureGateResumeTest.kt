package com.dreamsofts.neodm.engine

import com.dreamsofts.neodm.data.DownloadEntity
import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.data.SegmentEntity
import com.dreamsofts.neodm.data.SegmentState
import com.dreamsofts.neodm.data.TransferKind
import com.dreamsofts.neodm.runtime.FakeDeviceSignals
import com.dreamsofts.neodm.runtime.HealLogSink
import com.dreamsofts.neodm.runtime.ThermalStatus
import java.io.File
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineStart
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
 * Phone-verdict-3 fix (B-2): the pressure gate (thermal ≥ MODERATE, or
 * charging-only without a charger) refused a resume start silently —
 * no event, no HealLog, no toast — and the deferred id was only ever
 * re-resumed for QUEUED rows, so a deferred PAUSED row stranded.
 *
 * These legs prove the fix against the real engine + fake harness:
 * the refusal surfaces (HealLog + row reason + event) and a deferred
 * PAUSED row resumes on its own when the pressure lifts.
 */
class PressureGateResumeTest {

    private lateinit var server: ScenarioServer
    private lateinit var signals: FakeDeviceSignals
    private lateinit var policy: FakeNetworkPolicy
    private lateinit var settings: FakeEngineSettings
    private val healEntries = Collections.synchronizedList(mutableListOf<String>())
    private var kit: EngineTestKit? = null

    @Before
    fun setUp() {
        server = HarnessEnv.create()
        server.reset()
        signals = FakeDeviceSignals(thermal = ThermalStatus.NONE)
        policy = FakeNetworkPolicy()
        settings = FakeEngineSettings()
        healEntries.clear()
    }

    @After
    fun tearDown() {
        kit?.close()
        server.close()
        kit = null
    }

    private fun buildKit(
        refresher: LinkRefresher? = null,
        refreshTimeoutMs: Long = EngineImpl.DEFAULT_REFRESH_TIMEOUT_MS,
    ): EngineTestKit {
        val sink = HealLogSink { module, event, action, outcome ->
            healEntries.add("$module|$event|$action|$outcome")
        }
        return EngineTestKit(
            server,
            deviceSignals = signals,
            networkPolicy = policy,
            engineSettings = settings,
            healLogSink = sink,
            linkRefresher = refresher,
            refreshTimeoutMs = refreshTimeoutMs,
        ).also { kit = it }
    }

    private suspend fun awaitStatus(
        id: Long,
        vararg statuses: DownloadStatus,
        timeoutMs: Long = 60_000,
    ) {
        withTimeout(timeoutMs) {
            while (true) {
                val row = kit!!.repository.get(id)
                if (row != null && row.status in statuses) return@withTimeout
                delay(50)
            }
        }
    }

    private suspend fun awaitHealEntry(entry: String, timeoutMs: Long = 10_000) {
        withTimeout(timeoutMs) {
            while (!healEntries.contains(entry)) delay(50)
        }
    }

    /**
     * CI-fix-37: same load lottery as the probe's setup (the probe's
     * awaitPartBytes helper documents it — the fixed `delay(500)`
     * after RUNNING assumed first bytes land within 500 ms of a
     * transition that precedes the connect). Observe the `.part`
     * file growing instead of sleeping: the first chunk written
     * through proves the pause checkpoint below will commit
     * a durable offset > 0. Bound 60 s, the awaitStatus default.
     */
    private suspend fun awaitPartBytes(id: Long, timeoutMs: Long = 60_000): Boolean {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            val path = kit!!.repository.get(id)?.partPath.orEmpty()
            if (path.isNotEmpty() && File(path).length() > 0) return true
            delay(50)
        }
        return false
    }

    /**
     * CI-fix-37: in the refusal gate block the HealLog write comes
     * FIRST, then `repository.update(errorReason)`, then the
     * `PressureDeferred` emit — so observing the HealLog entry does
     * not prove the write / emit that follow it have landed, and
     * asserting them immediately races a worker descheduled between
     * those three statements under load. Poll for each follow-on
     * effect with the same 10 s bound the HealLog await uses.
     */
    private suspend fun awaitRowReason(id: Long, reason: String, timeoutMs: Long = 10_000): Boolean {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            if (kit!!.repository.get(id)?.errorReason == reason) return true
            delay(50)
        }
        return false
    }

    private suspend fun awaitPressureDeferred(
        events: MutableList<DownloadEvent>,
        reason: String,
        timeoutMs: Long = 10_000,
    ): Boolean {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            if (events.any { it is DownloadEvent.PressureDeferred && it.reason == reason }) return true
            delay(50)
        }
        return false
    }

    /**
     * A slow single-stream download, paused mid-flight with durable
     * bytes, so the resume below goes through the real worker path.
     * The pressure is raised AFTER the download is running (the
     * reactor's collector needs the pause window to apply it) and
     * before the resume tap.
     */
    private suspend fun pausedDownload(): Long {
        val k = buildKit()
        val id = k.engine.enqueue(EnqueueRequest(server.url("slow")))
        awaitStatus(id, DownloadStatus.RUNNING)
        assertTrue("transfer must have landed bytes before pause", awaitPartBytes(id))
        signals.setThermal(ThermalStatus.MODERATE)
        delay(300)
        k.engine.pause(id)
        awaitStatus(id, DownloadStatus.PAUSED)
        val paused = k.repository.get(id)!!
        assertTrue("pause must have saved a durable offset", paused.downloadedBytes > 0)
        return id
    }

    @Test
    fun `thermal gate refusal surfaces and is logged, row stays paused`() = runBlocking {
        val id = pausedDownload()
        val events = Collections.synchronizedList(mutableListOf<DownloadEvent>())
        // CI-fix-35: UNDISPATCHED — the collector must be subscribed
        // BEFORE the resume tap. observe() reads a replay=0 event
        // flow: a lazily launched collector may not run until
        // resume() returns, and the refusal emit (fired on the worker
        // thread during resume()) is then dropped before anyone
        // subscribes. The refusal itself provably happened — the
        // HealLog + errorReason assertions below passed while the
        // event assertion failed, and the emit sits two lines below
        // the HealLog call in the same gate block — so this is a
        // test-observation race, not a missing emission (same family
        // as EngineTest's CI-36 flake, fixed the same way).
        val collectJob = launch(start = CoroutineStart.UNDISPATCHED) {
            kit!!.engine.observe(id).collect { events.add(it) }
        }
        try {
            kit!!.engine.resume(id)
            awaitHealEntry("core-engine|PRESSURE_DEFERRED|DEFERRED|THERMAL_LIMIT")
            val row = kit!!.repository.get(id)!!
            assertEquals(DownloadStatus.PAUSED, row.status)
            // CI-fix-37: the errorReason write and the event emit
            // follow the HealLog log in the same gate block — await
            // each effect instead of asserting it the instant the
            // HealLog entry is observed (see awaitRowReason /
            // awaitPressureDeferred).
            assertTrue(
                "the refusal must name THERMAL_LIMIT on the row",
                awaitRowReason(id, "THERMAL_LIMIT"),
            )
            assertTrue(
                "the refusal must emit PressureDeferred(THERMAL_LIMIT)",
                awaitPressureDeferred(events, "THERMAL_LIMIT"),
            )
            // No worker started: the row stays PAUSED well past the
            // point a started worker would have reached RUNNING.
            delay(2_000)
            assertEquals(
                "a refused resume must not start a worker",
                DownloadStatus.PAUSED,
                kit!!.repository.get(id)?.status,
            )
        } finally {
            collectJob.cancel()
        }
    }

    @Test
    fun `deferred paused row resumes when thermal drops below moderate`() = runBlocking {
        val id = pausedDownload()
        kit!!.engine.resume(id)
        awaitHealEntry("core-engine|PRESSURE_DEFERRED|DEFERRED|THERMAL_LIMIT")
        assertEquals(DownloadStatus.PAUSED, kit!!.repository.get(id)?.status)

        // The phone cools: the thermal collector re-resumes exactly
        // the deferred ids — the PAUSED row must start on its own,
        // with no second manual resume tap.
        signals.setThermal(ThermalStatus.NONE)
        awaitStatus(id, DownloadStatus.RUNNING, DownloadStatus.COMPLETED)
        awaitStatus(id, DownloadStatus.COMPLETED)
        val row = kit!!.repository.get(id)!!
        assertEquals(server.expectedHash(1), row.actualHash)
        assertEquals(server.fileSize(), row.downloadedBytes)
    }

    @Test
    fun `charging-only refusal names the reason and resumes when plugged in`() = runBlocking {
        settings.setChargingOnlyDownloads(true)
        val k = buildKit()
        val id = k.engine.enqueue(EnqueueRequest(server.url("slow")))
        awaitStatus(id, DownloadStatus.RUNNING)
        delay(500)
        signals.setCharging(false)
        delay(300)
        k.engine.pause(id)
        awaitStatus(id, DownloadStatus.PAUSED)

        val events = Collections.synchronizedList(mutableListOf<DownloadEvent>())
        // CI-fix-35: UNDISPATCHED — same observation race as the
        // thermal leg above (replay=0 event flow + lazily launched
        // collector drops the refusal emit); subscribe first.
        val collectJob = launch(start = CoroutineStart.UNDISPATCHED) {
            k.engine.observe(id).collect { events.add(it) }
        }
        try {
            k.engine.resume(id)
            awaitHealEntry("core-engine|PRESSURE_DEFERRED|DEFERRED|CHARGING_REQUIRED")
            val row = k.repository.get(id)!!
            assertEquals(DownloadStatus.PAUSED, row.status)
            // CI-fix-37: same HealLog-first ordering as the thermal
            // leg — await the row write and the event instead of
            // asserting them the instant the HealLog entry is seen.
            assertTrue(
                "the refusal must name CHARGING_REQUIRED on the row",
                awaitRowReason(id, "CHARGING_REQUIRED"),
            )
            assertTrue(
                "the refusal must emit PressureDeferred(CHARGING_REQUIRED)",
                awaitPressureDeferred(events, "CHARGING_REQUIRED"),
            )
        } finally {
            collectJob.cancel()
        }

        signals.setCharging(true)
        awaitStatus(id, DownloadStatus.COMPLETED)
        val row = k.repository.get(id)!!
        assertEquals(server.expectedHash(1), row.actualHash)
        assertEquals(server.fileSize(), row.downloadedBytes)
    }

    /**
     * Seeds a PAUSED parallel row against [scenario] with durable
     * bytes — the crafted-row pattern from ResumeHarnessTest's
     * `seedPausedParallelRow`: the 1 MiB fake file is below
     * SegmentPlanner's 2 MiB split floor, so the two-segment table
     * is seeded by hand (the parallel supervisor runs only with >1
     * segment). [partBytes] is how many deterministic bytes the
     * `.part` file holds: the full file for the re-drive leg
     * (segment 1's durable span must exist on disk or its worker
     * would leave a hole and the publish hash fail). The row carries
     * the fake harness's gen-1 validators, so a 200 re-probe matches
     * and resumes from the checkpointed offset.
     */
    private suspend fun seedPausedParallelRow(
        useKit: EngineTestKit,
        scenario: String,
        partBytes: Long = server.fileSize() / 2,
    ): Long {
        useKit.engine.awaitReady()
        val total = server.fileSize()
        val url = server.url(scenario)
        val now = System.currentTimeMillis()
        val id = useKit.repository.insert(
            DownloadEntity(
                url = url,
                finalUrl = url,
                fileName = "file.bin",
                mimeType = "application/octet-stream",
                totalBytes = total,
                etag = "\"$total-1\"",
                lastModified = "Wed, 01 Jan 2025 00:00:00 GMT",
                transferKind = TransferKind.RANGE,
                status = DownloadStatus.PAUSED,
                partPath = "",
                downloadedBytes = total / 2,
                createdAt = now,
                updatedAt = now,
            ),
        )
        val partFile = File(useKit.partDir, "$id.part")
        partFile.writeBytes(FakeHarness.deterministicBytes(total, 1).copyOf(partBytes.toInt()))
        useKit.repository.update(useKit.repository.get(id)!!.copy(partPath = partFile.absolutePath))
        val half = total / 2
        useKit.repository.insertSegment(
            SegmentEntity(
                downloadId = id,
                segmentIndex = 0,
                startByte = 0,
                endByte = half - 1,
                downloadedBytes = half / 2,
                state = SegmentState.PENDING,
            ),
        )
        useKit.repository.insertSegment(
            SegmentEntity(
                downloadId = id,
                segmentIndex = 1,
                startByte = half,
                endByte = total - 1,
                downloadedBytes = half / 2,
                state = SegmentState.PENDING,
            ),
        )
        return id
    }

    /**
     * Build-13 phone verdict (2026-12-11), force-start leg: while the
     * row sits in REFRESHING_LINK with a first refresh still pending,
     * a second force start must NOT cancel it and re-drive a fresh
     * refresh — the old re-drive opened a new visible referer tab on
     * every tap. The FIRST refresh still completes the download. The
     * refresher's single call resolves after a 3 s delay (inside the
     * kit's 60 s timeout), so the second force start provably lands
     * while the first await is still pending. The fresh link points
     * at the working `range-ok` scenario for the same deterministic
     * file, so the validators match and the resume continues from
     * the checkpointed offsets. (The seed is the 410
     * `signed-url-expiry` scenario: a 403 is no longer the expiry
     * stand-in.)
     */
    @Test
    fun `second force start during a refresh does not re-drive the refresh`() = runBlocking {
        val refreshCalls = AtomicInteger(0)
        val countingRefresher = LinkRefresher {
            refreshCalls.incrementAndGet()
            delay(3_000) // The first refresh takes a while to resolve.
            RefreshedLink(
                url = server.url("range-ok"),
                fileName = "file.bin",
                totalBytes = server.fileSize(),
                etag = "\"${server.fileSize()}-1\"",
            )
        }
        val k = buildKit(refresher = countingRefresher, refreshTimeoutMs = 60_000)
        val id = seedPausedParallelRow(k, "signed-url-expiry", partBytes = server.fileSize())
        k.engine.forceStart(id)
        awaitStatus(id, DownloadStatus.REFRESHING_LINK)
        // The refresh await is launched async: wait until the first
        // call has actually started (not just the row parked), so the
        // second force start below provably lands on a live await
        // instead of racing an unscheduled job.
        withTimeout(30_000) {
            while (refreshCalls.get() < 1) delay(50)
        }

        k.engine.forceStart(id)
        // No re-drive: the refresher is still on its first (and only)
        // call — a short settle so a re-drive would have registered,
        // well before the first call resolves at 3 s.
        delay(500)
        assertEquals("the second force start must not re-drive the refresh", 1, refreshCalls.get())
        awaitStatus(id, DownloadStatus.COMPLETED)
        assertEquals("the first refresh still completes the download", 1, refreshCalls.get())
        val row = k.repository.get(id)!!
        assertEquals(server.expectedHash(1), row.actualHash)
        assertEquals(server.fileSize(), row.downloadedBytes)
    }
}
