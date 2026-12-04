package com.dreamsofts.neodm.engine

import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.data.HostHistoryDao
import com.dreamsofts.neodm.data.HostHistoryEntity
import com.dreamsofts.neodm.runtime.DeviceProfile
import com.dreamsofts.neodm.runtime.DeviceTier
import java.util.Collections
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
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
 * Phase 2.6 per-host learned limits harness tests (spec 008 T031, T034,
 * T036-heal leg; contracts §2, FR-601–FR-608).
 *
 * T031 — a limit-4 host refuses the 5th–8th concurrent connections:
 * exactly (requested − limit) `HostLimitEvidence` events, the row records
 * the settled limit, and the next download to the same host opens at
 * most the learned limit's connections (zero 403s). The fake leg runs
 * with a 4-connection limit; the real leg adapts to the harness's
 * configured `--connection-limit` (default 2 — the gate harness runs the
 * default, read from `NEODM_HARNESS_CONNECTION_LIMIT` or the
 * `neodm.harness.connectionLimit` system property). An 8 MiB file is
 * used so the planner makes 8 segments (1 MiB minimum each); a 4 MiB
 * file would plan at most 4 and the 5th connection could never fire.
 * The fake `connection-limit` handler throttles at 256 KiB/s, so the
 * first `limit` connections stay in flight for seconds while the rest
 * arrive and are refused — the overlap is observable.
 *
 * T034 — a healthy host raises the limit by exactly 1 per completed
 * download (2→3→4), the ceiling holds (32 MID, 128 HIGH with
 * many-connections on), and the row survives an engine restart over
 * the same store — the restarted engine starts at the learned limit
 * (zero 403s even when 8 connections are requested).
 *
 * T036 heal leg — a healthy-host completion emits no
 * `HostLimitEvidence` and moves the limit by exactly the completion +1
 * (MID default 8 → 9), proving no other writer touched the row. The
 * schema leg of T036 lives in `MigrationTest` (core-data): the
 * `host_history` columns asserted against the v3 schema JSON. The
 * chaos-set leg (an injected stall → supervisor reduce → same
 * assertions) cannot be written until 2.12 lands the heal ladder and
 * its `FaultInjector` hooks; it is added with the 2.12 chaos set.
 *
 * Runs against the embedded fake harness by default; against the real
 * harness when `NEODM_HARNESS_BASE_URL` is set. Written now; executed
 * in the combined Phase 2 gate (compile-check only in this chunk).
 */
class HostLimitsHarnessTest {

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

    // ---- setup helpers ----

    private fun isRealHarness(): Boolean {
        val real = System.getenv("NEODM_HARNESS_BASE_URL")?.takeIf { it.isNotBlank() }
            ?: System.getProperty("neodm.harness.baseUrl")?.takeIf { it.isNotBlank() }
        return real != null
    }

    private fun newServer(size: Long, connectionLimit: Int): ScenarioServer =
        if (isRealHarness()) HarnessEnv.create() else FakeHarness(size, connectionLimit = connectionLimit)

    /**
     * The connection limit the server enforces. Fake: the value passed
     * to the constructor. Real: `--connection-limit` at harness startup
     * (default 2); the gate harness runs the default. Env wins, then
     * the Gradle-forwarded system property, then the default.
     */
    private fun configuredLimit(fakeLimit: Int): Int =
        if (isRealHarness()) {
            System.getenv("NEODM_HARNESS_CONNECTION_LIMIT")?.toIntOrNull()
                ?: System.getProperty("neodm.harness.connectionLimit")?.toIntOrNull()
                ?: 2
        } else {
            fakeLimit
        }

