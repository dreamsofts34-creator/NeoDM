package com.dreamsofts.neodm.downloads

import com.dreamsofts.neodm.downloads.SchedulerEngine.QueueSchedule
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Scheduler evaluation tests (Phase 3.5, SC-3.5.1 / SC-3.5.2, T040 + T043).
 *
 * Pure-JVM tests over [SchedulerEngine]: the evaluator never calls the
 * engine (contracts §5.2) — every assertion here runs on queue rows +
 * a clock only, so the suite proves the pure half with no harness.
 * Instants are built in the system zone, the same zone the evaluator
 * reads, so the suite is zone-independent.
 */
class SchedulerTest {

    private val zone: ZoneId = ZoneId.systemDefault()

    /** Epoch ms for [date] at [hour]:[minute] in the system zone. */
    private fun at(date: LocalDate, hour: Int, minute: Int): Long =
        LocalDateTime.of(date.year, date.monthValue, date.dayOfMonth, hour, minute)
            .atZone(zone).toInstant().toEpochMilli()

    private fun daily(
        start: Int,
        stop: Int,
        days: Int? = null,
        queueId: Long = 1,
    ) = QueueSchedule(
        queueId = queueId,
        scheduleEnabled = true,
        scheduleStartMinutes = start,
        scheduleStopMinutes = stop,
        scheduleDays = days,
        scheduleOnceDate = null,
        capEnabled = false,
        capBytes = null,
        capHours = null,
        capPeriodStartMs = null,
    )

    private fun capped(
        capBytes: Long,
        capHours: Long,
        periodStartMs: Long?,
        used: Long,
        queueId: Long = 1,
    ) = QueueSchedule(
        queueId = queueId,
        scheduleEnabled = false,
        scheduleStartMinutes = null,
        scheduleStopMinutes = null,
        scheduleDays = null,
        scheduleOnceDate = null,
        capEnabled = true,
        capBytes = capBytes,
        capHours = capHours,
        capPeriodStartMs = periodStartMs,
        capBytesUsed = used,
    )

    // ---- SC-3.5.1: windows (T040) ----

    @Test
    fun `window opens inside start-stop and closes at stop`() {
        val schedule = daily(start = 2 * 60, stop = 6 * 60)
        val today = LocalDate.now(zone)
        assertTrue(SchedulerEngine.isWindowOpen(schedule, at(today, 2, 30)))
        assertTrue(SchedulerEngine.isWindowOpen(schedule, at(today, 5, 59)))
        // The stop minute is exclusive: at 06:00 the window has closed.
        assertFalse(SchedulerEngine.isWindowOpen(schedule, at(today, 6, 0)))
        assertFalse(SchedulerEngine.isWindowOpen(schedule, at(today, 7, 0)))
        assertFalse(SchedulerEngine.isWindowOpen(schedule, at(today, 1, 59)))
    }

    @Test
    fun `overnight window wraps past midnight`() {
        val schedule = daily(start = 22 * 60, stop = 6 * 60)
        val today = LocalDate.now(zone)
        assertTrue(SchedulerEngine.isWindowOpen(schedule, at(today, 23, 0)))
        assertTrue(SchedulerEngine.isWindowOpen(schedule, at(today, 3, 0)))
        assertFalse(SchedulerEngine.isWindowOpen(schedule, at(today, 12, 0)))
        assertFalse(SchedulerEngine.isWindowOpen(schedule, at(today, 6, 0)))
    }

    @Test
    fun `day bitmask restricts the window to ticked days`() {
        val monday = LocalDate.now(zone).let { today ->
            var d = today
            while (d.dayOfWeek.value != 1) d = d.plusDays(1)
            d
        }
        val tuesday = monday.plusDays(1)
        val schedule = daily(start = 2 * 60, stop = 6 * 60, days = SchedulerEngine.MON)
        assertTrue(SchedulerEngine.isWindowOpen(schedule, at(monday, 3, 0)))
        assertFalse(SchedulerEngine.isWindowOpen(schedule, at(tuesday, 3, 0)))
    }

