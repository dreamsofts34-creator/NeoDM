package com.dreamsofts.neodm.execution

import com.dreamsofts.neodm.data.DownloadScheduleEntity
import com.dreamsofts.neodm.data.DownloadStatus
import com.dreamsofts.neodm.downloads.DownloadScheduleEvaluator
import com.dreamsofts.neodm.downloads.SchedulerEngine
import com.dreamsofts.neodm.downloads.SchedulerEngine.QueueSchedule
import com.dreamsofts.neodm.engine.ExecutionHost
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Schedule driver tests (spec 025 UX-15, gap audit 2026-12-03).
 *
 * Plain-JVM tests (runBlocking; `:app` has no coroutines-test): the
 * driver is driven with REAL runners over fake seams and a REAL
 * [ExactAlarmHost] over a fake alarm source, so the test proves the
 * production path — `evaluate()` runs outside the runner tests, on
 * service start, on the tick, and on network change — with no engine,
 * alarm, network, or WorkManager running here.
 *
 * What is NOT covered here (and why): the [DownloadService] wiring
 * itself (the service is a Hilt `@AndroidEntryPoint` — its field
 * injection needs a Hilt test host, not a plain-JVM test). The
 * service's calls are the three one-line `scheduleDriver.*` calls in
 * `onCreate` / `onStartCommand` / the tick loop / the network
 * callback; they are verified by compilation + the proof's
 * code-level check, and the driver behaviour they trigger is what
 * this file proves.
 */
class ScheduleDriverTest {

    private val zone: ZoneId = ZoneId.systemDefault()
    private val today: LocalDate = LocalDate.of(2026, 6, 2)
    /** Fixed "now": 03:00 — inside both windows below. */
    private val nowMs: Long = at(today, 3, 0)
    /** Both windows' next start: tomorrow 02:00. */
    private val nextStart: Long = at(today.plusDays(1), 2, 0)

    private fun at(date: LocalDate, hour: Int, minute: Int): Long =
        LocalDateTime.of(date.year, date.monthValue, date.dayOfMonth, hour, minute)
            .atZone(zone).toInstant().toEpochMilli()

    private class FakeAlarmSource(var granted: Boolean) : AlarmSource {
        val exactTriggers = mutableListOf<Long>()
        var cancels = 0
        override fun canScheduleExactAlarms(): Boolean = granted
        override fun setExact(triggerAtMs: Long) {
            exactTriggers.add(triggerAtMs)
        }

        override fun cancel() {
            cancels++
        }
    }

    private class FakeExecutionHost : ExecutionHost {
        var starts = 0
        override fun start() {
            starts++
        }

        override fun stop() {}
    }

    private class FakeChunkScheduler : ChunkScheduler {
        val scheduled = mutableListOf<List<Long>>()
        var cancels = 0
        override suspend fun scheduleChunk(ids: List<Long>) {
            scheduled.add(ids)
        }

        override suspend fun cancelChunk() {
            cancels++
        }
    }

    private class FakeFallbackWork : ScheduleFallbackWork {
        var ensureCalls = 0
        var cancelCalls = 0
        override fun ensurePeriodicTick() {
            ensureCalls++
        }

        override fun cancelPeriodicTick() {
            cancelCalls++
        }
    }

    private fun perDownloadSchedule(
        downloadId: Long = 1L,
        enabled: Boolean = true,
        alarmClock: Boolean = true,
    ) = DownloadScheduleEntity(
        downloadId = downloadId,
        enabled = enabled,
        startMinutes = 120, // 02:00
        stopMinutes = 300, // 05:00
        alarmClock = alarmClock,
        updatedAt = 1_700_000_000_000L,
    )

    private fun queueSchedule(queueId: Long = 1L, enabled: Boolean = true) = QueueSchedule(
        queueId = queueId,
        queueName = "Main",
        scheduleEnabled = enabled,
        scheduleStartMinutes = 2 * 60,
        scheduleStopMinutes = 6 * 60,
        scheduleDays = null,
        scheduleOnceDate = null,
        capEnabled = false,
        capBytes = null,
        capHours = null,
        capPeriodStartMs = null,
    )

    private class Harness(
        var perDownloadSchedules: List<DownloadScheduleEntity> = listOf(
            DownloadScheduleEntity(
                downloadId = 1L,
                enabled = true,
                startMinutes = 120,
                stopMinutes = 300,
                alarmClock = true,
                updatedAt = 1_700_000_000_000L,
            ),
        ),
        var queueSchedules: List<QueueSchedule> = listOf(
            QueueSchedule(
                queueId = 1L,
                queueName = "Main",
                scheduleEnabled = true,
                scheduleStartMinutes = 2 * 60,
                scheduleStopMinutes = 6 * 60,
                scheduleDays = null,
                scheduleOnceDate = null,
                capEnabled = false,
                capBytes = null,
                capHours = null,
                capPeriodStartMs = null,
            ),
        ),
        var statuses: MutableMap<Long, DownloadStatus> = mutableMapOf(1L to DownloadStatus.QUEUED),
        var throwInPerDownloadSchedules: Boolean = false,
        granted: Boolean = true,
    ) {
        val resumed = mutableListOf<List<Long>>()
        val paused = mutableListOf<List<Long>>()
        val appliedLimits = mutableListOf<Pair<Long, Long?>>()
        val queuePaused = mutableListOf<List<Long>>()
        val alarms = FakeAlarmSource(granted)
        val fgsHost = FakeExecutionHost()
        val fireHolder = ExactAlarmFireHolder()
        val chunks = FakeChunkScheduler()
        val fallback = FakeFallbackWork()
    }