    private fun start(
        size: Long = 1L * MiB,
        connectionLimit: Int = 4,
        hostHistoryDao: HostHistoryDao? = null,
    ) {
        kit?.close()
        server?.close()
        val s = newServer(size, connectionLimit)
        s.reset()
        server = s
        kit = if (hostHistoryDao != null) {
            EngineTestKit(s, hostHistoryDao = hostHistoryDao)
        } else {
            EngineTestKit(s)
        }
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

    /** Collects [DownloadEvent]s for [id] from now on; cancel the job when done. */
    private fun collectEvents(id: Long): Pair<MutableList<DownloadEvent>, Job> {
        val events = Collections.synchronizedList(mutableListOf<DownloadEvent>())
        // CI-fix-33: UNDISPATCHED — the subscription must be live
        // synchronously at the call site, or a fast download's early
        // events are missed (replay=0 shared flow).
        val job = k().scope.launch(start = CoroutineStart.UNDISPATCHED) {
            k().engine.observe(id).collect { events.add(it) }
        }
        return events to job
    }

    private fun hostOf(url: String): String = HostWaitRegistry.hostOf(url) ?: "127.0.0.1"

    // ---- T031 (US-6.1): evidence records the settled limit; next download starts at it ----

    @Test
    fun `limit-4 host - evidence records limit 4, next download starts at 4 with zero refusals`() = runBlocking {
        val fakeLimit = 4
        start(size = 8 * MiB, connectionLimit = fakeLimit)
        val limit = configuredLimit(fakeLimit)
        val url = srv().url("connection-limit")
        val host = hostOf(url)
        // First download: 8 connections against a limit-`limit` host.
        val id = k().engine.enqueue(
            EnqueueRequest(url, expectedHash = srv().expectedHash(1), requestedConnections = 8),
        )
        val (events, collectJob) = collectEvents(id)
        awaitStatus(id, DownloadStatus.COMPLETED)
        collectJob.cancel()
        val row = k().repository.get(id)!!
        assertEquals(srv().expectedHash(1), row.actualHash)
        assertEquals("no error may be shown for a host-limited download", null, row.errorReason)
        // Exactly one evidence event per refused connection: the first
        // `limit` requests are served (throttled, in flight for seconds)
        // and the rest arrive while they are still open. Relaunches are
        // capped by the per-run observed limit, so no further 403 fires.
        val evidence = events.filterIsInstance<DownloadEvent.HostLimitEvidence>()
        assertEquals(
            "exactly ${8 - limit} evidence events (one per refused connection)",
            8 - limit,
            evidence.size,
        )
        assertTrue("every evidence event must name the host", evidence.all { it.host == host })
        val historyRow = k().hostHistoryDao.get(host)
        assertTrue("host_history must have a row for $host", historyRow != null)
        assertEquals(
            "the row must record the settled limit, not the requested 8",
            limit,
            historyRow!!.learnedConnectionLimit,
        )
        // Gate fix (Phase 2 combined gate): lastOutcome is SUCCESS,
        // not LIMITED. data-model.md defines it as "the last event
        // that touched the row", and HostHistory documents
        // recordCompletion as "lastOutcome becomes SUCCESS" — the
        // evidence (LIMITED) fired mid-download and the completion
        // is the later event. The evidence itself is proven by the
        // evidence-event count above and by the settled limit below;
        // the outcome column is diagnostics, not the limit record.
        assertEquals(HostHistoryEntity.OUTCOME_SUCCESS, historyRow.lastOutcome)
        assertTrue(
            "an unthrottled completion must record a throughput sample",
            historyRow.avgThroughput > 0.0,
        )
        // Second download, same host, same kit/DAO: the launch gate caps
        // the fan-out at the learned limit from the first connection.
        val logBeforeSecond = srv().log().size
        val id2 = k().engine.enqueue(
            EnqueueRequest(url, expectedHash = srv().expectedHash(1), requestedConnections = 8),
        )
        awaitStatus(id2, DownloadStatus.COMPLETED)
        assertEquals(srv().expectedHash(1), k().repository.get(id2)!!.actualHash)
        val secondLog = srv().log().drop(logBeforeSecond)
        assertTrue(
            "the second download must see zero 403s, got ${secondLog.filter { it.status == 403 }}",
            secondLog.none { it.status == 403 },
        )
        // The fake tracks post-evidence concurrency directly; the real
        // harness has no server-side visibility into it, so the
        // sub-assertion runs on the fake only (same precedent as
        // RetryHarnessTest T024). The metric is cumulative since the
        // first 403 drained — download 1's post-quiesce max is already
        // ≤ limit, so a gate failure in download 2 would push it over.
        if (srv() is FakeHarness) {
            assertTrue(
                "never more than $limit concurrent connections after the evidence, " +
                    "max=${(srv() as FakeHarness).maxConcurrentAfterEvidence()}",
                (srv() as FakeHarness).maxConcurrentAfterEvidence() <= limit,
            )
        }
        // The second download served cleanly, so it earns the host one
        // connection back (the completion raise; SC-6.1's suppression
        // applies only to runs that shed connections on evidence).
        assertEquals(
            "a clean completion must raise the limit by exactly one",
            limit + 1,
            k().hostHistoryDao.get(host)!!.learnedConnectionLimit,
        )
    }

    // ---- T034 (US-6.2): +1 per clean completion, ceiling holds, row survives restart ----

    @Test
    fun `healthy host - completion raises the limit by one, ceiling holds, row survives restart`() = runBlocking {
        start(size = 1 * MiB)
        val url = srv().url("range-ok")
        val host = hostOf(url)
        // Seed a row at limit 2; a 1 MiB file is single-stream, so each
        // completion earns exactly the +1 raise with no evidence in play.
        k().hostHistoryDao.upsert(
            HostHistoryEntity(host, 2, 0.0, HostHistoryEntity.OUTCOME_SUCCESS, System.currentTimeMillis()),
        )
        repeat(2) { step ->
            val id = k().engine.enqueue(EnqueueRequest(url, expectedHash = srv().expectedHash(1)))
            awaitStatus(id, DownloadStatus.COMPLETED)
            assertEquals(srv().expectedHash(1), k().repository.get(id)!!.actualHash)
            assertEquals(
                "completion ${step + 1} must raise the limit by exactly one",
                3 + step,
                k().hostHistoryDao.get(host)!!.learnedConnectionLimit,
            )
        }
        assertEquals(
            "clean completions must leave lastOutcome SUCCESS",
            HostHistoryEntity.OUTCOME_SUCCESS,
            k().hostHistoryDao.get(host)!!.lastOutcome,
        )
        // Ceiling: seeded at the MID ceiling (32), a completion holds it there.
        k().hostHistoryDao.upsert(
            HostHistoryEntity(host, 32, 0.0, HostHistoryEntity.OUTCOME_SUCCESS, System.currentTimeMillis()),
        )
        val idCeiling = k().engine.enqueue(EnqueueRequest(url, expectedHash = srv().expectedHash(1)))
        awaitStatus(idCeiling, DownloadStatus.COMPLETED)
        assertEquals(32, k().hostHistoryDao.get(host)!!.learnedConnectionLimit)
        // Ceiling with many-connections on: 128 is the HIGH tier's
        // advanced max (DeviceProfile: LOW 16, MID 32, HIGH 128 —
        // research.md: "the learned limit never exceeds what the tier
        // allows"), so this leg runs on a HIGH kit sharing the same
        // DAO + settings. On the MID kit above the ceiling stays 32.
        k().engineSettings.setManyConnections(true)
        val highKit = EngineTestKit(
            srv(),
            deviceProfile = DeviceProfile(DeviceTier.HIGH, 1_000),
            hostHistoryDao = k().hostHistoryDao,
            engineSettings = k().engineSettings,
        )
        try {
            k().hostHistoryDao.upsert(
                HostHistoryEntity(host, 128, 0.0, HostHistoryEntity.OUTCOME_SUCCESS, System.currentTimeMillis()),
            )
            val id128 = highKit.engine.enqueue(EnqueueRequest(url, expectedHash = srv().expectedHash(1)))
            withTimeout(180_000) {
                while (highKit.repository.get(id128)?.status != DownloadStatus.COMPLETED) delay(50)
            }
            assertEquals(128, k().hostHistoryDao.get(host)!!.learnedConnectionLimit)
        } finally {
            highKit.close()
            k().engineSettings.setManyConnections(false)
        }
        // Restart: a new engine over the same store still sees the
        // learned row, and the next download to the host starts at the
        // learned limit — zero 403s even when 8 connections are
        // requested. The restart leg needs a multi-segment file (8 MiB),
        // so it restarts the server too, sharing only the DAO.
        val limit = configuredLimit(4)
        val dao = k().hostHistoryDao
        dao.upsert(
            HostHistoryEntity(host, limit, 0.0, HostHistoryEntity.OUTCOME_SUCCESS, System.currentTimeMillis()),
        )
        start(size = 8 * MiB, connectionLimit = 4, hostHistoryDao = dao)
        assertEquals(
            "the learned row must survive an engine restart",
            limit,
            k().hostHistoryDao.get(host)!!.learnedConnectionLimit,
        )
        val logBefore = srv().log().size
        val idRestart = k().engine.enqueue(
            EnqueueRequest(
                srv().url("connection-limit"),
                expectedHash = srv().expectedHash(1),
                requestedConnections = 8,
            ),
        )
        awaitStatus(idRestart, DownloadStatus.COMPLETED)
        assertEquals(srv().expectedHash(1), k().repository.get(idRestart)!!.actualHash)
        val sliced = srv().log().drop(logBefore)
        assertTrue(
            "a restarted engine must start at the learned limit — zero 403s, " +
                "got ${sliced.filter { it.status == 403 }}",
            sliced.none { it.status == 403 },
        )
    }

    // ---- T036 (US-6.3) heal-behavior leg, engine level ----

    @Test
    fun `healthy host completion - no host-limit evidence, limit moves by exactly one`() = runBlocking {
        // T036's heal-behavior leg, as writable today: a healthy-host
        // completion emits no HostLimitEvidence and moves the limit by
        // exactly the completion +1 (MID default 8 → 9), proving no
        // other writer touched the row. The chaos-set leg (an injected
        // stall → supervisor reduce → the same assertions) is added
        // with the 2.12 chaos set, when the heal ladder and its
        // FaultInjector hooks exist. This test lives here, not in
        // MigrationTest, because core-data tests cannot import
        // core-engine (circular dependency) and no heal API exists
        // until 2.12.
        start(size = 1 * MiB)
        val url = srv().url("range-ok")
        val host = hostOf(url)
        val id = k().engine.enqueue(EnqueueRequest(url, expectedHash = srv().expectedHash(1)))
        val (events, collectJob) = collectEvents(id)
        awaitStatus(id, DownloadStatus.COMPLETED)
        collectJob.cancel()
        assertEquals(srv().expectedHash(1), k().repository.get(id)!!.actualHash)
        assertTrue(
            "a healthy host must emit no HostLimitEvidence, got $events",
            events.none { it is DownloadEvent.HostLimitEvidence },
        )
        val row = k().hostHistoryDao.get(host)
        assertTrue("a completion must write a host row", row != null)
        assertEquals(
            "one clean completion raises the limit by exactly one from the MID default 8",
            9,
            row!!.learnedConnectionLimit,
        )
        assertEquals(HostHistoryEntity.OUTCOME_SUCCESS, row.lastOutcome)
    }
}