    @Test
    fun `one-off window opens only on its date`() {
        val today = LocalDate.now(zone)
        val schedule = daily(start = 2 * 60, stop = 6 * 60).copy(
            scheduleOnceDate = at(today, 0, 0),
        )
        assertTrue(SchedulerEngine.isWindowOpen(schedule, at(today, 3, 0)))
        assertFalse(SchedulerEngine.isWindowOpen(schedule, at(today.plusDays(1), 3, 0)))
    }

    @Test
    fun `disabled schedule never opens`() {
        val schedule = daily(start = 2 * 60, stop = 6 * 60).copy(scheduleEnabled = false)
        assertFalse(SchedulerEngine.isWindowOpen(schedule, at(LocalDate.now(zone), 3, 0)))
    }

    @Test
    fun `next window start is later today, tomorrow, or null`() {
        val today = LocalDate.now(zone)
        val schedule = daily(start = 2 * 60, stop = 6 * 60)
        // Before the start: today at 02:00.
        assertEquals(at(today, 2, 0), SchedulerEngine.nextWindowStart(schedule, at(today, 1, 0)))
        // After the start: tomorrow at 02:00.
        assertEquals(
            at(today.plusDays(1), 2, 0),
            SchedulerEngine.nextWindowStart(schedule, at(today, 3, 0)),
        )
        // One-off in the past: no future window.
        val past = daily(start = 2 * 60, stop = 6 * 60).copy(
            scheduleOnceDate = at(today.minusDays(2), 0, 0),
        )
        assertNull(SchedulerEngine.nextWindowStart(past, at(today, 1, 0)))
        // Disabled: no future window.
        assertNull(
            SchedulerEngine.nextWindowStart(
                schedule.copy(scheduleEnabled = false),
                at(today, 1, 0),
            ),
        )
    }

    // ---- SC-3.5.2: data cap (T043) ----

    @Test
    fun `cap spent at exactly the cap within the period`() {
        val periodStart = at(LocalDate.now(zone), 0, 0)
        val capBytes = 200L * 1024 * 1024
        // 200 MB used of a 200 MB / 5 h cap, 1 h into the period: spent.
        val spent = capped(capBytes, 5, periodStart, capBytes)
        assertTrue(SchedulerEngine.capSpent(spent, periodStart + 3_600_000L))
        // One byte under: not spent.
        val under = capped(capBytes, 5, periodStart, capBytes - 1)
        assertFalse(SchedulerEngine.capSpent(under, periodStart + 3_600_000L))
    }

    @Test
    fun `cap resets at the next period without a user tap`() {
        val periodStart = at(LocalDate.now(zone), 0, 0)
        val capBytes = 200L * 1024 * 1024
        val spent = capped(capBytes, 5, periodStart, capBytes)
        // 5 h after the period start the period has ended: not spent,
        // even though the used counter still reads the old period.
        assertFalse(SchedulerEngine.capSpent(spent, periodStart + 5 * 3_600_000L))
        assertEquals(periodStart + 5 * 3_600_000L, SchedulerEngine.capPeriodEndMs(spent))
    }

    @Test
    fun `cap never spent when disabled, unset, or unstarted`() {
        val periodStart = at(LocalDate.now(zone), 0, 0)
        val capBytes = 200L * 1024 * 1024
        val now = periodStart + 3_600_000L
        assertFalse(SchedulerEngine.capSpent(capped(capBytes, 5, periodStart, capBytes).copy(capEnabled = false), now))
        assertFalse(SchedulerEngine.capSpent(capped(capBytes, 5, periodStart, capBytes).copy(capBytes = null), now))
        assertFalse(SchedulerEngine.capSpent(capped(capBytes, 5, periodStart, capBytes).copy(capHours = null), now))
        // No period started yet: nothing has been written in a period.
        assertFalse(SchedulerEngine.capSpent(capped(capBytes, 5, null, capBytes), now))
    }
}