    // A member of the test class (not of Harness — a nested class
    // cannot use the outer class as a receiver): builds the driver
    // over the harness's fakes at the fixed `nowMs`.
    private fun driver(h: Harness): ScheduleDriver {
        val perDownloadRunner = DownloadScheduleRunner(
            schedules = {
                if (h.throwInPerDownloadSchedules) throw IllegalStateException("room down")
                h.perDownloadSchedules
            },
            allDownloadIds = { h.statuses.keys.toList() },
            downloadStatus = { h.statuses[it] },
            currentSpeedLimit = { null },
            resumeDownloads = { h.resumed.add(it) },
            pauseDownloads = { h.paused.add(it) },
            applySpeedLimit = { id, limit -> h.appliedLimits.add(id to limit) },
            isWifi = { true },
            alarmSource = h.alarms,
            nowMs = { nowMs },
        )
        val queueRunner = SchedulerRunner(
            chunkScheduler = h.chunks,
            alarmSource = h.alarms,
            queueSchedules = { h.queueSchedules },
            queueDownloadIds = { if (it == 1L) listOf(11L, 12L) else emptyList() },
            pauseDownloads = { ids -> h.queuePaused.add(ids) },
            nowMs = { nowMs },
        )
        return ScheduleDriver(
            perDownloadRunner = perDownloadRunner,
            queueRunner = queueRunner,
            alarmHost = ExactAlarmHost(h.alarms, h.fgsHost, h.fireHolder),
            nextWindowStart = { now ->
                val fromDownloads = h.perDownloadSchedules
                    .mapNotNull { DownloadScheduleEvaluator.nextWindowStart(it, now) }
                val fromQueues = h.queueSchedules
                    .mapNotNull { SchedulerEngine.nextWindowStart(it, now) }
                (fromDownloads + fromQueues).minOrNull()
            },
            fallbackWork = h.fallback,
            nowMs = { nowMs },
        )
    }

    @Test
    fun `onServiceStart evaluates both runners`() = runBlocking {
        val h = Harness()
        driver(h).onServiceStart()
        assertEquals(listOf(listOf(1L)), h.resumed)
        assertEquals(listOf(listOf(11L, 12L)), h.chunks.scheduled)
    }

    @Test
    fun `onTick evaluates both runners`() = runBlocking {
        val h = Harness()
        driver(h).onTick()
        assertEquals(listOf(listOf(1L)), h.resumed)
        assertEquals(listOf(listOf(11L, 12L)), h.chunks.scheduled)
    }

    @Test
    fun `onNetworkChanged evaluates both runners`() = runBlocking {
        val h = Harness()
        driver(h).onNetworkChanged()
        assertEquals(listOf(listOf(1L)), h.resumed)
        assertEquals(listOf(listOf(11L, 12L)), h.chunks.scheduled)
    }

    @Test
    fun `evaluate arms the exact alarm and the fire holder when granted`() = runBlocking {
        val h = Harness()
        driver(h).evaluate()
        // Three arms land on the same PendingIntent (request code
        // 3001): the per-download runner's own arm inside openWindow,
        // the queue runner's arm inside its openWindow, then the
        // driver's authoritative re-arm for the earliest next start.
        // All three are tomorrow 02:00; the driver's is last, so the
        // effective alarm is the earliest next window start.
        assertEquals(listOf(nextStart, nextStart, nextStart), h.alarms.exactTriggers)
        assertTrue("the alarm must arm the FGS-start fire action", h.fireHolder.isArmed())
        assertEquals("the fire action runs only on alarm delivery", 0, h.fgsHost.starts)
        // Exact arm succeeded: the fallback tick is cancelled, never ensured.
        assertEquals(0, h.fallback.ensureCalls)
        assertEquals(1, h.fallback.cancelCalls)
    }

    @Test
    fun `evaluate falls back to periodic work when the grant is missing`() = runBlocking {
        val h = Harness(granted = false)
        driver(h).evaluate()
        // The runners still ran (the window runs via chunks/work),
        // but no exact alarm was attempted and nothing was armed.
        assertEquals(listOf(listOf(1L)), h.resumed)
        assertEquals(listOf(listOf(11L, 12L)), h.chunks.scheduled)
        assertTrue(h.alarms.exactTriggers.isEmpty())
        assertFalse(h.fireHolder.isArmed())
        // The inexact driver is the fallback — stated, not silent.
        assertEquals(1, h.fallback.ensureCalls)
        assertEquals(0, h.fallback.cancelCalls)
    }

