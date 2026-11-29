package com.dreamsofts.neodm.execution

import com.dreamsofts.neodm.downloads.SchedulerEngine.QueueSchedule
import com.dreamsofts.neodm.downloads.ui.SchedulerScreenCopy
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Scheduler runner tests (Phase 3.5, SC-3.5.3, T045).
 *
 * Plain-JVM tests (runBlocking; `:app` has no coroutines-test): the
 * runner is driven with fakes for the chunk host, the alarm source,
 * and the pause seam, so no WorkManager, no alarm, and no engine run
 * here.
 */
class SchedulerRunnerTest {

    private val zone: ZoneId = ZoneId.systemDefault()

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

    private fun at(date: LocalDate, hour: Int, minute: Int): Long =
        LocalDateTime.of(date.year, date.monthValue, date.dayOfMonth, hour, minute)
            .atZone(zone).toInstant().toEpochMilli()

    private fun openSchedule(queueId: Long = 1) = QueueSchedule(
        queueId = queueId,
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
    )

    private fun runner(
        schedules: List<QueueSchedule>,
        chunks: FakeChunkScheduler,
        alarms: FakeAlarmSource,
        paused: MutableList<List<Long>>,
        idsByQueue: Map<Long, List<Long>> = mapOf(1L to listOf(11L, 12L)),
    ) = SchedulerRunner(
        chunkScheduler = chunks,
        alarmSource = alarms,
        queueSchedules = { schedules },
        queueDownloadIds = { queueId -> idsByQueue[queueId].orEmpty() },
        pauseDownloads = { ids -> paused.add(ids) },
    )

    @Test
    fun `grant denied still runs the window via chunks, never setExact`() = runBlocking {
        val chunks = FakeChunkScheduler()
        val alarms = FakeAlarmSource(granted = false)
        val paused = mutableListOf<List<Long>>()
        val r = runner(listOf(openSchedule()), chunks, alarms, paused)
        r.evaluate(at(LocalDate.now(zone), 3, 0))
        assertEquals(listOf(listOf(11L, 12L)), chunks.scheduled)
        assertTrue(alarms.exactTriggers.isEmpty())
        // Re-evaluating inside the same window schedules nothing twice.
        r.evaluate(at(LocalDate.now(zone), 3, 30))
        assertEquals(1, chunks.scheduled.size)
    }

    @Test
    fun `grant allowed arms the exact alarm for the next window start`() = runBlocking {
        val chunks = FakeChunkScheduler()
        val alarms = FakeAlarmSource(granted = true)
        val paused = mutableListOf<List<Long>>()
        val today = LocalDate.now(zone)
        val r = runner(listOf(openSchedule()), chunks, alarms, paused)
        r.evaluate(at(today, 3, 0))
        assertEquals(listOf(listOf(11L, 12L)), chunks.scheduled)
        // Next start is tomorrow 02:00 (today's 02:00 already passed).
        assertEquals(listOf(at(today.plusDays(1), 2, 0)), alarms.exactTriggers)
    }

    @Test
    fun `window close cancels the chunk and pauses with checkpoint`() = runBlocking {
        val chunks = FakeChunkScheduler()
        val alarms = FakeAlarmSource(granted = false)
        val paused = mutableListOf<List<Long>>()
        val today = LocalDate.now(zone)
        val r = runner(listOf(openSchedule()), chunks, alarms, paused)
        r.evaluate(at(today, 3, 0))
        assertEquals(1, chunks.scheduled.size)
        // 06:00: the window has closed — cancel + pause (pause
        // checkpoints first, engine FR-024; the seam is bound to
        // DownloadCommands.pause by the DI wiring).
        r.evaluate(at(today, 6, 0))
        assertEquals(1, chunks.cancels)
        assertEquals(listOf(listOf(11L, 12L)), paused)
        // Re-evaluating outside the window pauses nothing twice.
        r.evaluate(at(today, 6, 30))
        assertEquals(1, chunks.cancels)
        assertEquals(1, paused.size)
    }

    @Test
    fun `schedule screen promises a window, never an exact start`() {
        assertTrue(SchedulerScreenCopy.HONEST_COPY.contains("window"))
        assertFalse(SchedulerScreenCopy.HONEST_COPY.contains("02:00:00"))
        assertFalse(SchedulerScreenCopy.HONEST_COPY.contains("exact start"))
    }
}