    @Test
    fun `rearmAlarms arms the next window without evaluating - boot-safe`() = runBlocking {
        val h = Harness()
        driver(h).rearmAlarms()
        // No runner ran: no download was resumed, no chunk scheduled.
        assertTrue(h.resumed.isEmpty())
        assertTrue(h.chunks.scheduled.isEmpty())
        // But the next window start is armed for the alarm fire.
        assertEquals(listOf(nextStart), h.alarms.exactTriggers)
        assertTrue(h.fireHolder.isArmed())
        assertEquals(0, h.fallback.ensureCalls)
        assertEquals(1, h.fallback.cancelCalls)
    }

    // Spec 025 UX-15, queue-save path (MainActivity SchedulerScreen
    // onSave): the save persists the queue row, then calls
    // `scheduleDriver.rearmAlarms()`. These tests model that exact
    // sequence at the seam — the harness holds the SAVED queue row
    // (and no per-download schedules), and the call under test is
    // the same `rearmAlarms()` the onSave block makes. An
    // Activity-level test is not feasible here: MainActivity is a
    // Hilt `@AndroidEntryPoint` whose Compose setContent hosts the
    // screen, and the plain-JVM `:app` tests have no Hilt/Compose
    // host; the wiring itself is verified by compilation (Hilt
    // codegen runs in the `:app:testDebugUnitTest` build) + the
    // proof's code-level check.
    @Test
    fun `aQueueScheduleSaveRearmsWithoutStartingADownload`() = runBlocking {
        val h = Harness(
            perDownloadSchedules = emptyList(),
            queueSchedules = listOf(queueSchedule()),
        )
        // The save persisted the row above; onSave now re-arms.
        driver(h).rearmAlarms()
        // No runner ran: no download resumed, no chunk scheduled.
        assertTrue(h.resumed.isEmpty())
        assertTrue(h.chunks.scheduled.isEmpty())
        // But the queue window's next start is armed for the fire.
        assertEquals(listOf(nextStart), h.alarms.exactTriggers)
        assertTrue(h.fireHolder.isArmed())
        assertEquals(0, h.fallback.ensureCalls)
        assertEquals(1, h.fallback.cancelCalls)
    }

    @Test
    fun `aQueueScheduleSaveRearmsToTheFallbackWhenTheGrantIsMissing`() = runBlocking {
        val h = Harness(
            perDownloadSchedules = emptyList(),
            queueSchedules = listOf(queueSchedule()),
            granted = false,
        )
        // The save persisted the row above; onSave now re-arms.
        driver(h).rearmAlarms()
        // No runner ran: no download resumed, no chunk scheduled.
        assertTrue(h.resumed.isEmpty())
        assertTrue(h.chunks.scheduled.isEmpty())
        // No exact alarm without the grant — the inexact periodic
        // tick is the driver until the grant exists. This is the
        // hosted-path residual the fix closes: a queue schedule
        // saved while the service is dead and the grant is missing
        // is now picked up by the fallback tick.
        assertTrue(h.alarms.exactTriggers.isEmpty())
        assertFalse(h.fireHolder.isArmed())
        assertEquals(1, h.fallback.ensureCalls)
        assertEquals(0, h.fallback.cancelCalls)
    }

    @Test
    fun `no future window cancels the fallback tick and arms nothing`() = runBlocking {
        val h = Harness(
            perDownloadSchedules = listOf(perDownloadSchedule(enabled = false)),
            queueSchedules = listOf(queueSchedule(enabled = false)),
        )
        driver(h).evaluate()
        assertTrue(h.resumed.isEmpty())
        assertTrue(h.chunks.scheduled.isEmpty())
        assertTrue(h.alarms.exactTriggers.isEmpty())
        assertFalse(h.fireHolder.isArmed())
        assertEquals(0, h.fallback.ensureCalls)
        assertEquals(1, h.fallback.cancelCalls)
    }

    @Test
    fun `a failing per-download runner does not block the queue runner or the re-arm`() = runBlocking {
        val h = Harness(throwInPerDownloadSchedules = true)
        driver(h).evaluate()
        assertTrue("the per-download runner threw", h.resumed.isEmpty())
        assertEquals(listOf(listOf(11L, 12L)), h.chunks.scheduled)
        // The queue window's next start is still armed.
        assertTrue(h.alarms.exactTriggers.contains(nextStart))
        assertTrue(h.fireHolder.isArmed())
    }

    @Test
    fun `concurrent triggers are serialized - one resume and one chunk`() = runBlocking {
        val h = Harness()
        val d = driver(h)
        // The joins matter: runBlocking runs the body first and only
        // joins launched children after it — without them the asserts
        // below would run before either evaluation executes.
        val first = launch { d.evaluate() }
        val second = launch { d.evaluate() }
        first.join()
        second.join()
        // Both evaluations ran, but the runners' transition guards
        // saw the window open exactly once — no double resume, no
        // double chunk.
        assertEquals(1, h.resumed.size)
        assertEquals(1, h.chunks.scheduled.size)
    }
}
